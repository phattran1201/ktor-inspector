package io.github.phattran1201.ktorinspector

import android.content.Context
import io.github.phattran1201.ktorinspector.internal.FileHttpLogStorage
import io.github.phattran1201.ktorinspector.internal.HttpLogStorage
import io.github.phattran1201.ktorinspector.internal.InMemoryHttpLogStorage
import io.github.phattran1201.ktorinspector.internal.Redactor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

// Raw captures wait here, bodies and all, so the queue stays short; a burst drops the oldest.
private const val WRITE_BUFFER = 16

// One pass of the writer for a burst of calls.
private const val MAX_BATCH = 16

// Successful calls kept whole in memory only, so the few before a failure (or one opened in the viewer) still have detail.
private const val RECENT_CALLS = 20
private const val RECENT_BODY_CHARS = 2_000_000L

// Calls read from storage at a time while building the support report.
private const val REPORT_CHUNK = 20

// A capture on its way to storage, with the running call it ends (or NO_PENDING).
internal class Queued(
  val capture: HttpCapture,
  val pendingKey: Long,
)

internal const val NO_PENDING = 0L

// How long an ended call may wait for its row before its pending row goes anyway.
internal const val PENDING_LINGER_MILLIS = 3_000L

// Calls stored with a failure, so the report shows what led to it.
private const val CONTEXT_CALLS = 3

// An upload to support: timeline parts at most, parts in flight at once, id length, URL length in a part's message.
private const val SUPPORT_TIMELINE_PARTS = 3
private const val SUPPORT_PARALLEL_SENDS = 4
private const val REPORT_ID_CHARS = 8
private const val MESSAGE_URL_CHARS = 300

/**
 * The request log, a flight recorder: every call adds one timeline row and its request (headers and body), so it can be
 * copied as cURL or [resend]. Responses are kept for failed calls (with the [CONTEXT_CALLS] before them), in
 * diagnostic mode, or when a call is opened. Keep one instance per directory (an app-wide singleton).
 */
