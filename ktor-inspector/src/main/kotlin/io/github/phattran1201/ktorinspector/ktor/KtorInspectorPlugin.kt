package io.github.phattran1201.ktorinspector.ktor

import io.github.phattran1201.ktorinspector.CapturedBody
import io.github.phattran1201.ktorinspector.HttpCapture
import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.KtorInspectorConfig.Companion.REDACTED
import io.github.phattran1201.ktorinspector.internal.CallTimer
import io.github.phattran1201.ktorinspector.isTextualContentType
import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.call.save
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.plugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.isWebsocket
import io.ktor.util.AttributeKey
import kotlin.coroutines.cancellation.CancellationException

// Set by the client or its body, or masked; the client's own plugins add credentials again.
private val RESEND_SKIPPED_HEADERS =
  setOf("content-type", "content-length", "transfer-encoding", "upgrade", "host", "accept-encoding")

/**
 * Put on a request (`attributes.put(KtorInspectorSkip, Unit)`) to leave it out of the log, e.g. the upload of the log itself,
 * which would otherwise fill the log with copies of it.
 */
public val KtorInspectorSkip: AttributeKey<Unit> = AttributeKey("KtorInspectorSkip")

/**
 * Records every request this client sends into [inspector], and makes this client the one [KtorInspector.resend] uses. Install
 * it after plugins that retry or replay (auth refresh…): the last interceptor runs closest to the network, so each
 * attempt is logged.
 *
 * [allowResend] is asked each time the viewer offers to send a call again. Resending repeats a real call (a POST can
 * create something twice), so it is off unless the app turns it on, e.g. for debug builds or support sessions.
 */
public fun HttpClient.installKtorInspector(
  inspector: KtorInspector,
  allowResend: () -> Boolean = { false },
) {
  plugin(HttpSend).intercept { request ->
    if (KtorInspectorSkip in request.attributes) execute(request) else inspector.capture(request) { execute(it) }
  }
  inspector.resendAllowed = allowResend
  inspector.resender = { entry -> resend(entry, inspector::now) }
}

private suspend fun HttpClient.resend(
  entry: HttpLogEntry,
  now: () -> Long,
): HttpCapture {
  val timer = CallTimer(now)
  val type = entry.requestHeaders.firstOrNull { (name, _) -> name.equals(HttpHeaders.ContentType, true) }?.second
  val captured =
    HttpCapture(0, 0, entry.method, entry.url, entry.requestHeaders, entry.requestBody?.let(CapturedBody::Text))
  val response =
    try {
      request {
        method = HttpMethod.parse(entry.method)
        url(entry.url)
        entry.requestHeaders
          .filterNot { (name, value) -> value == REDACTED || name.lowercase() in RESEND_SKIPPED_HEADERS }
          .forEach { (name, value) -> headers.append(name, value) }
        entry.requestBody?.let { body ->
          val contentType = type?.let { runCatching { ContentType.parse(it) }.getOrNull() } ?: ContentType.Text.Plain
          setBody(TextContent(body, contentType))
        }
      }
    } catch (error: CancellationException) {
      throw error
    } catch (error: ResponseException) {
      error.response
    } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any failure is shown as the call's error
      val (startedAt, took) = timer.finish()
      return captured.copy(startedAtMillis = startedAt, durationMillis = took, error = error)
    }
  val (startedAt, took) = timer.finish()
  return captured.copy(
    startedAtMillis = startedAt,
    durationMillis = took,
    status = response.status.value,
    statusText = response.status.description,
    responseHeaders = response.headers.toPairs(),
    responseBody = response.capturedBody(),
  )
}

private suspend fun HttpResponse.capturedBody(): CapturedBody? {
  val type = headers[HttpHeaders.ContentType]
  return when {
    isTextualContentType(type) -> CapturedBody.Text(bodyAsText())
    type == null -> null
    else -> CapturedBody.Binary(type, headers[HttpHeaders.ContentLength]?.toLongOrNull())
  }
}

/** Runs [execute] and records the call; a textual response comes back saved so callers can still read the body. */
internal suspend fun KtorInspector.capture(
  request: HttpRequestBuilder,
  execute: suspend (HttpRequestBuilder) -> HttpClientCall,
): HttpClientCall {
  val key = callStarted(request.method.value, request.url.buildString())
  try {
    return captureCall(request, key, execute)
  } finally {
    callEnded(key)
  }
}

private suspend fun KtorInspector.captureCall(
  request: HttpRequestBuilder,
  key: Long,
  execute: suspend (HttpRequestBuilder) -> HttpClientCall,
): HttpClientCall {
  val timer = CallTimer(::now)
  val body = request.body as? OutgoingContent
  val headers = request.headers.build().toPairs()
  // Ktor keeps the body's Content-Type on the content, not the header list; a cURL replay needs it.
  val contentType = body?.contentType?.takeIf { headers.none { (name, _) -> name.equals(HttpHeaders.ContentType, true) } }
  val requestHeaders = headers + listOfNotNull(contentType?.let { HttpHeaders.ContentType to it.toString() })
  val url = request.url.buildString()
  val requestBody = body?.toCaptured()

  val call =
    runCatching { execute(request) }.getOrElse { error ->
      if (error !is CancellationException) {
        val (startedAt, took) = timer.finish()
        record(HttpCapture(startedAt, took, request.method.value, url, requestHeaders, requestBody, error = error), key)
      }
      throw error
    }
  val response = call.response
  val responseType = response.headers[HttpHeaders.ContentType]
  // Only a finite text body is read: a WebSocket upgrade or event stream would block here forever.
  val textual =
    !request.url.protocol.isWebsocket() &&
      response.status != HttpStatusCode.SwitchingProtocols &&
      isTextualContentType(responseType)
  val saved = if (textual) call.save() else call
  // Logging must never fail the real call.
  runCatching {
    val (startedAt, took) = timer.finish()
    record(
      HttpCapture(
        startedAtMillis = startedAt,
        durationMillis = took,
        method = request.method.value,
        url = url,
        requestHeaders = requestHeaders,
        requestBody = requestBody,
        status = response.status.value,
        statusText = response.status.description,
        responseHeaders = response.headers.toPairs(),
        responseBody =
          when {
            textual -> CapturedBody.Text(saved.response.bodyAsText())
            responseType == null -> null
            else -> CapturedBody.Binary(responseType, response.headers[HttpHeaders.ContentLength]?.toLongOrNull())
          },
      ),
      key,
    )
  }
  return saved
}

private fun Headers.toPairs(): List<Pair<String, String>> = entries().flatMap { (name, values) -> values.map { name to it } }

private fun OutgoingContent.toCaptured(): CapturedBody? =
  when (this) {
    is TextContent -> {
      CapturedBody.Text(text)
    }

    is OutgoingContent.ByteArrayContent -> {
      val bytes = bytes()
      val type = contentType?.toString()
      when {
        bytes.isEmpty() -> null
        type == null || isTextualContentType(type) -> CapturedBody.Text(bytes.decodeToString())
        else -> CapturedBody.Binary(type, bytes.size.toLong())
      }
    }

    is OutgoingContent.NoContent -> {
      null
    }

    else -> {
      CapturedBody.Streamed(contentType?.toString())
    }
  }
