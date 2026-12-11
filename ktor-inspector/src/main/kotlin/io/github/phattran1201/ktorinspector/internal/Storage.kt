package io.github.phattran1201.ktorinspector.internal

import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspectorFloating
import io.github.phattran1201.ktorinspector.KtorInspectorFloatingStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File

private const val TIMELINE_FILE = "timeline.log"
private const val DIAGNOSTIC_FILE = "diagnostic"
private const val FLOATING_FILE = "floating"
private const val DETAILS_DIR = "details"
private const val DETAIL_SUFFIX = ".log"
private const val TEMP_SUFFIX = ".tmp"

/**
 * The timeline (one row per call, every call) plus the full calls that were kept. The caller serialises access;
 * implementations are not thread-safe.
 */
internal interface HttpLogStorage {
  /** Newest first; [HttpLogSummary.hasDetail] says whether the full call is stored. */
  fun observeSummaries(): Flow<List<HttpLogSummary>>

  suspend fun lastId(): Long

  /** Adds [rows] (oldest first) and forgets calls started before [notBefore] or past the newest [keep], full calls too. */
  suspend fun append(
    rows: List<HttpLogSummary>,
    keep: Int,
    notBefore: Long = Long.MIN_VALUE,
  )

  /** Stores full calls whose row is in the timeline; the oldest full calls go once they pass [maxChars]. */
  suspend fun saveDetails(
    entries: List<HttpLogEntry>,
    maxChars: Long,
  )

  suspend fun byIds(ids: List<Long>): List<HttpLogEntry>

  suspend fun loadDiagnosticUntil(): Long?

  suspend fun saveDiagnosticUntil(until: Long?)

  suspend fun loadFloating(): KtorInspectorFloating?

  suspend fun saveFloating(floating: KtorInspectorFloating)

  suspend fun clear()
}

/**
 * Files in [dir], so the log is still there after a crash: `timeline.log` gets one appended line per call, and each
 * kept call is one file in `details/`. Every file but the timeline is written whole and then renamed.
 */
internal class FileHttpLogStorage(
  private val dir: File,
) : HttpLogStorage {
  private val timeline = File(dir, TIMELINE_FILE)
  private val details = File(dir, DETAILS_DIR)
  private val rows = MutableStateFlow<List<HttpLogSummary>?>(null)
  private val detailSizes = mutableMapOf<Long, Long>()
  private var linesInFile = 0

  private fun loaded(): List<HttpLogSummary> = rows.value ?: load().also { rows.value = it }

  private fun load(): List<HttpLogSummary> {
    details.mkdirs()
    details.listFiles { file -> file.name.endsWith(TEMP_SUFFIX) }?.forEach { it.delete() }
    val lines = if (timeline.exists()) timeline.readLines() else emptyList()
    val byId = lines.mapNotNull { runCatching { decodeRow(it) }.getOrNull() }.associateBy { it.id }
    val read = byId.values.sortedByDescending { it.id }
    details.listFiles { file -> file.name.endsWith(DETAIL_SUFFIX) }?.forEach { file ->
      val id = file.name.removeSuffix(DETAIL_SUFFIX).toLongOrNull()
      if (id != null && id in byId) detailSizes[id] = file.length() else file.delete()
    }
    linesInFile = lines.size
    // A crash mid-append leaves a broken last line; rewriting now keeps the next append on a line of its own.
    if (timeline.exists() && (read.size != lines.size || !timeline.readText().endsWith("\n"))) rewriteTimeline(read)
    return read.withDetailFlags()
  }

  override fun observeSummaries(): Flow<List<HttpLogSummary>> = rows.onStart { loaded() }.filterNotNull()

  override suspend fun lastId(): Long = loaded().firstOrNull()?.id ?: 0

  override suspend fun append(
    rows: List<HttpLogSummary>,
    keep: Int,
    notBefore: Long,
  ) {
    val existing = loaded()
    timeline.appendText(rows.joinToString("") { encodeRow(it) + "\n" })
    linesInFile += rows.size
    val all = rows.reversed().withDetailFlags() + existing
    val kept = all.keepNewest(keep, notBefore) { dropDetail(it.id) }
    if (linesInFile > kept.size * 2) rewriteTimeline(kept)
    this.rows.value = kept
  }

  override suspend fun saveDetails(
    entries: List<HttpLogEntry>,
    maxChars: Long,
  ) {
    val current = loaded()
    val inTimeline = current.mapTo(HashSet()) { it.id }
    entries.filter { it.id in inTimeline }.forEach { entry ->
      val temp = File(details, "${entry.id}$TEMP_SUFFIX")
      temp.writeText(encodeEntry(entry))
      temp.renameTo(detailFile(entry.id))
      detailSizes[entry.id] = detailFile(entry.id).length()
    }
    var total = 0L
    current.filter { it.id in detailSizes }.forEachIndexed { index, row ->
      total += detailSizes.getValue(row.id)
      if (index > 0 && total > maxChars) dropDetail(row.id)
    }
    rows.value = current.withDetailFlags()
  }

  override suspend fun byIds(ids: List<Long>): List<HttpLogEntry> =
    ids.filter { it in detailSizes }.mapNotNull { id -> runCatching { decodeEntry(detailFile(id).readText()) }.getOrNull() }

  override suspend fun loadDiagnosticUntil(): Long? = runCatching { File(dir, DIAGNOSTIC_FILE).readText().trim().toLong() }.getOrNull()

  override suspend fun saveDiagnosticUntil(until: Long?) {
    val file = File(dir, DIAGNOSTIC_FILE)
    if (until == null) {
      file.delete()
    } else {
      dir.mkdirs()
      file.writeText(until.toString())
    }
  }

  override suspend fun loadFloating(): KtorInspectorFloating? =
    runCatching { decodeFloating(File(dir, FLOATING_FILE).readText()) }.getOrNull()

  override suspend fun saveFloating(floating: KtorInspectorFloating) {
    dir.mkdirs()
    File(dir, FLOATING_FILE).writeText(encodeFloating(floating))
  }

  override suspend fun clear() {
    loaded()
    timeline.delete()
    details.listFiles()?.forEach { it.delete() }
    detailSizes.clear()
    linesInFile = 0
    rows.value = emptyList()
  }

  private fun rewriteTimeline(newestFirst: List<HttpLogSummary>) {
    val temp = File(dir, "$TIMELINE_FILE$TEMP_SUFFIX")
    temp.writeText(newestFirst.asReversed().joinToString("") { encodeRow(it) + "\n" })
    temp.renameTo(timeline)
    linesInFile = newestFirst.size
  }

  private fun dropDetail(id: Long) {
    if (detailSizes.remove(id) != null) detailFile(id).delete()
  }

  private fun detailFile(id: Long) = File(details, "$id$DETAIL_SUFFIX")

  // Copies only the rows whose flag changed: this runs for every batch over the whole timeline.
  private fun List<HttpLogSummary>.withDetailFlags() =
    map { row -> (row.id in detailSizes).let { if (it == row.hasDetail) row else row.copy(hasDetail = it) } }
}

