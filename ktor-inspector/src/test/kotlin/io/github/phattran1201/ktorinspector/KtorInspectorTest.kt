package io.github.phattran1201.ktorinspector

import io.github.phattran1201.ktorinspector.KtorInspectorConfig.Companion.REDACTED
import io.github.phattran1201.ktorinspector.internal.InMemoryHttpLogStorage
import io.github.phattran1201.ktorinspector.internal.Redactor
import io.github.phattran1201.ktorinspector.internal.problemOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Base64

class KtorInspectorTest {
  // Built at run time, so no token-shaped literal sits in the source for secret scanners to flag.
  private val jwt =
    listOf("""{"alg":"HS256"}""", """{"sub":"test-user"}""", "not-a-real-signature")
      .joinToString(".") { Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) }
  private val config =
    KtorInspectorConfig(
      clock = { 0L },
      sensitiveHeaders = KtorInspectorConfig.DEFAULT_SENSITIVE_HEADERS + "x-passcode",
      credentialPaths = setOf("/login"),
    )
  private val redactor = Redactor(config)

  private fun capture(
    url: String = "https://api.test/x",
    requestHeaders: List<Pair<String, String>> = emptyList(),
    requestBody: CapturedBody? = null,
    responseHeaders: List<Pair<String, String>> = emptyList(),
    responseBody: CapturedBody? = null,
    status: Int? = 200,
    error: Throwable? = null,
  ) = HttpCapture(1_000, 12, "post", url, requestHeaders, requestBody, status, "OK", responseHeaders, responseBody, error)

  @Test
  fun `masks credential keys at any depth and keeps the rest`() {
    val body =
      """{"user":{"password":"hunter2","passcode":1234,"accessToken":"a","refresh_token":"r"},"name":"Ann","tokenType":"Bearer"}"""

    val masked = redactor.redactBody(body, credentialCall = false).orEmpty()

    listOf("hunter2", "1234", "\"a\"", "\"r\"").forEach { assertFalse(masked.contains(it), "leaked $it in $masked") }
    assertTrue(masked.contains("\"Ann\""))
    assertTrue(masked.contains("\"Bearer\""))
  }

  @Test
  fun `bare data string is masked only on a credential path`() {
    val body = CapturedBody.Text("""{"data":"opaque-token"}""")

    assertFalse(
      redactor
        .redact(capture("https://api.test/login", responseBody = body))
        .responseBody
        .orEmpty()
        .contains("opaque"),
    )
    assertTrue(
      redactor
        .redact(capture("https://api.test/ticket", responseBody = body))
        .responseBody
        .orEmpty()
        .contains("opaque"),
    )
  }

  @Test
  fun `masks a JWT anywhere, even when the read limit cuts it`() {
    val small = KtorInspectorConfig(clock = { 0L }, maxBodyChars = 50, maxCaptureChars = 100)
    val body = "x".repeat(80) + " $jwt"

    val masked = Redactor(small).redactBody(body, credentialCall = false).orEmpty()

    assertFalse(masked.contains("eyJhbGci"))
    assertTrue(masked.endsWith("chars shown]"))
  }

  @Test
  fun `masks a credential value cut off by truncation`() {
    val body = "x".repeat(config.maxBodyChars - 20) + """"password":"supersecretvalue"}"""

    assertFalse(redactor.redactBody(body, credentialCall = false).orEmpty().contains("supersec"))
  }

  @Test
  fun `masks sensitive headers and query params`() {
    val entry =
      redactor.redact(
        capture(
          url = "https://a.test/ws?token=abc&shop=1",
          requestHeaders = listOf("Authorization" to "Bearer $jwt", "x-passcode" to "1234", "x-tenant-id" to "t1"),
        ),
      )

    val headers = entry.requestHeaders.toMap()
    assertEquals(REDACTED, headers["Authorization"])
    assertEquals(REDACTED, headers["x-passcode"])
    assertEquals("t1", headers["x-tenant-id"])
    assertEquals("https://a.test/ws?token=***&shop=1", entry.url)
  }

  @Test
  fun `stores json as sent, describes binary bodies and keeps empty ones null`() {
    assertEquals("""{"a":1}""", redactor.redactBody("""{"a":1}""", credentialCall = false))
    assertNull(redactor.redactBody("", credentialCall = false))
    val binary = redactor.redact(capture(responseBody = CapturedBody.Binary("image/png", 2048)))
    assertEquals("<image/png body, 2048 bytes>", binary.responseBody)
    assertTrue(isBodyPlaceholder(binary.responseBody.orEmpty()))
  }

  @Test
  fun `server Date header wins over the local clock`() {
    val entry = redactor.redact(capture(responseHeaders = listOf("Date" to "Tue, 08 Dec 2026 10:00:00 GMT")))

    assertEquals(1_796_724_000_000L, entry.startedAtMillis)
  }

  @Test
  fun `failed call keeps the error and counts as a failure`() =
    runTest {
      val log = KtorInspector.inMemory(config)

      log.record(capture(status = null, error = IOException("connection reset")))

      val entry = log.entries(log.summaries.first().map { it.id }).single()
      assertTrue(entry.isFailure)
      assertEquals("IOException: connection reset", entry.error)
      assertEquals("POST", entry.method)
    }

  @Test
  fun `keeps only the newest calls, newest first`() =
    runTest {
      val log = KtorInspector.inMemory(KtorInspectorConfig(clock = { 0L }, capacity = 3))

      repeat(5) { log.record(capture(url = "https://api.test/$it")) }

      assertEquals(listOf("/4", "/3", "/2"), log.summaries.first().map { it.url.removePrefix("https://api.test") })
      log.clear()
      assertTrue(log.summaries.first().isEmpty())
    }

  private fun recorder(config: KtorInspectorConfig = this.config): Pair<KtorInspector, InMemoryHttpLogStorage> {
    val storage = InMemoryHttpLogStorage()
    return KtorInspector(storage, config, Dispatchers.Unconfined) to storage
  }

  private suspend fun InMemoryHttpLogStorage.storedPaths() =
    observeSummaries().first().filter { it.hasDetail }.map { it.url.removePrefix("https://api.test") }

  // Calls stored with their response, not only the request.
  private suspend fun InMemoryHttpLogStorage.wholePaths() =
    byIds(observeSummaries().first().map { it.id }).filter { it.responseKept }.map { it.url.removePrefix("https://api.test") }

  @Test
  fun `a successful call stores its request, and its response once it is opened`() =
    runTest {
      val (log, storage) = recorder()

      val request = CapturedBody.Text("""{"a":1}""")
      log.record(capture(url = "https://api.test/ok", requestBody = request, responseBody = CapturedBody.Text("{}")))

      val requestOnly = storage.byIds(listOf(1)).single()
      assertEquals("""{"a":1}""", requestOnly.requestBody)
      assertFalse(requestOnly.responseKept)
      assertNull(requestOnly.responseBody)
      assertEquals("{}", log.entries(listOf(1)).single().responseBody)
      assertEquals(listOf("/ok"), storage.wholePaths())
    }

  @Test
  fun `a failure stores itself and the three calls before it`() =
    runTest {
      val (log, storage) = recorder()

      (1..5).forEach { log.record(capture(url = "https://api.test/$it")) }
      log.record(capture(url = "https://api.test/fail", status = 500))

      assertEquals(listOf("/fail", "/5", "/4", "/3"), storage.wholePaths())
      assertEquals(6, storage.storedPaths().size)
    }

  @Test
  fun `diagnostic mode stores every call until it runs out`() =
    runTest {
      var now = 0L
      val (log, storage) = recorder(KtorInspectorConfig(clock = { now }))

      log.startDiagnostic(durationMillis = 1_000)
      log.record(capture(url = "https://api.test/a"))
      now = 1_000
      log.record(capture(url = "https://api.test/b"))

      assertEquals(listOf("/a"), storage.wholePaths())
      assertFalse(log.isDiagnosticOn())
      assertEquals(1_000L, storage.loadDiagnosticUntil())
      log.stopDiagnostic()
      assertNull(log.diagnosticUntil.value)
      assertNull(storage.loadDiagnosticUntil())
    }

  @Test
  fun `drops the oldest full calls past the storage cap but keeps their rows and the newest`() =
    runTest {
      val (log, storage) = recorder(KtorInspectorConfig(clock = { 0L }, maxStorageChars = 25))

      repeat(4) { log.record(capture(url = "https://api.test/$it", status = 500, responseBody = CapturedBody.Text("x".repeat(10)))) }
      assertEquals(listOf("/3", "/2"), storage.storedPaths())
      assertEquals(4, storage.observeSummaries().first().size)

      log.record(capture(url = "https://api.test/big", status = 500, responseBody = CapturedBody.Text("x".repeat(100))))
      assertEquals(listOf("/big"), storage.storedPaths())
    }

  @Test
  fun `resend goes through the adapter's client and comes back masked`() =
    runTest {
      val (log, _) = recorder()
      val entry = HttpLogEntry(1, 0, 5, "POST", "https://api.test/ticket", listOf("Authorization" to REDACTED), """{"n":1}""")
      var sent: HttpLogEntry? = null
      log.resender = { request ->
        sent = request
        capture(url = request.url, status = 201, responseBody = CapturedBody.Text("""{"token":"abc","id":7}"""))
      }
      log.resendAllowed = { true }
      val fresh = log.resend(entry)

      assertEquals(entry, sent)
      assertEquals(201, fresh.status)
      assertEquals("""{"token":"***","id":7}""", fresh.responseBody)
    }

  @Test
  fun `a masked or cut request is never resent`() =
    runTest {
      val (log, _) = recorder()
      log.resender = { error("must not send") }
      log.resendAllowed = { true }
      val base = HttpLogEntry(1, 0, 5, "POST", "https://api.test/login", emptyList(), null)

      assertTrue(log.resendBlocker(base.copy(requestBody = """{"password":"***"}""")).orEmpty().contains("masked"))
      assertTrue(log.resendBlocker(base.copy(url = "https://api.test/x?token=***")).orEmpty().contains("masked"))
      assertTrue(log.resendBlocker(base.copy(requestBody = "<image/png body, 9 bytes>")).orEmpty().contains("whole"))
      assertEquals("The request has masked values (password, token…).", log.resend(base.copy(requestBody = "***")).error)
    }

  @Test
  fun `a running call stays pending until its row is stored, and a cancelled one goes at once`() =
    runTest {
      val log = KtorInspector(InMemoryHttpLogStorage(), config, StandardTestDispatcher(testScheduler))
      advanceUntilIdle()

      val key = log.callStarted("get", "https://api.test/x?token=abc")
      assertEquals(listOf("GET https://api.test/x?token=***"), log.pending.value.map { "${it.method} ${it.url}" })
      log.record(capture(url = "https://api.test/x"), key)
      log.callEnded(key)

      assertEquals(0, log.inFlight.value)
      assertTrue(log.pending.value.single().endedAtMillis != null, "answered, but its row is not stored yet")
      advanceUntilIdle()
      assertTrue(log.pending.value.isEmpty())
      assertEquals(1, log.summaries.first().size)

      log.callEnded(log.callStarted("GET", "https://api.test/cancelled"))
      assertTrue(log.pending.value.isEmpty())
    }

  @Test
  fun `the timeline row says when its call cannot be sent again`() =
    runTest {
      val (log, _) = recorder()

      log.record(capture(url = "https://api.test/login", requestBody = CapturedBody.Text("""{"password":"hunter2"}""")))
      log.record(capture(url = "https://api.test/ok", requestBody = CapturedBody.Text("""{"a":1}""")))
      log.record(capture(url = "https://api.test/upload", requestBody = CapturedBody.Binary("image/png", 9)))

      val rows = log.summaries.first().associateBy { it.url.removePrefix("https://api.test") }
      assertTrue(rows.getValue("/login").cannotResend.orEmpty().contains("masked"))
      assertNull(rows.getValue("/ok").cannotResend)
      assertTrue(rows.getValue("/upload").cannotResend.orEmpty().contains("whole"))
      assertTrue(rows.getValue("/ok").copy(hasDetail = false).cannotResend.orEmpty().contains("not kept"))
    }

  @Test
  fun `the support report has the timeline and every kept call`() =
    runTest {
      val (log, _) = recorder()

      log.record(capture(url = "https://api.test/ok"))
      log.record(capture(url = "https://api.test/fail", status = 400, responseBody = CapturedBody.Text("""{"message":"Bad passcode"}""")))

      val report = log.supportReport(header = "Store 7")

      assertTrue(report.startsWith("Store 7"))
      assertTrue(report.contains("--- Timeline, newest first (2 calls) ---"))
      assertTrue(report.contains("400  12 ms  — Bad passcode"), report)
      assertTrue(report.contains("https://api.test/ok"))
      assertTrue(report.contains("\"message\""), "the failed call's response is in")
      assertEquals(1, report.split("Response body").size - 1, "the request-only call is a timeline line only")
    }

  @Test
  fun `the problem is the server message, or what the network error means`() {
    val nested = CapturedBody.Text("""{"error":{"message":"Bad passcode"}}""")
    assertEquals("Bad passcode", problemOf(capture(status = 401, responseBody = nested)))
    assertEquals("No connection to the server", problemOf(capture(status = null, error = java.net.UnknownHostException("api.test"))))
    assertEquals("Request timed out", problemOf(capture(status = null, error = java.net.SocketTimeoutException())))
    assertEquals("500 OK", problemOf(capture(status = 500, responseBody = CapturedBody.Text("<html>"))))
  }

  @Test
  fun `replays as a masked cURL and shares with a header`() {
    val entry =
      redactor.redact(
        capture(
          url = "https://api.test/ticket?shop=1",
          requestHeaders =
            listOf(
              "Authorization" to "Bearer secret",
              "Accept-Encoding" to "gzip",
              "Content-Length" to "28",
              "Content-Type" to "application/json",
            ),
          requestBody = CapturedBody.Text("""{"note":"it's","total":12.5}"""),
        ),
      )

    assertEquals(
      """
      curl -X POST 'https://api.test/ticket?shop=1' \
        -H 'Authorization: ***' \
        -H 'Content-Type: application/json' \
        --compressed \
        --data-raw '{"note":"it'\''s","total":12.5}'
      """.trimIndent(),
      entry.toCurl(),
    )
    val shared = listOf(entry, entry).toShareText(header = "App 1.0")
    assertTrue(shared.startsWith("App 1.0\n\n=========="))
    assertTrue(shared.contains("1970-01-01T00:00:01Z  POST https://api.test/ticket?shop=1"))
    assertTrue(shared.contains("{\n    \"note\": \"it's\",\n    \"total\": 12.5\n}"))
  }

  @Test
  fun `a cut-off body keeps its note in the share text and drops it from cURL`() {
    val small = KtorInspectorConfig(clock = { 0L }, maxBodyChars = 12)
    val entry = Redactor(small).redact(capture(requestBody = CapturedBody.Text("""{"note":"a long note"}""")))

    assertEquals("{\"note\":\"a l\n… [truncated, first 12 chars shown]", entry.requestBody)
    assertTrue(entry.toCurl().endsWith("--data-raw '{\"note\":\"a l'"))
    assertTrue(entry.toShareText().contains("{\"note\":\"a l\n… [truncated"))
  }

  @Test
  fun `textual content types`() {
    listOf("application/json; charset=utf-8", "text/plain", "application/problem+json", "application/x-www-form-urlencoded", "text/xml")
      .forEach { assertTrue(isTextualContentType(it), it) }
    listOf(null, "text/event-stream", "image/png", "application/octet-stream")
      .forEach { assertFalse(isTextualContentType(it), it.toString()) }
  }
}
