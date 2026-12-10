package io.github.phattran1201.ktorinspector

/** A request or response body as an HTTP-client adapter saw it, before masking. */
public sealed interface CapturedBody {
  /** A finite text body (JSON, XML, form, plain text). */
  public class Text(
    public val value: String,
  ) : CapturedBody

  /** Bytes that are not text; only the type and size are logged. */
  public class Binary(
    public val contentType: String?,
    public val byteCount: Long?,
  ) : CapturedBody

  /** A one-shot or streamed body that cannot be read without consuming it. */
  public class Streamed(
    public val contentType: String?,
  ) : CapturedBody
}

/**
 * One finished (or failed) call, raw. Adapters (`ktor-inspector-ktor`, `ktor-inspector-okhttp`, or your own) build it and hand it to
 * [KtorInspector.record], which masks it and writes it in the background.
 */
public data class HttpCapture(
  val startedAtMillis: Long,
  val durationMillis: Long,
  val method: String,
  val url: String,
  val requestHeaders: List<Pair<String, String>>,
  val requestBody: CapturedBody? = null,
  val status: Int? = null,
  val statusText: String = "",
  val responseHeaders: List<Pair<String, String>> = emptyList(),
  val responseBody: CapturedBody? = null,
  val error: Throwable? = null,
)

/**
 * True for a finite text body worth reading: `text/` (except event streams, which never end), JSON, XML and form
 * data. [contentType] is a raw header value such as `application/json; charset=utf-8`.
 */
public fun isTextualContentType(contentType: String?): Boolean {
  val mime = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
  val type = mime.substringBefore('/')
  val subtype = mime.substringAfter('/', "")
  return (type == "text" && subtype != "event-stream") ||
    "json" in subtype ||
    "xml" in subtype ||
    mime == "application/x-www-form-urlencoded"
}
