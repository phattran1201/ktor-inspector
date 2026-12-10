package io.github.phattran1201.ktorinspector

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

private const val SHRINK_NUMERATOR = 2
private const val SHRINK_DENOMINATOR = 3
private const val MIN_BODY_CHARS = 64

// Room for reportId/part/parts, added once the number of parts is known.
private const val NUMBERING_CHARS = 120

/** How serious a support part is; the names match the usual log levels. */
public enum class KtorInspectorSupportLevel { INFO, WARN, ERROR }

/**
 * One log line of an upload to support: [dataJson] is a JSON object of at most the `maxChars` given to
 * [KtorInspector.supportParts]. Every part of one upload carries the same [reportId], so support finds them together.
 */
public class KtorInspectorSupportPart(
  public val reportId: String,
  public val index: Int,
  public val count: Int,
  public val level: KtorInspectorSupportLevel,
  public val message: String,
  public val dataJson: String,
)

/** Delivers one part to the app's log endpoint; false (or a throw) when it was not accepted. */
public fun interface KtorInspectorSupportSender {
  public suspend fun send(part: KtorInspectorSupportPart): Boolean
}

/** What an upload did: [sent] of [total] parts arrived, all of them when [complete]. */
public data class KtorInspectorSendResult(
  val reportId: String,
  val sent: Int,
  val total: Int,
) {
  public val complete: Boolean get() = sent == total
}

/** The timeline lines of [rows], split into parts of at most [maxChars]; lines past [maxParts] parts are counted only. */
internal fun timelineParts(
  rows: List<HttpLogSummary>,
  header: String?,
  maxChars: Int,
  maxParts: Int,
  attachedCalls: Int,
  moreCalls: Boolean,
): List<JsonObject> {
  val failed = rows.count { it.isFailure }
  val parts = mutableListOf<JsonObject>()
  var index = 0
  while (parts.size < maxParts && (index < rows.size || parts.isEmpty())) {
    val first = parts.isEmpty()
    val lines = mutableListOf<String>()

    fun build(leftOut: Int): JsonObject =
      buildJsonObject {
        if (first) {
          header?.let { put("device", it) }
          put("calls", rows.size)
          put("failedCalls", failed)
          put("attachedCalls", attachedCalls)
          // More calls had detail than one upload carries; they stay in the app.
          if (moreCalls) put("moreCallsInApp", true)
        }
        put("timeline", buildJsonArray { lines.forEach { add(JsonPrimitive(it)) } })
        if (leftOut > 0) put("timelineLinesLeftOut", leftOut)
      }
    while (index < rows.size) {
      lines += rows[index].toTimelineLine()
      if (lines.size > 1 && build(rows.size).toString().length > maxChars - NUMBERING_CHARS) {
        lines.removeAt(lines.lastIndex)
        break
      }
      index++
    }
    val last = parts.size == maxParts - 1 || index >= rows.size
    parts += build(if (last) rows.size - index else 0)
  }
  return parts
}

/**
 * [entry] as a JSON object of at most [maxChars]: bodies that are JSON stay JSON; bodies too long are cut (both to the
 * same length, shrinking until it fits) and become text ending in a note; as a last resort the headers go too.
 */
internal fun callData(
  entry: HttpLogEntry,
  maxChars: Int,
): JsonObject {
  val budget = maxChars - NUMBERING_CHARS
  var limit = minOf(budget, maxOf(entry.requestBody?.length ?: 0, entry.responseBody?.length ?: 0))
  while (true) {
    val data = entry.toJson(limit, withHeaders = true)
    if (data.toString().length <= budget) return data
    if (limit <= MIN_BODY_CHARS) return entry.toJson(0, withHeaders = false)
    limit = limit * SHRINK_NUMERATOR / SHRINK_DENOMINATOR
  }
}

private fun HttpLogEntry.toJson(
  bodyLimit: Int,
  withHeaders: Boolean,
): JsonObject =
  buildJsonObject {
    put("method", method)
    put("url", url)
    put("status", status)
    if (statusText.isNotBlank()) put("statusText", statusText)
    error?.let { put("error", it) }
    put("durationMs", durationMillis)
    put("startedAt", Instant.fromEpochMilliseconds(startedAtMillis).toString())
    if (!responseKept) put("responseKept", false)
    if (withHeaders) {
      put("requestHeaders", requestHeaders.toJson())
      put("responseHeaders", responseHeaders.toJson())
    } else {
      put("headersLeftOut", true)
    }
    requestBody?.let { put("requestBody", it.bodyJson(bodyLimit)) }
    responseBody?.let { put("responseBody", it.bodyJson(bodyLimit)) }
  }

private fun List<Pair<String, String>>.toJson(): JsonObject = buildJsonObject { forEach { (name, value) -> put(name, value) } }

/** A JSON object or array body stays JSON, so the log viewer can query into it; anything else is text. */
private fun String.bodyJson(limit: Int): JsonElement =
  if (length > limit) {
    JsonPrimitive("${take(limit)}… [${length - limit} more characters cut]")
  } else {
    runCatching { Json.parseToJsonElement(this) }.getOrNull()?.takeIf { it !is JsonPrimitive } ?: JsonPrimitive(this)
  }

/** The timeline and every call in one object, when the timeline is one part and all of it fits in [maxChars]. */
internal fun mergedOrNull(
  timeline: List<JsonObject>,
  calls: List<JsonObject>,
  maxChars: Int,
): JsonObject? {
  val only = timeline.singleOrNull() ?: return null
  val merged = JsonObject(only + ("callDetails" to JsonArray(calls)))
  return merged.takeIf { it.toString().length <= maxChars - NUMBERING_CHARS }
}

/** Adds the numbering every part carries, so the parts of one upload sort and group in the log viewer. */
internal fun numbered(
  reportId: String,
  index: Int,
  count: Int,
  data: JsonObject,
): String =
  JsonObject(
    linkedMapOf<String, JsonElement>(
      "reportId" to JsonPrimitive(reportId),
      "part" to JsonPrimitive(index),
      "parts" to JsonPrimitive(count),
    ) + data,
  ).toString()
