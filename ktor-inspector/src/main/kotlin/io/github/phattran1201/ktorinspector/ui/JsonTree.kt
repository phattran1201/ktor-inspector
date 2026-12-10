package io.github.phattran1201.ktorinspector.ui

import io.github.phattran1201.ktorinspector.internal.jsonSize
import io.github.phattran1201.ktorinspector.internal.parseJsonOrNull
import io.github.phattran1201.ktorinspector.internal.repairJson
import io.github.phattran1201.ktorinspector.internal.splitTruncation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Containers this deep start folded: the envelope is open, big payloads are one line. */
internal const val JSON_DEFAULT_OPEN_DEPTH = 2

internal enum class JsonLineKind { Value, Open, Close, Folded }

internal enum class JsonValueKind { Text, Number, Bool, Null, Punctuation }

/** One rendered row of a JSON tree; [path] identifies a container for folding. */
internal data class JsonLine(
  val path: String,
  val depth: Int,
  val key: String?,
  val kind: JsonLineKind,
  val value: String,
  val valueKind: JsonValueKind,
  val childCount: Int = 0,
  val isArray: Boolean = false,
  val trailingComma: Boolean = false,
)

/** A stored body read for display; [note] says how it was cut, null when it is whole. */
internal data class ParsedBody(
  val root: JsonElement?,
  val note: String?,
)

/** Parses a stored body; a cut-off JSON body is closed at its last complete value so the tree still shows. */
internal fun parseBody(body: String): ParsedBody {
  val (content, note) = splitTruncation(body)
  val root = parseJsonOrNull(content) ?: if (note != null) repairJson(content) else null
  return ParsedBody(root, note)
}

/** A field this short reads as one line of the envelope; anything longer goes below it. */
private const val SHORT_FIELD_CHARS = 120

/**
 * The same tree with each object's short fields first, in their order, then the long ones from smallest to biggest,
 * so ids and totals are not buried under a big list. Array order is meaningful and kept.
 */
internal fun shortFieldsFirst(element: JsonElement): JsonElement =
  when (element) {
    is JsonObject -> {
      val sized = element.entries.map { (key, value) -> Triple(key, shortFieldsFirst(value), jsonSize(value)) }
      val (short, long) = sized.partition { (_, value, size) -> value is JsonPrimitive && size <= SHORT_FIELD_CHARS }
      JsonObject((short + long.sortedBy { it.third }).associate { (key, value) -> key to value })
    }

    is JsonArray -> {
      JsonArray(element.map(::shortFieldsFirst))
    }

    is JsonPrimitive -> {
      element
    }
  }

/** Enough to page through; more matches only slow the tree down. */
internal const val MAX_SEARCH_MATCHES = 2_000

/** Rows that match a search ([matches], in document order, as [JsonLine.path]s) and the containers to open for them. */
internal data class JsonSearch(
  val matches: List<String>,
  val openPaths: Set<String>,
)

/** Keys and values containing [query], any case; paths match [flattenJson]'s. */
internal fun searchJson(
  root: JsonElement,
  query: String,
): JsonSearch {
  val needle = query.trim()
  val matches = mutableListOf<String>()
  val open = HashSet<String>()
  if (needle.isEmpty()) return JsonSearch(matches, open)

  fun visit(
    element: JsonElement,
    key: String?,
    path: String,
    ancestors: List<String>,
  ) {
    if (matches.size >= MAX_SEARCH_MATCHES) return
    val keyHit = key?.contains(needle, ignoreCase = true) == true
    if (element is JsonPrimitive) {
      if (keyHit || element.content.contains(needle, ignoreCase = true)) {
        matches += path
        open += ancestors
      }
      return
    }
    if (keyHit) {
      matches += path
      open += ancestors
    }
    val inside = ancestors + path
    when (element) {
      is JsonObject -> element.entries.forEach { (childKey, child) -> visit(child, childKey, "$path/$childKey", inside) }
      is JsonArray -> element.forEachIndexed { index, child -> visit(child, null, "$path/$index", inside) }
      is JsonPrimitive -> Unit
    }
  }

  visit(root, null, "$", emptyList())
  return JsonSearch(matches, open)
}

/** Flattens [root] into rows, skipping the children of every container [isOpen] reports folded. */
internal fun flattenJson(
  root: JsonElement,
  isOpen: (path: String, depth: Int) -> Boolean,
): List<JsonLine> {
  val lines = mutableListOf<JsonLine>()

  fun visit(
    element: JsonElement,
    key: String?,
    path: String,
    depth: Int,
    comma: Boolean,
  ) {
    val children: List<Pair<String?, JsonElement>> =
      when (element) {
        is JsonObject -> {
          element.entries.map { it.key to it.value }
        }

        is JsonArray -> {
          element.map { null to it }
        }

        is JsonPrimitive -> {
          lines += JsonLine(path, depth, key, JsonLineKind.Value, element.toString(), element.valueKind(), trailingComma = comma)
          return
        }
      }
    val isArray = element is JsonArray
    val (open, close) = if (isArray) "[" to "]" else "{" to "}"
    when {
      children.isEmpty() -> {
        lines +=
          JsonLine(path, depth, key, JsonLineKind.Value, open + close, JsonValueKind.Punctuation, isArray = isArray, trailingComma = comma)
      }

      !isOpen(path, depth) -> {
        lines += JsonLine(path, depth, key, JsonLineKind.Folded, "$open…$close", JsonValueKind.Punctuation, children.size, isArray, comma)
      }

      else -> {
        lines += JsonLine(path, depth, key, JsonLineKind.Open, open, JsonValueKind.Punctuation, children.size, isArray)
        children.forEachIndexed { index, (childKey, child) ->
          visit(child, childKey, "$path/${childKey ?: index}", depth + 1, index < children.lastIndex)
        }
        lines += JsonLine("$path/", depth, null, JsonLineKind.Close, close, JsonValueKind.Punctuation, trailingComma = comma)
      }
    }
  }

  visit(root, null, "$", 0, false)
  return lines
}

private fun JsonPrimitive.valueKind(): JsonValueKind =
  when {
    this is JsonNull -> JsonValueKind.Null
    isString -> JsonValueKind.Text
    booleanOrNull != null -> JsonValueKind.Bool
    else -> JsonValueKind.Number
  }
