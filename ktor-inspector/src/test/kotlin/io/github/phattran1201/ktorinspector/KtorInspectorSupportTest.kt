package io.github.phattran1201.ktorinspector

import io.github.phattran1201.ktorinspector.internal.InMemoryHttpLogStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KtorInspectorSupportTest {
  private val log = KtorInspector(InMemoryHttpLogStorage(), KtorInspectorConfig(clock = { 0L }), Dispatchers.Unconfined)

  private fun record(
    path: String,
    status: Int = 200,
    requestBody: String? = null,
    responseBody: String? = null,
  ) = log.record(
    HttpCapture(
      startedAtMillis = 1_000,
      durationMillis = 12,
      method = "POST",
      url = "https://api.test$path",
      requestHeaders = listOf("content-type" to "application/json"),
      requestBody = requestBody?.let(CapturedBody::Text),
      status = status,
      statusText = "",
      responseBody = responseBody?.let(CapturedBody::Text),
    ),
  )

  private fun KtorInspectorSupportPart.data(): JsonObject = Json.parseToJsonElement(dataJson).jsonObject

  @Test
  fun `a log that fits goes as one part with the timeline and the calls`() =
    runTest {
      record("/ok")
      record("/fail", status = 500, requestBody = """{"a":1}""", responseBody = """{"message":"Boom"}""")

      val part = log.supportParts(header = "Store 7", reportId = "R0").single()

      val data = part.data()
      assertEquals(1, part.count)
      assertEquals(KtorInspectorSupportLevel.ERROR, part.level)
      assertEquals("Store 7", data["device"]?.jsonPrimitive?.content)
      assertEquals(2, (data["timeline"] as JsonArray).size)
      val calls = data["callDetails"] as JsonArray
      assertEquals(listOf("https://api.test/fail", "https://api.test/ok"), calls.map { it.jsonObject["url"]?.jsonPrimitive?.content })
      assertEquals("Boom", calls[0].jsonObject["responseBody"]?.jsonObject?.get("message")?.jsonPrimitive?.content)
    }

  @Test
  fun `a log too big for one part is the timeline, then each call whose response was kept, newest first`() =
    runTest {
      record("/ok", responseBody = "o".repeat(2_000))
      record("/fail", status = 500, requestBody = """{"a":1}""", responseBody = """{"message":"Boom","pad":"${"x".repeat(1_000)}"}""")

      val parts = log.supportParts(header = "Store 7", reportId = "R1", maxChars = 3_000)

      assertEquals(3, parts.size, "the failure and /ok, kept whole as the call before it")
      assertTrue(parts.all { it.reportId == "R1" && it.count == 3 })
      assertEquals(listOf(1, 2, 3), parts.map { it.index })
      val timeline = parts[0].data()
      assertEquals("Store 7", timeline["device"]?.jsonPrimitive?.content)
      assertEquals(2, (timeline["timeline"] as JsonArray).size)
      assertEquals(KtorInspectorSupportLevel.WARN, parts[0].level)
      assertEquals(KtorInspectorSupportLevel.ERROR, parts[1].level)
      assertTrue(parts[1].message.contains("POST https://api.test/fail → 500"), parts[1].message)
      val call = parts[1].data()
      assertEquals("Boom", call["responseBody"]?.jsonObject?.get("message")?.jsonPrimitive?.content, "a JSON body stays JSON")
      assertEquals("2", call["part"]?.jsonPrimitive?.content)
      assertEquals(KtorInspectorSupportLevel.INFO, parts[2].level)
    }

  @Test
  fun `selected calls go even when only their request was kept, and nothing else does`() =
    runTest {
      record("/a", requestBody = "x")
      record("/b", requestBody = "y")
      record("/c", status = 400)

      val data = log.supportParts(ids = listOf(1L), reportId = "R2").single().data()

      assertEquals(1, (data["timeline"] as JsonArray).size)
      val calls = data["callDetails"] as JsonArray
      assertEquals("https://api.test/a", calls.single().jsonObject["url"]?.jsonPrimitive?.content)
    }

  @Test
  fun `a part never passes the size limit, cutting long bodies with a note`() =
    runTest {
      record("/big", status = 500, requestBody = "q".repeat(50_000), responseBody = "\"" + "r".repeat(80_000) + "\"")

      val parts = log.supportParts(maxChars = 5_000)

      assertTrue(parts.all { it.dataJson.length <= 5_000 }, parts.map { it.dataJson.length }.toString())
      assertTrue(parts.last().dataJson.contains("more characters cut]"), parts.last().dataJson.takeLast(200))
    }

  @Test
  fun `a long timeline is split, and lines past the last part are only counted`() =
    runTest {
      repeat(400) { record("/call/$it/" + "p".repeat(80)) }

      val timeline = log.supportParts(maxChars = 4_000).filter { it.data().containsKey("timeline") }

      assertEquals(3, timeline.size)
      assertTrue(timeline.all { it.dataJson.length <= 4_000 })
      val shown = timeline.sumOf { (it.data()["timeline"] as JsonArray).size }
      assertTrue(shown < 400)
      assertEquals(400 - shown, timeline.last().data()["timelineLinesLeftOut"]?.jsonPrimitive?.content?.toInt())
      assertFalse(timeline.first().data().containsKey("timelineLinesLeftOut"))
    }

  @Test
  fun `sending stops at the first part the endpoint refuses`() =
    runTest {
      repeat(9) { record("/fail/$it", status = 500, responseBody = "x".repeat(5_000)) }
      val seen = mutableListOf<Int>()
      val progress = mutableListOf<Pair<Int, Int>>()

      val result =
        log.sendToSupport(
          sender = { part ->
            seen += part.index
            part.index != 3
          },
          onProgress = { sent, total -> progress += sent to total },
        )

      assertEquals(10, result.total)
      assertEquals(3, result.sent, "the first batch of four goes, one is refused; the rest never go")
      assertFalse(result.complete)
      assertEquals(listOf(1, 2, 3, 4), seen.sorted())
      assertEquals(listOf(0 to 10, 3 to 10), progress)
    }

  @Test
  fun `a sender that throws counts as a part not sent`() =
    runTest {
      record("/x", status = 500, responseBody = "{}")

      val result = log.sendToSupport(sender = { error("offline") })

      assertEquals(0, result.sent)
      assertEquals(1, result.total, "a small log is one part")
    }
}
