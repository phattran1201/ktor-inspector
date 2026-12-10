package io.github.phattran1201.ktorinspector

import io.github.phattran1201.ktorinspector.KtorInspectorConfig.Companion.REDACTED
import io.github.phattran1201.ktorinspector.internal.compactJson
import io.github.phattran1201.ktorinspector.internal.readableBody
import io.github.phattran1201.ktorinspector.internal.splitTruncation
import kotlin.time.Instant

private const val HTTP_ERROR_STATUS_MIN = 400
internal const val ENTRY_SEPARATOR = "\n\n==========\n\n"

/** A failed call: no response at all, or a 4xx/5xx status. */
public fun isHttpFailure(
  status: Int?,
  error: String?,
): Boolean = error != null || (status ?: 0) >= HTTP_ERROR_STATUS_MIN

/**
 * One row of the timeline, kept for every call. [problem] is a readable reason for a failed call (the server's
 * `message`, "Request timed out"…); [hasDetail] is false when headers and bodies were not kept; [resendProblem] says
 * why the stored request cannot be sent again (masked values, a cut body), or is null when it can.
 */
public data class HttpLogSummary(
  val id: Long,
  val startedAtMillis: Long,
  val durationMillis: Long,
  val method: String,
  val url: String,
  val status: Int?,
  val error: String?,
  val problem: String? = null,
  val hasDetail: Boolean = true,
  val resendProblem: String? = null,
) {
  public val isFailure: Boolean get() = isHttpFailure(status, error)

  /** Why this call cannot be sent again as stored, also when its request was dropped; null when it can. */
  public val cannotResend: String? get() = resendProblem ?: if (hasDetail) null else "The request was not kept."

  /** One plain line for a support report. */
  public fun toTimelineLine(): String =
    listOfNotNull(
      Instant.fromEpochMilliseconds(startedAtMillis).toString(),
      method,
      url,
      status?.toString() ?: "FAILED",
      "$durationMillis ms",
      problem?.let { "— $it" },
    ).joinToString("  ")
}

/**
 * A call sent and not answered yet ([KtorInspector.pending]); [key] tells it apart. [endedAtMillis] is set once it has its
 * answer and is waiting for its timeline row, so the list never shows neither.
 */
public data class HttpLogPending(
  val key: Long,
  val startedAtMillis: Long,
  val method: String,
  val url: String,
  val endedAtMillis: Long? = null,
)

/**
 * One stored call, already masked. Bodies of binary or streamed content are a `<type body, N bytes>` stand-in.
 * [responseKept] is false when only the request was stored; [KtorInspector.resend] can fetch a fresh response.
 */
public data class HttpLogEntry(
  val id: Long = 0,
  val startedAtMillis: Long,
  val durationMillis: Long,
  val method: String,
  val url: String,
  val requestHeaders: List<Pair<String, String>>,
  val requestBody: String?,
  val status: Int? = null,
  val statusText: String = "",
  val responseHeaders: List<Pair<String, String>> = emptyList(),
  val responseBody: String? = null,
  val error: String? = null,
  val responseKept: Boolean = true,
) {
  public val isFailure: Boolean get() = isHttpFailure(status, error)

  /** `200 OK` or `FAILED`. */
  public val statusLabel: String get() = status?.let { "$it $statusText".trim() } ?: "FAILED"

  /** Plain-text block for copy/share; the time is UTC ISO-8601 like every technical log. */
  public fun toShareText(): String =
    buildString {
      appendLine("${Instant.fromEpochMilliseconds(startedAtMillis)}  $method $url")
      appendLine("→ $statusLabel · $durationMillis ms")
      error?.let { appendLine("Error: $it") }
      appendSection("Request headers", requestHeaders.toHeaderLines())
      appendSection("Request body", requestBody?.let(::readableBody))
      appendSection("Response headers", responseHeaders.toHeaderLines())
      appendSection("Response body", if (responseKept) responseBody?.let(::readableBody) else RESPONSE_NOT_KEPT)
    }.trimEnd()

  /** Replayable cURL; masked values stay `***`, so whoever runs it supplies their own credentials. */
  public fun toCurl(): String {
    val parts = mutableListOf("curl -X $method ${shellQuote(url)}")
    val compressed = requestHeaders.any { (name, _) -> name.equals(ACCEPT_ENCODING, true) }
    requestHeaders
      .filterNot { (name, _) -> name.equals(ACCEPT_ENCODING, true) || name.equals(CONTENT_LENGTH, true) }
      .forEach { (name, value) -> parts += "-H ${shellQuote("$name: $value")}" }
    if (compressed) parts += "--compressed"
    requestBody?.takeUnless(::isBodyPlaceholder)?.let { parts += "--data-raw ${shellQuote(compactJson(splitTruncation(it).first))}" }
    return parts.joinToString(" \\\n  ")
  }
}

/** Several calls for one paste or attachment, optionally under a [header] (app version, device…). */
public fun List<HttpLogEntry>.toShareText(header: String? = null): String =
  (listOfNotNull(header) + map { it.toShareText() }).joinToString(ENTRY_SEPARATOR)

public fun List<HttpLogEntry>.toCurl(): String = joinToString("\n\n") { it.toCurl() }

/** True for the `<type body, N bytes>` stand-in recorded when a body is binary or streamed. */
/** Why a masked request ([url], [body]) cannot be sent again, or null when it can. */
internal fun requestResendProblem(
  url: String,
  body: String?,
): String? =
  when {
    body != null && (isBodyPlaceholder(body) || splitTruncation(body).second != null) -> "The request body was not kept whole."
    // A masked password or token would be sent as `***`: a failed sign-in at best.
    REDACTED in url || body?.contains(REDACTED) == true -> "The request has masked values (password, token…)."
    else -> null
  }

public fun isBodyPlaceholder(body: String): Boolean = body.startsWith("<") && (body.endsWith(" body>") || body.endsWith(" bytes>"))

private const val ACCEPT_ENCODING = "Accept-Encoding"
private const val RESPONSE_NOT_KEPT = "(not kept)"
private const val CONTENT_LENGTH = "Content-Length"

private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

internal fun List<Pair<String, String>>.toHeaderLines(): String = joinToString("\n") { (name, value) -> "$name: $value" }

// HTTP forbids newlines inside a header, so `name: value` lines split back losslessly.
internal fun String.toHeaderPairs(): List<Pair<String, String>> =
  lineSequence()
    .filter { it.isNotBlank() }
    .map { it.substringBefore(": ") to it.substringAfter(": ", "") }
    .toList()

private fun StringBuilder.appendSection(
  title: String,
  content: String?,
) {
  if (content.isNullOrBlank()) return
  appendLine()
  appendLine("--- $title ---")
  appendLine(content)
}
