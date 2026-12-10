package io.github.phattran1201.ktorinspector.internal

import io.github.phattran1201.ktorinspector.CapturedBody
import io.github.phattran1201.ktorinspector.HttpCapture
import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspectorConfig
import io.github.phattran1201.ktorinspector.KtorInspectorConfig.Companion.REDACTED
import io.github.phattran1201.ktorinspector.isHttpFailure
import io.github.phattran1201.ktorinspector.requestResendProblem
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement

/** Key names and escapes make the shrunk text a little longer than its budget; each retry scales the budget down. */
private const val FIT_ATTEMPTS = 3

// A JSON `"key": value` pair whose value is a string (possibly cut off by truncation) or a number.
private val JSON_KEY_VALUE = Regex("\"([A-Za-z0-9_\\-]+)\"(\\s*:\\s*)(\"(?:[^\"\\\\]|\\\\.)*(?:\"|$)|-?\\d+(?:\\.\\d+)?)")

// Also matches a JWT cut short by truncation.
private val JWT = Regex("eyJ[A-Za-z0-9_-]{8,}(?:\\.[A-Za-z0-9_-]*){0,2}")
private val SENSITIVE_QUERY = Regex("([?&][^=&#]*(?:token|passcode|password|secret)[^=&#]*=)[^&#]*", RegexOption.IGNORE_CASE)

/** Turns a raw [HttpCapture] into the masked [HttpLogEntry] that is stored. */
internal class Redactor(
  private val config: KtorInspectorConfig,
) {
  private val sensitiveHeaders = config.sensitiveHeaders.map { it.lowercase() }.toSet()
  private val sensitiveKeys = config.sensitiveKeys.map(::normalizeKey).toSet()

  /** The timeline row: the masked URL, whether its masked request can be sent again, and a failure's [problemOf]. */
  fun summarize(
    capture: HttpCapture,
    id: Long,
  ): HttpLogSummary {
    val error = errorText(capture.error)
    val problem = if (isHttpFailure(capture.status, error)) problemOf(capture)?.replace(JWT, REDACTED) else null
    val url = redactUrl(capture.url)
    val requestBody = describe(capture.requestBody, config.credentialPaths.any(capture.url::contains))
    return HttpLogSummary(
      id = id,
      startedAtMillis = startedAt(capture),
      durationMillis = capture.durationMillis,
      method = capture.method.uppercase(),
      url = url,
      status = capture.status,
      error = error,
      problem = problem,
      resendProblem = requestResendProblem(url, requestBody),
    )
  }

  // The server Date header is right even when the local clock is not.
  private fun startedAt(capture: HttpCapture): Long =
    capture.responseHeaders.headerValue("Date")?.let(::parseHttpDate) ?: capture.startedAtMillis

  private fun errorText(error: Throwable?): String? = error?.let { listOfNotNull(it::class.simpleName, it.message).joinToString(": ") }

  fun redact(
    capture: HttpCapture,
    id: Long = 0,
    keepResponse: Boolean = true,
  ): HttpLogEntry {
    val credentialCall = config.credentialPaths.any(capture.url::contains)
    return HttpLogEntry(
      id = id,
      startedAtMillis = startedAt(capture),
      durationMillis = capture.durationMillis,
      method = capture.method.uppercase(),
      url = redactUrl(capture.url),
      requestHeaders = redactHeaders(capture.requestHeaders),
      requestBody = describe(capture.requestBody, credentialCall),
      status = capture.status,
      statusText = capture.statusText,
      responseHeaders = redactHeaders(capture.responseHeaders),
      responseBody = if (keepResponse) describe(capture.responseBody, credentialCall) else null,
      error = errorText(capture.error),
      responseKept = keepResponse,
    )
  }

  fun redactUrl(url: String): String = url.replace(SENSITIVE_QUERY, "$1$REDACTED").replace(JWT, REDACTED)

  fun redactHeaders(headers: List<Pair<String, String>>): List<Pair<String, String>> =
    headers.map { (name, value) -> name to if (name.lowercase() in sensitiveHeaders) REDACTED else value.replace(JWT, REDACTED) }

  fun redactBody(
    raw: String,
    credentialCall: Boolean,
  ): String? {
    if (raw.isEmpty()) return null
    // Masked whole before any cut, so a cut never splits a credential out of its key.
    val masked =
      raw
        .take(config.maxCaptureChars)
        .replace(JSON_KEY_VALUE) { match ->
          val (key, separator) = match.destructured
          if (isSensitiveKey(key, credentialCall)) "\"$key\"$separator\"$REDACTED\"" else match.value
        }.replace(JWT, REDACTED)
    // Stored as sent: the viewer and the share text format it, and pretty-printing here would only eat the size cap.
    if (masked.length <= config.maxBodyChars) return masked
    val root = parseJsonOrNull(masked) ?: if (raw.length > config.maxCaptureChars) repairJson(masked) else null
    return root?.let(::fitJson) ?: (masked.take(config.maxBodyChars) + truncationNote(config.maxBodyChars))
  }

  /** Every field still shows; only the lists and texts too big for [KtorInspectorConfig.maxBodyChars] are cut. */
  private fun fitJson(root: JsonElement): String? {
    var budget = config.maxBodyChars
    repeat(FIT_ATTEMPTS) {
      val text = shrinkJson(root, budget).toString()
      if (text.length <= config.maxBodyChars) return text + shortenedNote(config.maxBodyChars)
      budget = (budget.toLong() * config.maxBodyChars / text.length).toInt() - 1
    }
    return null
  }

  private fun describe(
    body: CapturedBody?,
    credentialCall: Boolean,
  ): String? =
    when (body) {
      null -> null
      is CapturedBody.Text -> redactBody(body.value, credentialCall)
      is CapturedBody.Binary -> "<${body.contentType ?: "binary"} body, ${body.byteCount ?: "?"} bytes>"
      is CapturedBody.Streamed -> "<${body.contentType ?: "streamed"} body>"
    }

  // On a credential call (login, refresh, passcode) a bare `data` string is the token itself.
  private fun isSensitiveKey(
    key: String,
    credentialCall: Boolean,
  ): Boolean {
    val k = normalizeKey(key)
    return "password" in k ||
      "passcode" in k ||
      "secret" in k ||
      k.endsWith("token") ||
      k.endsWith("apikey") ||
      k in sensitiveKeys ||
      (credentialCall && k == "data")
  }
}

private fun normalizeKey(key: String): String = key.lowercase().replace("_", "").replace("-", "")

private fun List<Pair<String, String>>.headerValue(name: String): String? = firstOrNull { it.first.equals(name, true) }?.second

private val HTTP_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val SECONDS_PER_DAY = 86_400L
private const val MILLIS_PER_SECOND = 1_000L

/** The IMF-fixdate of an HTTP `Date` header (`Tue, 08 Dec 2026 10:00:00 GMT`), always UTC; null for any other form. */
internal fun parseHttpDate(value: String): Long? =
  runCatching {
    val parts = value.substringAfter(", ").split(' ')
    val (hour, minute, second) = parts[3].split(':').map(String::toLong)
    val days = LocalDate(parts[2].toInt(), HTTP_MONTHS.indexOf(parts[1]) + 1, parts[0].toInt()).toEpochDays().toLong()
    (days * SECONDS_PER_DAY + hour * SECONDS_PER_HOUR + minute * SECONDS_PER_MINUTE + second) * MILLIS_PER_SECOND
  }.getOrNull()