/** The calls (newest first) that stay: started at or after [notBefore], at most [keep]; [onDrop] gets the rest. */
private inline fun List<HttpLogSummary>.keepNewest(
  keep: Int,
  notBefore: Long,
  onDrop: (HttpLogSummary) -> Unit,
): List<HttpLogSummary> {
  val kept = ArrayList<HttpLogSummary>(minOf(size, keep))
  for (row in this) if (kept.size < keep && row.startedAtMillis >= notBefore) kept += row else onDrop(row)
  return kept
}

/** For tests and previews: same behaviour, nothing written to disk. */
internal class InMemoryHttpLogStorage : HttpLogStorage {
  private val rows = MutableStateFlow(emptyList<HttpLogSummary>())
  private val details = linkedMapOf<Long, HttpLogEntry>()
  private var diagnosticUntil: Long? = null

  override fun observeSummaries(): Flow<List<HttpLogSummary>> = rows

  override suspend fun lastId(): Long = rows.value.firstOrNull()?.id ?: 0

  override suspend fun append(
    rows: List<HttpLogSummary>,
    keep: Int,
    notBefore: Long,
  ) {
    publish((rows.reversed() + this.rows.value).keepNewest(keep, notBefore) { details.remove(it.id) })
  }

  override suspend fun saveDetails(
    entries: List<HttpLogEntry>,
    maxChars: Long,
  ) {
    val current = rows.value
    val inTimeline = current.mapTo(HashSet()) { it.id }
    entries.filter { it.id in inTimeline }.forEach { details[it.id] = it }
    var total = 0L
    current.filter { it.id in details }.forEachIndexed { index, row ->
      total += details.getValue(row.id).bodyChars()
      if (index > 0 && total > maxChars) details.remove(row.id)
    }
    publish(current)
  }

  override suspend fun byIds(ids: List<Long>): List<HttpLogEntry> = ids.mapNotNull { details[it] }

  private var floating: KtorInspectorFloating? = null

  override suspend fun loadFloating(): KtorInspectorFloating? = floating

  override suspend fun saveFloating(floating: KtorInspectorFloating) {
    this.floating = floating
  }

  override suspend fun loadDiagnosticUntil(): Long? = diagnosticUntil

  override suspend fun saveDiagnosticUntil(until: Long?) {
    diagnosticUntil = until
  }

  override suspend fun clear() {
    details.clear()
    rows.value = emptyList()
  }

  private fun publish(newestFirst: List<HttpLogSummary>) {
    rows.value = newestFirst.map { it.copy(hasDetail = it.id in details) }
  }
}

internal fun HttpLogEntry.bodyChars(): Long = (requestBody?.length ?: 0).toLong() + (responseBody?.length ?: 0)

