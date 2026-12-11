package io.github.phattran1201.ktorinspector.internal

import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspectorFloating
import io.github.phattran1201.ktorinspector.KtorInspectorFloatingStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FileStorageTest {
  @TempDir
  lateinit var dir: File

  private fun call(n: Long) =
    HttpLogEntry(
      id = n,
      startedAtMillis = 1_000L + n,
      durationMillis = 12,
      method = "POST",
      url = "https://api.test/$n",
      requestHeaders = listOf("Content-Type" to "application/json"),
      requestBody = """{"n":$n}""",
      status = 200,
      statusText = "OK",
      responseHeaders = listOf("Date" to "Tue, 08 Dec 2026 10:00:00 GMT"),
      responseBody = "line 1\nline 2 \"quoted\"",
    )

  private fun row(n: Long) =
    HttpLogSummary(
      id = n,
      startedAtMillis = 1_000L + n,
      durationMillis = 12,
      method = "POST",
      url = "https://api.test/$n",
      status = 200,
      error = null,
    )

  @Test
  fun `the timeline and the kept calls survive reopening, the newest first`() =
    runTest {
      FileHttpLogStorage(dir).apply {
        append(listOf(row(1).copy(resendProblem = "masked"), row(2)), keep = 50)
        saveDetails(listOf(call(2)), maxChars = Long.MAX_VALUE)
      }

      val reopened = FileHttpLogStorage(dir)
      val summaries = reopened.observeSummaries().first()

      assertEquals(listOf(2L, 1L), summaries.map { it.id })
      assertEquals(listOf(true, false), summaries.map { it.hasDetail })
      assertEquals(listOf(null, "masked"), summaries.map { it.resendProblem })
      assertEquals(call(2), reopened.byIds(listOf(2, 1)).single())
      assertEquals(2L, reopened.lastId())
    }

  @Test
  fun `keeps only the newest rows and deletes the full calls of the rest`() =
    runTest {
      val storage = FileHttpLogStorage(dir)

      (1L..5L).forEach {
        storage.append(listOf(row(it)), keep = 3)
        storage.saveDetails(listOf(call(it)), maxChars = Long.MAX_VALUE)
      }

      assertEquals(listOf(5L, 4L, 3L), storage.observeSummaries().first().map { it.id })
      assertEquals(setOf("3.log", "4.log", "5.log"), File(dir, "details").list().orEmpty().toSet())
      val reopened = FileHttpLogStorage(dir).apply { append(emptyList(), keep = 3) }
      assertEquals(listOf(5L, 4L, 3L), reopened.observeSummaries().first().map { it.id })
      storage.clear()
      assertEquals(emptyList<Any>(), storage.observeSummaries().first())
    }

  @Test
  fun `floating log settings survive a restart and clearing the log`() =
    runTest {
      val floating =
        KtorInspectorFloating(
          visible = true,
          style = KtorInspectorFloatingStyle.Expandable,
          rows = 12,
          expanded = true,
          onlyFailures = true,
          method = "POST",
          width = 900,
          sendAgain = true,
          x = 0.25f,
          y = 0.5f,
          docked = true,
        )
      FileHttpLogStorage(dir).apply {
        saveFloating(floating)
        clear()
      }

      assertEquals(floating, FileHttpLogStorage(dir).loadFloating())
      File(dir, "floating").writeText("""{"rows":500,"width":10}""")
      assertEquals(KtorInspectorFloating.MAX_ROWS, FileHttpLogStorage(dir).loadFloating()?.rows)
      assertEquals(KtorInspectorFloating.MIN_WIDTH, FileHttpLogStorage(dir).loadFloating()?.width)
      File(dir, "floating").writeText("""{"style":"List","expanded":false}""")
      val fromList = FileHttpLogStorage(dir).loadFloating()
      assertEquals(KtorInspectorFloatingStyle.Expandable, fromList?.style)
      assertEquals(true, fromList?.expanded)
      File(dir, "floating").writeText("""{"style":"Ticker","expanded":true}""")
      val fromTicker = FileHttpLogStorage(dir).loadFloating()
      assertEquals(KtorInspectorFloatingStyle.Expandable, fromTicker?.style)
      assertEquals(false, fromTicker?.expanded)
      File(dir, "floating").writeText("""{"visible":true}""")
      assertEquals(KtorInspectorFloating(visible = true), FileHttpLogStorage(dir).loadFloating())
      File(dir, "floating").writeText("{broken")
      assertNull(FileHttpLogStorage(dir).loadFloating())
    }

  @Test
  fun `calls older than the retention go with their full calls, also after a restart`() =
    runTest {
      val storage = FileHttpLogStorage(dir)
      (1L..5L).forEach {
        storage.append(listOf(row(it)), keep = 50)
        storage.saveDetails(listOf(call(it)), maxChars = Long.MAX_VALUE)
      }

      storage.append(emptyList(), keep = 50, notBefore = 1_003L)

      assertEquals(listOf(5L, 4L, 3L), storage.observeSummaries().first().map { it.id })
      assertEquals(setOf("3.log", "4.log", "5.log"), File(dir, "details").list().orEmpty().toSet())
      val reopened = FileHttpLogStorage(dir).apply { append(emptyList(), keep = 50, notBefore = 1_005L) }
      assertEquals(listOf(5L), reopened.observeSummaries().first().map { it.id })
      assertEquals(listOf(true), reopened.observeSummaries().first().map { it.hasDetail })
    }

  @Test
  fun `the oldest full calls go past the size cap but their rows stay`() =
    runTest {
      val storage = FileHttpLogStorage(dir)
      storage.append((1L..3L).map(::row), keep = 50)

      storage.saveDetails((1L..3L).map(::call), maxChars = 1)

      assertEquals(listOf(true, false, false), storage.observeSummaries().first().map { it.hasDetail })
    }

  @Test
  fun `a full call without a row is not stored`() =
    runTest {
      val storage = FileHttpLogStorage(dir)

      storage.saveDetails(listOf(call(9)), maxChars = Long.MAX_VALUE)

      assertEquals(emptyList<Any>(), storage.byIds(listOf(9)))
    }

  @Test
  fun `a broken line and a half-written file from a crash are dropped`() =
    runTest {
      FileHttpLogStorage(dir).append(listOf(row(1)), keep = 50)
      File(dir, "timeline.log").appendText("{\"id\":2,\"met")
      File(dir, "details/7.tmp").writeText("{\"id\":7")

      val storage = FileHttpLogStorage(dir)
      storage.append(listOf(row(3)), keep = 50)

      assertEquals(listOf(3L, 1L), FileHttpLogStorage(dir).observeSummaries().first().map { it.id })
      assertFalse(File(dir, "details/7.tmp").exists())
    }

  @Test
  fun `the diagnostic end time is kept until it is cleared`() =
    runTest {
      FileHttpLogStorage(dir).saveDiagnosticUntil(42)

      assertEquals(42L, FileHttpLogStorage(dir).loadDiagnosticUntil())
      FileHttpLogStorage(dir).saveDiagnosticUntil(null)
      assertNull(FileHttpLogStorage(dir).loadDiagnosticUntil())
    }
}
