package io.github.phattran1201.ktorinspector.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Space every cut part keeps, so a shortened value still shows how it starts. */
private const val MIN_PART_CHARS = 64

/** A long list keeps at least this many items, each shortened if needed, rather than one huge first item. */
private const val MIN_LIST_ITEMS = 10

/** `"key":` plus the comma before the next field. */
private const val KEY_OVERHEAD = 4

/**
 * [element] as compact JSON of about [budget] chars, cutting only what is too big: small fields stay whole and the
 * big ones share what is left. A list keeps its first items and ends with a `"… N more items"` entry.
 */
internal fun shrinkJson(
  element: JsonElement,
  budget: Int,
): JsonElement {
  if (jsonSize(element) <= budget) return element
  return when (element) {
    is JsonObject -> shrinkObject(element, budget)
    is JsonArray -> shrinkArray(element, budget)
    is JsonPrimitive -> if (element.isString) shrinkString(element.content, budget) else element
  }
}

private fun shrinkString(
  text: String,
  budget: Int,
): JsonPrimitive {
  if (text.length <= MIN_PART_CHARS) return JsonPrimitive(text)
  var keep = (budget - MIN_PART_CHARS / 2).coerceIn(MIN_PART_CHARS, text.length)
  if (text[keep - 1].isHighSurrogate()) keep--
  return JsonPrimitive("${text.take(keep)}… [+${text.length - keep} chars]")
}

/** Water-filling: each field, smallest first, may use an equal share of what the smaller ones left over. */
private fun shrinkObject(
  element: JsonObject,
  budget: Int,
): JsonObject {
  val entries = element.entries.toList()
  val keysSize = entries.sumOf { it.key.length + KEY_OVERHEAD } + 1
  if (budget - keysSize < entries.size * MIN_PART_CHARS) return shrinkObjectByPrefix(entries, budget)
  val sizes = entries.map { jsonSize(it.value) }
  val result = arrayOfNulls<JsonElement>(entries.size)
  var remaining = budget - keysSize
  entries.indices.sortedBy { sizes[it] }.forEachIndexed { done, index ->
    val share = remaining / (entries.size - done)
    val value = if (sizes[index] <= share) entries[index].value else shrinkJson(entries[index].value, share)
    remaining -= jsonSize(value)
    result[index] = value
  }
  return JsonObject(entries.indices.associate { entries[it].key to requireNotNull(result[it]) })
}

/** Too many keys to give each a fair share: keep the first ones and count the rest. */
private fun shrinkObjectByPrefix(
  entries: List<Map.Entry<String, JsonElement>>,
  budget: Int,
): JsonObject {
  val kept = LinkedHashMap<String, JsonElement>()
  var used = MIN_PART_CHARS
  for ((key, value) in entries) {
    val size = key.length + KEY_OVERHEAD + jsonSize(value)
    if (used + size > budget) break
    kept[key] = value
    used += size
  }
  kept["…"] = JsonPrimitive("${entries.size - kept.size} more keys")
  return JsonObject(kept)
}

private fun shrinkArray(
  element: JsonArray,
  budget: Int,
): JsonArray {
  val perItem = maxOf(budget / MIN_LIST_ITEMS, MIN_PART_CHARS)
  val kept = mutableListOf<JsonElement>()
  var used = MIN_PART_CHARS
  for (item in element) {
    val room = budget - used
    if (room < MIN_PART_CHARS) break
    val fitted = shrinkJson(item, minOf(perItem, room))
    used += jsonSize(fitted) + 1
    kept += fitted
  }
  if (kept.size < element.size) kept += JsonPrimitive("… ${element.size - kept.size} more items")
  return JsonArray(kept)
}

/** Length of [element] as compact JSON, without building the string. */
internal fun jsonSize(element: JsonElement): Int =
  when (element) {
    is JsonObject -> {
      2 + element.entries.sumOf { (key, value) -> key.length + KEY_OVERHEAD - 1 + jsonSize(value) } + maxOf(element.size - 1, 0)
    }

    is JsonArray -> 2 + element.sumOf(::jsonSize) + maxOf(element.size - 1, 0)
    is JsonPrimitive -> element.toString().length
  }
