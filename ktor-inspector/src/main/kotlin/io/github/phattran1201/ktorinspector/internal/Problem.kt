package io.github.phattran1201.ktorinspector.internal

import io.github.phattran1201.ktorinspector.CapturedBody
import io.github.phattran1201.ktorinspector.HttpCapture
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Error bodies are small; a bigger one is not read for its message. */
private const val MAX_PROBLEM_BODY_CHARS = 64_000
private const val MAX_PROBLEM_CHARS = 300
private val MESSAGE_KEYS = listOf("message", "error_description", "error", "detail", "title", "errors", "msg")

/**
 * Why a failed call failed, in words a cashier can read out: the server's own message when the body has one, else a
 * description of the network error or the status line.
 */
internal fun problemOf(capture: HttpCapture): String? {
  capture.error?.let { return networkProblem(it) }
  val body = (capture.responseBody as? CapturedBody.Text)?.value?.takeIf { it.length <= MAX_PROBLEM_BODY_CHARS }
  val message = body?.let(::parseJsonOrNull)?.let(::messageIn)
  return (message ?: listOfNotNull(capture.status, capture.statusText.ifBlank { null }).joinToString(" ").ifBlank { null })
    ?.take(MAX_PROBLEM_CHARS)
}

private fun networkProblem(error: Throwable): String {
  val name = error::class.simpleName.orEmpty()
  return when {
    "Timeout" in name -> "Request timed out"
    name == "UnknownHostException" || name == "ConnectException" || name == "NoRouteToHostException" -> "No connection to the server"
    name.startsWith("SSL") -> "Secure connection failed"
    else -> error.message?.takeIf { it.isNotBlank() } ?: name
  }
}

/** The first message-like text: `{"message": …}`, `{"error": {"message": …}}`, `{"errors": [{"message": …}]}`… */
private fun messageIn(element: JsonElement): String? =
  when (element) {
    is JsonPrimitive -> element.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    is JsonArray -> element.firstNotNullOfOrNull(::messageIn)
    is JsonObject -> MESSAGE_KEYS.firstNotNullOfOrNull { key -> element[key]?.let(::messageIn) }
  }
