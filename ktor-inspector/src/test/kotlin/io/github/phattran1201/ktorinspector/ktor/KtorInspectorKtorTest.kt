package io.github.phattran1201.ktorinspector.ktor

import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.KtorInspectorConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class KtorInspectorKtorTest {
  private val inspector = KtorInspector.inMemory()

  private suspend fun all(): List<HttpLogEntry> = inspector.entries(inspector.summaries.first().map { it.id })

  private fun client(
    engine: MockEngine,
    allowResend: () -> Boolean = { true },
  ) = HttpClient(engine).also { it.installKtorInspector(inspector, allowResend) }

  @Test
  fun `a request marked KtorInspectorSkip is sent but never logged`() =
    runTest {
      val client = client(MockEngine { respond("ok") })

      val body = client.get("https://api.test/logs") { attributes.put(KtorInspectorSkip, Unit) }.bodyAsText()

      assertEquals("ok", body)
      assertTrue(inspector.summaries.first().isEmpty())
      assertEquals(0, inspector.inFlight.value)
    }

  @Test
  fun `failed call is recorded and the error still reaches the caller`() =
    runTest {
      val client = client(MockEngine { throw IOException("connection reset") })

      val result = runCatching { client.get("https://api.test/x") }

      assertTrue(result.exceptionOrNull() is IOException)
      val entry = all().single()
      assertEquals(null, entry.status)
      assertEquals("IOException: connection reset", entry.error)
    }

  @Test
  fun `json body stays readable for the caller and an event stream is never read`() =
    runTest {
      val client =
        client(
          MockEngine { request ->
            val type = if (request.url.encodedPath == "/events") "text/event-stream" else "application/json"
            respond("""{"ok":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, type))
          },
        )

      assertEquals("""{"ok":true}""", client.get("https://api.test/json").bodyAsText())
      client.get("https://api.test/events")

      val (events, json) = all()
      assertTrue(events.responseBody.orEmpty().startsWith("<text/event-stream body"))
      assertEquals("""{"ok":true}""", json.responseBody)
    }

  @Test
  fun `request body and its content type are kept for a masked cURL`() =
    runTest {
      val client = client(MockEngine { respond("{}", HttpStatusCode.Created, headersOf(HttpHeaders.ContentType, "application/json")) })

      client.post("https://api.test/ticket?shop=1") {
        header(HttpHeaders.Authorization, "Bearer secret")
        header("x-tenant-id", "t1")
        contentType(ContentType.Application.Json)
        setBody("""{"note":"it's","total":12.5}""")
      }

      assertEquals(
        """
        curl -X POST 'https://api.test/ticket?shop=1' \
          -H 'Authorization: ***' \
          -H 'x-tenant-id: t1' \
          -H 'Accept: */*' \
          -H 'Content-Type: application/json' \
          --data-raw '{"note":"it'\''s","total":12.5}'
        """.trimIndent(),
        all().single().toCurl(),
      )
    }

  @Test
  fun `a clock set mid-call neither stretches the call nor dates it before it started`() =
    runTest {
      var clock = 1_000L
      val log = KtorInspector.inMemory(KtorInspectorConfig(clock = { clock }))
      val client = HttpClient(MockEngine { respond("{}").also { clock = 600_000L } }).also { it.installKtorInspector(log) }

      client.get("https://api.test/profile")

      val row = log.summaries.first().single()
      assertTrue(row.durationMillis < 1_000, "took ${row.durationMillis} ms")
      assertTrue(row.startedAtMillis > 599_000, "started at ${row.startedAtMillis}")
    }

  @Test
  fun `a call counts as running until it is answered or fails`() =
    runTest {
      val during = mutableListOf<Int>()
      val pendingUrls = mutableListOf<String>()
      val client =
        client(
          MockEngine { request ->
            during += inspector.inFlight.value
            pendingUrls += inspector.pending.value.map { "${it.method} ${it.url}" }
            if (request.url.encodedPath == "/down") throw IOException("down") else respond("{}")
          },
        )

      client.get("https://api.test/ok?token=secret")
      runCatching { client.get("https://api.test/down") }

      assertEquals(listOf(1, 1), during)
      assertEquals(listOf("GET https://api.test/ok?token=***", "GET https://api.test/down"), pendingUrls)
      assertEquals(0, inspector.inFlight.value)
      assertTrue(inspector.pending.value.isEmpty())
    }

  @Test
  fun `resend is off unless the app allows it`() =
    runTest {
      HttpClient(MockEngine { respond("{}") }).installKtorInspector(inspector)
      val entry = HttpLogEntry(1, 0, 5, "GET", "https://api.test/x", emptyList(), null)

      assertEquals(false, inspector.canResend())
      assertEquals("Sending a call again is turned off in this app.", inspector.resendBlocker(entry))
    }

  @Test
  fun `resend sends the stored request again without its masked headers`() =
    runTest {
      val seen = mutableListOf<String>()
      var allowed = true
      val client =
        client(
          MockEngine { request ->
            val body = (request.body as io.ktor.http.content.TextContent).text
            seen += "${request.method.value} ${request.headers[HttpHeaders.Authorization]} ${request.headers["x-store"]} $body"
            respond("""{"ok":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
          },
          allowResend = { allowed },
        )
      client.post("https://api.test/ticket") {
        header(HttpHeaders.Authorization, "Bearer secret")
        header("x-store", "7")
        contentType(ContentType.Application.Json)
        setBody("""{"n":1}""")
      }
      val stored = all().single()
      allowed = false
      assertEquals("Sending a call again is turned off in this app.", inspector.resend(stored).error)
      allowed = true

      val fresh = inspector.resend(stored)

      assertEquals("""{"ok":true}""", fresh.responseBody)
      assertEquals(listOf("POST Bearer secret 7 {\"n\":1}", "POST null 7 {\"n\":1}"), seen)
      assertEquals(2, inspector.summaries.first().size)
    }
}