private fun encodeRow(row: HttpLogSummary): String =
  buildJsonObject {
    put("id", row.id)
    put("startedAtMillis", row.startedAtMillis)
    put("durationMillis", row.durationMillis)
    put("method", row.method)
    put("url", row.url)
    put("status", row.status)
    put("error", row.error)
    put("problem", row.problem)
    row.resendProblem?.let { put("resendProblem", it) }
  }.toString()

private fun decodeRow(line: String): HttpLogSummary {
  val json = Json.parseToJsonElement(line).jsonObject
  return HttpLogSummary(
    id = json.getValue("id").jsonPrimitive.long,
    startedAtMillis = json.getValue("startedAtMillis").jsonPrimitive.long,
    durationMillis = json.getValue("durationMillis").jsonPrimitive.long,
    method = json.string("method").orEmpty(),
    url = json.string("url").orEmpty(),
    status = json["status"]?.jsonPrimitive?.intOrNull,
    error = json.string("error"),
    problem = json.string("problem"),
    hasDetail = false,
    resendProblem = json.string("resendProblem"),
  )
}

private fun encodeEntry(entry: HttpLogEntry): String =
  buildJsonObject {
    put("id", entry.id)
    put("startedAtMillis", entry.startedAtMillis)
    put("durationMillis", entry.durationMillis)
    put("method", entry.method)
    put("url", entry.url)
    put("requestHeaders", headersJson(entry.requestHeaders))
    put("requestBody", entry.requestBody)
    put("status", entry.status)
    put("statusText", entry.statusText)
    put("responseHeaders", headersJson(entry.responseHeaders))
    put("responseBody", entry.responseBody)
    put("error", entry.error)
    put("responseKept", entry.responseKept)
  }.toString()

private fun decodeEntry(text: String): HttpLogEntry {
  val json = Json.parseToJsonElement(text).jsonObject
  return HttpLogEntry(
    id = json.getValue("id").jsonPrimitive.long,
    startedAtMillis = json.getValue("startedAtMillis").jsonPrimitive.long,
    durationMillis = json.getValue("durationMillis").jsonPrimitive.long,
    method = json.string("method").orEmpty(),
    url = json.string("url").orEmpty(),
    requestHeaders = json["requestHeaders"].toHeaders(),
    requestBody = json.string("requestBody"),
    status = json["status"]?.jsonPrimitive?.intOrNull,
    statusText = json.string("statusText").orEmpty(),
    responseHeaders = json["responseHeaders"].toHeaders(),
    responseBody = json.string("responseBody"),
    error = json.string("error"),
    responseKept = json.string("responseKept") != "false",
  )
}

private fun encodeFloating(floating: KtorInspectorFloating): String =
  buildJsonObject {
    put("visible", floating.visible)
    put("style", floating.style.name)
    put("rows", floating.rows)
    put("expanded", floating.expanded)
    put("onlyFailures", floating.onlyFailures)
    put("method", floating.method)
    put("width", floating.width)
    put("sendAgain", floating.sendAgain)
    put("x", floating.x)
    put("y", floating.y)
    put("docked", floating.docked)
  }.toString()

private fun decodeFloating(text: String): KtorInspectorFloating {
  val json = Json.parseToJsonElement(text).jsonObject
  val default = KtorInspectorFloating()
  val style = json.string("style")
  // Removed styles: List was the open line, Ticker (one line) the closed one.
  val wasList = style == "List"
  val wasTicker = style == "Ticker"
  return KtorInspectorFloating(
    visible = json.string("visible") == "true",
    style = KtorInspectorFloatingStyle.entries.firstOrNull { it.name == style } ?: if (wasList || wasTicker) KtorInspectorFloatingStyle.Expandable else default.style,
    rows = json.string("rows")?.toIntOrNull()?.coerceIn(KtorInspectorFloating.MIN_ROWS, KtorInspectorFloating.MAX_ROWS) ?: default.rows,
    expanded = !wasTicker && (wasList || (json.string("expanded")?.let { it == "true" } ?: default.expanded)),
    onlyFailures = json.string("onlyFailures") == "true",
    method = json.string("method")?.uppercase()?.takeIf { it.isNotBlank() },
    sendAgain = json.string("sendAgain") == "true",
    width = json.string("width")?.toIntOrNull()?.coerceIn(KtorInspectorFloating.MIN_WIDTH, KtorInspectorFloating.MAX_WIDTH) ?: default.width,
    x = json.string("x")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: default.x,
    y = json.string("y")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: default.y,
    docked = json.string("docked") == "true",
  )
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

private fun headersJson(headers: List<Pair<String, String>>): JsonElement =
  JsonArray(headers.map { (name, value) -> JsonArray(listOf(JsonPrimitive(name), JsonPrimitive(value))) })

private fun JsonElement?.toHeaders(): List<Pair<String, String>> =
  this?.jsonArray?.map { pair -> pair.jsonArray[0].jsonPrimitive.content to pair.jsonArray[1].jsonPrimitive.content }.orEmpty()
