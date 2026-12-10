package io.github.phattran1201.ktorinspector

/**
 * How [KtorInspector] stores and masks calls. Everything is masked before it is written, so a copied or shared log never
 * carries a credential.
 *
 * @param clock epoch millis for each call, e.g. `System::currentTimeMillis`, or a server-synced clock when the device
 *   clock may be wrong.
 * @param retentionMillis how long a call stays on the timeline, by [clock]; an older call goes, with its detail.
 * @param capacity most calls on the timeline even within [retentionMillis]; past it the oldest go first.
 * @param maxStorageChars size in bytes of all stored full calls together; the oldest full calls are dropped past it
 *   (their timeline rows stay), and the newest one is always kept.
 * @param maxBodyChars stored size of a request/response body, which bounds the memory a call takes when it is opened.
 *   A bigger JSON body keeps every field and has only its long lists and texts cut; other text is cut at the end.
 * @param maxCaptureChars how much of a body is read to do that; past it the JSON is closed at the cut and shrunk, and
 *   a list's "more items" count only covers what was read. Each char read costs memory while the call is masked.
 * @param sensitiveHeaders header names (any case) whose value is replaced by `***`.
 * @param sensitiveKeys JSON keys (any case, `_`/`-` ignored) masked on top of the built-in rule: any key containing
 *   `password`, `passcode` or `secret`, or ending in `token` / `apikey`.
 * @param credentialPaths URL fragments of login/refresh calls; there a bare `data` field is the token itself and is
 *   masked too.
 * @param directoryName folder under the app's no-backup files dir holding one file per call.
 * @param onError storage failures; logging never fails the real HTTP call, so this is the only place they surface.
 */
public class KtorInspectorConfig(
  public val clock: () -> Long,
  public val retentionMillis: Long = DEFAULT_RETENTION_MILLIS,
  public val capacity: Int = DEFAULT_CAPACITY,
  public val maxStorageChars: Long = DEFAULT_MAX_STORAGE_CHARS,
  public val maxBodyChars: Int = DEFAULT_MAX_BODY_CHARS,
  public val maxCaptureChars: Int = DEFAULT_MAX_CAPTURE_CHARS,
  public val sensitiveHeaders: Set<String> = DEFAULT_SENSITIVE_HEADERS,
  public val sensitiveKeys: Set<String> = DEFAULT_SENSITIVE_KEYS,
  public val credentialPaths: Set<String> = emptySet(),
  public val directoryName: String = DEFAULT_DIRECTORY_NAME,
  public val onError: (Throwable) -> Unit = {},
) {
  public companion object {
    public const val DEFAULT_RETENTION_MILLIS: Long = 24 * 60 * 60 * 1_000L
    public const val DEFAULT_CAPACITY: Int = 10_000
    public const val DEFAULT_MAX_BODY_CHARS: Int = 200_000
    public const val DEFAULT_MAX_CAPTURE_CHARS: Int = 1_000_000
    public const val DEFAULT_MAX_STORAGE_CHARS: Long = 20_000_000
    public const val DEFAULT_DIRECTORY_NAME: String = "ktor-inspector"
    public const val REDACTED: String = "***"

    public val DEFAULT_SENSITIVE_HEADERS: Set<String> =
      setOf("authorization", "proxy-authorization", "cookie", "set-cookie", "x-api-key")

    public val DEFAULT_SENSITIVE_KEYS: Set<String> =
      setOf("pin", "pincode", "cvv", "cvc", "cardnumber", "pan", "access", "refresh", "authorization")
  }
}
