package io.github.phattran1201.ktorinspector.okhttp

import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.KtorInspector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class KtorInspectorInterceptorTest {
  private val inspector = KtorInspector.inMemory()
  private val json = "application/json".toMediaType()

  private suspend fun all(): List<HttpLogEntry> = inspector.entries(inspector.summaries.first().map { it.id })

  // Answers in place of the network, so the test needs no server.
  private fun client(answer: (Request) -> Response) =
    OkHttpClient
      .Builder()
      .addInterceptor(KtorInspectorInterceptor(inspector))
      .addInterceptor(Interceptor { chain -> answer(chain.request()) })
      .build()

  private fun Request.reply(
    code: Int,
    body: String,
    type: String = "application/json",
  ) = Response
    .Builder()
    .request(this)
    .protocol(Protocol.HTTP_1_1)
    .code(code)
    .message(if (code < 400) "OK" else "Error")
    .header("Content-Type", type)
    .body(body.toResponseBody(type.toMediaType()))
    .build()

  @Test
  fun `records request and response, and the caller still reads the body`() =
    runTest {
      val client = client { it.reply(201, """{"id":7,"accessToken":"secret"}""") }
      val request =
        Request
          .Builder()
          .url("https://api.test/ticket")
          .header("Authorization", "Bearer abc")
          .post("""{"note":"hi"}""".toRequestBody(json))
          .build()

      val body = client.newCall(request).execute().use { it.body.string() }

      assertEquals("""{"id":7,"accessToken":"secret"}""", body)
      val entry = all().single()
      assertEquals("POST", entry.method)
      assertEquals(201, entry.status)
      assertEquals("***", entry.requestHeaders.toMap()["Authorization"])
      assertTrue(
        entry.requestHeaders
          .toMap()["Content-Type"]
          .orEmpty()
          .startsWith("application/json"),
      )
      assertEquals("""{"note":"hi"}""", entry.requestBody)
      assertTrue(entry.responseBody.orEmpty().contains("\"accessToken\":\"***\""))
    }

  @Test
  fun `network failure is recorded and rethrown`() =
    runTest {
      val client = client { throw IOException("timeout") }

      val result = runCatching { client.newCall(Request.Builder().url("https://api.test/x").build()).execute() }

      assertTrue(result.exceptionOrNull() is IOException)
      val entry = all().single()
      assertTrue(entry.isFailure)
      assertEquals("IOException: timeout", entry.error)
    }

  @Test
  fun `event stream body is never read`() =
    runTest {
      val client = client { it.reply(200, "data: 1\n\n", type = "text/event-stream") }

      client.newCall(Request.Builder().url("https://api.test/events").build()).execute().close()

      assertTrue(
        all()
          .single()
          .responseBody
          .orEmpty()
          .startsWith("<text/event-stream body"),
      )
    }
}