public class KtorInspector internal constructor(
  private val storage: HttpLogStorage,
  public val config: KtorInspectorConfig,
  private val dispatcher: CoroutineDispatcher,
) {
  private val redactor = Redactor(config)

  // Masking and storing run here, never on the HTTP call.
  private val captures = Channel<Queued>(WRITE_BUFFER, BufferOverflow.DROP_OLDEST)

  // Guards storage, the recent calls and the id counter: the writer and the viewer both reach them.
  private val lock = Mutex()
  private val recent = ArrayDeque<RecentCall>()
  private val recentIds = MutableStateFlow(emptySet<Long>())
  private var nextId = 0L
  private val diagnostic = MutableStateFlow<Long?>(null)
  private val floatingState = MutableStateFlow(KtorInspectorFloating())
  private val running = MutableStateFlow(0)
  private val pendingCalls = MutableStateFlow<List<HttpLogPending>>(emptyList())
  private val pendingKeys = AtomicLong()
  private val awaitingRows: MutableSet<Long> = ConcurrentHashMap.newKeySet()

  // Set by the adapter whose client can send a request again (see installKtorInspector).
  @Volatile
  internal var resender: (suspend (HttpLogEntry) -> HttpCapture)? = null

  @Volatile
  internal var resendAllowed: () -> Boolean = { false }

  private class RecentCall(
    val id: Long,
    val capture: HttpCapture,
    val chars: Long,
  )

  init {
    CoroutineScope(SupervisorJob() + dispatcher).launch {
      runCatching {
        lock.withLock {
          nextId = storage.lastId() + 1
          // Drops what expired while the app was closed, and the extra lines kept between compactions.
          storage.append(emptyList(), config.capacity, retentionStart())
          diagnostic.value = storage.loadDiagnosticUntil()?.takeIf { it > now() }
          // Unless the viewer already changed it while this was loading.
          storage.loadFloating()?.let { floatingState.compareAndSet(KtorInspectorFloating(), it) }
        }
      }.onFailure(config.onError)
      for (first in captures) {
        val batch = mutableListOf(first)
        while (batch.size < MAX_BATCH) batch += captures.tryReceive().getOrNull() ?: break
        runCatching { lock.withLock { store(batch.map { it.capture }) } }.onFailure(config.onError)
        // After the rows are out, so a running call turns into its row without a gap.
        settle(batch.mapTo(HashSet()) { it.pendingKey })
      }
    }
  }

  /** Newest first; a call whose detail is only in memory counts as having one, since opening it stores it. */
  public val summaries: Flow<List<HttpLogSummary>> =
    combine(storage.observeSummaries(), recentIds) { rows, inMemory ->
      if (inMemory.isEmpty()) rows else rows.map { if (!it.hasDetail && it.id in inMemory) it.copy(hasDetail = true) else it }
    }.flowOn(dispatcher)

  /** When diagnostic mode ends (epoch millis of [KtorInspectorConfig.clock]), or null when it is off. */
  public val diagnosticUntil: StateFlow<Long?> = diagnostic.asStateFlow()

  /** Full calls for [ids], newest first; a call still in memory is stored now, so it outlives a restart. */
  public suspend fun entries(ids: Collection<Long>): List<HttpLogEntry> =
    withContext(dispatcher) {
      lock.withLock {
        val wanted = ids.toSet()
        persist(recent.filter { it.id in wanted })
        storage.byIds(wanted.toList()).sortedByDescending { it.id }
      }
    }

  public suspend fun clear() {
    withContext(dispatcher) {
      lock.withLock {
        storage.clear()
        recent.clear()
        recentIds.value = emptySet()
      }
    }
  }

  /** Queues [capture] to be masked and stored in the background; returns at once and never throws. */
  public fun record(capture: HttpCapture) {
    record(capture, NO_PENDING)
  }

  /** [pendingKey] is the running call this capture ends; its pending row stays until this capture's row is stored. */
  internal fun record(
    capture: HttpCapture,
    pendingKey: Long,
  ) {
    if (pendingKey != NO_PENDING) awaitingRows += pendingKey
    captures.trySend(Queued(capture, pendingKey))
  }

  /** Keeps every call whole for [durationMillis], for reproducing a problem; it ends by itself, even across restarts. */
  public suspend fun startDiagnostic(durationMillis: Long = DEFAULT_DIAGNOSTIC_MILLIS) {
    val until = now() + durationMillis
    diagnostic.value = until
    withContext(dispatcher) { lock.withLock { storage.saveDiagnosticUntil(until) } }
  }

  public suspend fun stopDiagnostic() {
    diagnostic.value = null
    withContext(dispatcher) { lock.withLock { storage.saveDiagnosticUntil(null) } }
  }

  /** Calls sent and not answered yet, as the adapters see them. */
  public val inFlight: StateFlow<Int> = running.asStateFlow()

  /** The calls of [inFlight], newest first, with their masked URL; each joins [summaries] once it ends. */
  public val pending: StateFlow<List<HttpLogPending>> = pendingCalls.asStateFlow()

  /** Returns the key to hand back to [callEnded]. */
  internal fun callStarted(
    method: String,
    url: String,
  ): Long {
    val call = HttpLogPending(pendingKeys.incrementAndGet(), now(), method.uppercase(), redactor.redactUrl(url))
    pendingCalls.update { listOf(call) + it }
    running.update { it + 1 }
    return call.key
  }

  /** A call that recorded a capture stays pending until its row is stored; one that did not (cancelled) goes now. */
  internal fun callEnded(key: Long) {
    val ended = now()
    pendingCalls.update { calls ->
      calls.mapNotNull { call ->
        when {
          call.key != key -> call
          key in awaitingRows -> call.copy(endedAtMillis = ended)
          else -> null
        }
      }
    }
    running.update { (it - 1).coerceAtLeast(0) }
  }

  // A capture dropped by a full queue never gets a row: its pending row goes after a short wait instead.
  private fun settle(stored: Set<Long>) {
    awaitingRows -= stored
    val stale = now() - PENDING_LINGER_MILLIS
    pendingCalls.update { calls -> calls.filterNot { it.key in stored || (it.endedAtMillis ?: Long.MAX_VALUE) < stale } }
  }

  /** The floating mini log over the app: whether it shows, how and where. */
  public val floating: StateFlow<KtorInspectorFloating> = floatingState.asStateFlow()

  public suspend fun updateFloating(change: (KtorInspectorFloating) -> KtorInspectorFloating) {
    floatingState.update(change)
    // Saves the latest value, so two quick changes can never be written in the wrong order.
    withContext(dispatcher) { lock.withLock { storage.saveFloating(floatingState.value) } }
  }

  public fun isDiagnosticOn(): Boolean = (diagnostic.value ?: 0) > now()

  /**
   * One text for support: [header], the whole timeline, then the calls whose response was kept, newest first, until the
   * text reaches [REPORT_MAX_CHARS]. Calls that kept only their request are in the timeline line alone.
   */
  public suspend fun supportReport(header: String? = null): String {
    val rows = summaries.first()
    val timeline = "--- Timeline, newest first (${rows.size} calls) ---\n" + rows.joinToString("\n") { it.toTimelineLine() }
    val parts = listOfNotNull(header, timeline).toMutableList()
    var chars = parts.sumOf { it.length }.toLong()
    var left = 0
    // Read a few at a time: the stored calls together can be far larger than the report may be.
    for (chunk in rows.filter { it.hasDetail }.map { it.id }.chunked(REPORT_CHUNK)) {
      for (call in entries(chunk).filter { it.responseKept }) {
        val text = call.toShareText()
        if (chars + text.length > REPORT_MAX_CHARS) left++ else parts += text.also { chars += it.length }
      }
    }
    if (left > 0) parts += "--- $left more kept calls left out to keep this report small; open them in the app ---"
    return parts.joinToString(ENTRY_SEPARATOR)
  }

  /**
   * The log as JSON parts for a log endpoint, each at most [maxChars]: one part with the timeline ([header], counts, a
   * line a call) and the calls (`callDetails`) when it all fits; otherwise the timeline, then one part per call with
   * headers and bodies, newest first. At most [maxCalls] calls: those of [ids], or else every call whose response was
   * kept.
   */
  public suspend fun supportParts(
    ids: Collection<Long>? = null,
    header: String? = null,
    reportId: String = newReportId(),
    maxChars: Int = SUPPORT_PART_MAX_CHARS,
    maxCalls: Int = SUPPORT_MAX_CALLS,
  ): List<KtorInspectorSupportPart> =
    withContext(dispatcher) {
      val wanted = ids?.toSet()
      val rows = summaries.first().filter { wanted == null || it.id in wanted }
      val calls = mutableListOf<HttpLogEntry>()
      val withDetail = rows.filter { it.hasDetail }.map { it.id }
      var read = 0
      // Read a few at a time and stop when full: the stored calls together can be far larger than an upload may be.
      while (calls.size < maxCalls && read < withDetail.size) {
        val chunk = withDetail.subList(read, minOf(read + REPORT_CHUNK, withDetail.size))
        read += chunk.size
        calls += entries(chunk).filter { wanted != null || it.responseKept }.take(maxCalls - calls.size)
      }
      val timeline = timelineParts(rows, header, maxChars, SUPPORT_TIMELINE_PARTS, calls.size, moreCalls = read < withDetail.size)
      val details = calls.map { callData(it, maxChars) }
      val failed = rows.count { it.isFailure }
      mergedOrNull(timeline, details, maxChars)?.let { merged ->
        val level =
          when {
            calls.any { it.isFailure } -> KtorInspectorSupportLevel.ERROR
            failed > 0 -> KtorInspectorSupportLevel.WARN
            else -> KtorInspectorSupportLevel.INFO
          }
        val message = "Network Inspector $reportId · ${rows.size} calls, $failed failed · ${calls.size} with details"
        return@withContext listOf(KtorInspectorSupportPart(reportId, 1, 1, level, message, numbered(reportId, 1, 1, merged)))
      }
      val count = timeline.size + calls.size
      timeline.mapIndexed { i, data ->
        KtorInspectorSupportPart(
          reportId = reportId,
          index = i + 1,
          count = count,
          level = if (failed > 0) KtorInspectorSupportLevel.WARN else KtorInspectorSupportLevel.INFO,
          message = "Network Inspector $reportId · timeline ${i + 1}/${timeline.size} · ${rows.size} calls, $failed failed",
          dataJson = numbered(reportId, i + 1, count, data),
        )
      } +
        calls.mapIndexed { i, call ->
          val index = timeline.size + i + 1
          KtorInspectorSupportPart(
            reportId = reportId,
            index = index,
            count = count,
            level = if (call.isFailure) KtorInspectorSupportLevel.ERROR else KtorInspectorSupportLevel.INFO,
            message = "Network Inspector $reportId · ${call.method} ${call.url.substringBefore('?').take(MESSAGE_URL_CHARS)} → ${call.statusLabel}",
            dataJson = numbered(reportId, index, count, details[i]),
          )
        }
    }

  /**
   * Builds [supportParts] and hands them to [sender] a few at a time, stopping at the first part it does not accept.
   * [onProgress] gets the parts sent so far and the total.
   */
  public suspend fun sendToSupport(
    sender: KtorInspectorSupportSender,
    ids: Collection<Long>? = null,
    header: String? = null,
    onProgress: (sent: Int, total: Int) -> Unit = { _, _ -> },
  ): KtorInspectorSendResult {
    val reportId = newReportId()
    val parts = supportParts(ids, header, reportId)
    var sent = 0
    onProgress(sent, parts.size)
    for (batch in parts.chunked(SUPPORT_PARALLEL_SENDS)) {
      val accepted = coroutineScope { batch.map { async { sender.trySend(it) } }.awaitAll() }
      sent += accepted.count { it }
      onProgress(sent, parts.size)
      if (!accepted.all { it }) break
    }
    return KtorInspectorSendResult(reportId, sent, parts.size)
  }

  private suspend fun KtorInspectorSupportSender.trySend(part: KtorInspectorSupportPart): Boolean =
    try {
      send(part)
    } catch (error: CancellationException) {
      throw error
    } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // the sender's failure is a part not sent
      config.onError(error)
      false
    }

  /** Whether this app lets the viewer send calls again right now; set with installKtorInspector's `allowResend`. */
  public fun canResend(): Boolean = resender != null && runCatching { resendAllowed() }.getOrDefault(false)

  /** Why [entry] cannot be sent again, or null when [resend] can send it. */
  public fun resendBlocker(entry: HttpLogEntry): String? {
    if (!canResend()) return "Sending a call again is turned off in this app."
    return requestResendProblem(entry.url, entry.requestBody)
  }

  /**
   * Sends [entry]'s request once more through the app's client, which adds its own credentials, and returns the masked
   * result. The new call is also recorded. Check [resendBlocker] first; a blocked call comes back as an error.
   */
  public suspend fun resend(entry: HttpLogEntry): HttpLogEntry {
    val send = resender
    val blocker = resendBlocker(entry)
    if (send == null || blocker != null) return entry.copy(responseKept = false, error = blocker)
    val capture = send(entry)
    return withContext(dispatcher) { redactor.redact(capture, entry.id) }
  }

  /** The configured clock, for adapters timing a call. */
  public fun now(): Long = config.clock()

  // Before the clock is set (e.g. waiting on server time) it reads early, so this only keeps more, never less.
  private fun retentionStart(): Long = now() - config.retentionMillis

  private suspend fun store(batch: List<HttpCapture>) {
    val keepAll = isDiagnosticOn()
    val rows = mutableListOf<HttpLogSummary>()
    val keep = mutableListOf<RecentCall>()
    val requestOnly = mutableListOf<RecentCall>()
    for (capture in batch) {
      val row = runCatching { redactor.summarize(capture, nextId) }.onFailure(config.onError).getOrNull() ?: continue
      val call = capped(nextId++, capture)
      rows += row
      when {
        row.isFailure -> keep += recent.takeLast(CONTEXT_CALLS).filterNot { it in keep } + call
        keepAll -> keep += call
        else -> {
          requestOnly += call
          remember(call)
        }
      }
    }
    storage.append(rows, config.capacity, retentionStart())
    val whole = keep.mapTo(HashSet()) { it.id }
    val requests =
      requestOnly.filterNot { it.id in whole }.mapNotNull {
        runCatching { redactor.redact(it.capture, it.id, keepResponse = false) }.onFailure(config.onError).getOrNull()
      }
    if (requests.isNotEmpty()) storage.saveDetails(requests, config.maxStorageChars)
    persist(keep)
  }

  private suspend fun persist(calls: List<RecentCall>) {
    if (calls.isEmpty()) return
    val entries = calls.mapNotNull { runCatching { redactor.redact(it.capture, it.id) }.onFailure(config.onError).getOrNull() }
    storage.saveDetails(entries, config.maxStorageChars)
    recent.removeAll(calls.toSet())
    recentIds.value = recent.mapTo(HashSet()) { it.id }
  }

  private fun remember(call: RecentCall) {
    recent.addLast(call)
    var chars = recent.sumOf { it.chars }
    while (recent.size > RECENT_CALLS || (recent.size > 1 && chars > RECENT_BODY_CHARS)) chars -= recent.removeFirst().chars
    recentIds.value = recent.mapTo(HashSet()) { it.id }
  }

  /** A body one char past [KtorInspectorConfig.maxCaptureChars] still reads as cut, and memory holds no more than that. */
  private fun capped(
    id: Long,
    capture: HttpCapture,
  ): RecentCall {
    val limit = config.maxCaptureChars + 1
    fun CapturedBody?.cap(): CapturedBody? =
      if (this is CapturedBody.Text && value.length > limit) CapturedBody.Text(value.take(limit)) else this
    val trimmed = capture.copy(requestBody = capture.requestBody.cap(), responseBody = capture.responseBody.cap())
    val chars = listOf(trimmed.requestBody, trimmed.responseBody).sumOf { (it as? CapturedBody.Text)?.value?.length ?: 0 }.toLong()
    return RecentCall(id, trimmed, chars)
  }

  public companion object {
    public const val DEFAULT_DIAGNOSTIC_MILLIS: Long = 30 * 60 * 1_000L

    /** Size cap of [supportReport], so it still goes through chat apps and email. */
    public const val REPORT_MAX_CHARS: Long = 5_000_000

    /** Default size of one [supportParts] data object: under a 32,000-character log endpoint limit. */
    public const val SUPPORT_PART_MAX_CHARS: Int = 30_000

    /** Default number of calls in one upload to support. */
    public const val SUPPORT_MAX_CALLS: Int = 100

    /** A short id shared by the parts of one upload, for support to search by. */
    public fun newReportId(): String = UUID.randomUUID().toString().take(REPORT_ID_CHARS).uppercase()

    public fun create(
      context: Context,
      config: KtorInspectorConfig,
    ): KtorInspector = KtorInspector(FileHttpLogStorage(File(context.noBackupFilesDir, config.directoryName)), config, Dispatchers.IO)

    /**
     * Nothing written to disk: for tests and previews. [Dispatchers.Unconfined] makes [record] visible at once; the
     * default config stamps every call at 0.
     */
    public fun inMemory(
      config: KtorInspectorConfig = KtorInspectorConfig(clock = { 0L }),
      dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): KtorInspector = KtorInspector(InMemoryHttpLogStorage(), config, dispatcher)
  }
}
