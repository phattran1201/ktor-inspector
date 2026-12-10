package io.github.phattran1201.ktorinspector.okhttp

import io.github.phattran1201.ktorinspector.CapturedBody
import io.github.phattran1201.ktorinspector.HttpCapture
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.internal.CallTimer
import io.github.phattran1201.ktorinspector.isTextualContentType
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException

private const val HTTP_SWITCHING_PROTOCOLS = 101

// UTF-8 is at most 4 bytes a char; one extra char lets the log see that the body was cut.
private const val BYTES_PER_CHAR = 4L

/**
 * Records every call of the OkHttp (or Retrofit) client into [inspector]. Add it with `addInterceptor`, so bodies are
 * seen after gzip is undone and each retry by an outer interceptor is logged.
 */
public class KtorInspectorInterceptor(
  private val inspector: KtorInspector,
) : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val key = inspector.callStarted(chain.request().method, chain.request().url.toString())
    try {
      return capture(chain, key)
    } finally {
      inspector.callEnded(key)
    }
  }

  private fun capture(
    chain: Interceptor.Chain,
    key: Long,
  ): Response {
    val request = chain.request()
    val timer = CallTimer(inspector::now)
    val requestHeaders = request.headers.toPairs() + request.missingContentType()
    val requestBody = request.body?.let { runCatching { captureRequestBody(it) }.getOrNull() }

    val response =
      try {
        chain.proceed(request)
      } catch (error: IOException) {
        val (startedAt, took) = timer.finish()
        inspector.record(
          HttpCapture(
            startedAt,
            took,
            request.method,
            request.url.toString(),
            requestHeaders,
            requestBody,
            error = error,
          ),
          key,
        )
        throw error
      }
    // Logging must never fail the real call.
    runCatching {
      val (startedAt, took) = timer.finish()
      inspector.record(
        HttpCapture(
          startedAtMillis = startedAt,
          durationMillis = took,
          method = request.method,
          url = request.url.toString(),
          requestHeaders = requestHeaders,
          requestBody = requestBody,
          status = response.code,
          statusText = response.message,
          responseHeaders = response.headers.toPairs(),
          responseBody = captureResponseBody(response),
        ),
        key,
      )
    }
    return response
  }

  private fun captureRequestBody(body: RequestBody): CapturedBody? {
    val type = body.contentType()?.toString()
    val length = body.contentLength()
    return when {
      length == 0L -> null
      body.isDuplex() || body.isOneShot() -> CapturedBody.Streamed(type)
      type != null && !isTextualContentType(type) -> CapturedBody.Binary(type, length.takeIf { it >= 0 })
      else -> CapturedBody.Text(Buffer().also(body::writeTo).readUtf8().take(inspector.config.maxCaptureChars + 1))
    }
  }

  private fun captureResponseBody(response: Response): CapturedBody? {
    val type = response.header("Content-Type") ?: return null
    // Only a finite text body is peeked: a WebSocket upgrade or event stream would block here forever.
    if (response.code == HTTP_SWITCHING_PROTOCOLS || !isTextualContentType(type)) {
      return CapturedBody.Binary(type, response.header("Content-Length")?.toLongOrNull())
    }
    val limit = (inspector.config.maxCaptureChars + 1) * BYTES_PER_CHAR
    return CapturedBody.Text(response.peekBody(limit).string())
  }
}

private fun Headers.toPairs(): List<Pair<String, String>> = map { (name, value) -> name to value }

// OkHttp keeps the body's Content-Type on the body until the network layer; a cURL replay needs it.
private fun Request.missingContentType(): List<Pair<String, String>> {
  val type = body?.contentType() ?: return emptyList()
  return if (header("Content-Type") == null) listOf("Content-Type" to type.toString()) else emptyList()
}
