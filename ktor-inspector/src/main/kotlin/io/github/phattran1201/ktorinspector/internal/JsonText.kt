package io.github.phattran1201.ktorinspector.internal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val prettyJson = Json { prettyPrint = true }
private val CUT_NOTE = Regex("""\n… \[((?:truncated|shortened)[^\]\n]*)]$""")
private const val MAX_REPAIR_ATTEMPTS = 64
private val REPAIR_CUT_CHARS = charArrayOf(',', '{', '[')

/** Ends a body that was cut as text: only its first [maxChars] are kept. */
internal fun truncationNote(maxChars: Int): String = "\n… [truncated, first $maxChars chars shown]"

/** Ends a JSON body that still parses but had its long lists and texts cut to fit [maxChars]. */
internal fun shortenedNote(maxChars: Int): String = "\n… [shortened: long lists and texts cut to fit $maxChars chars]"

/** [body] without the note a cut body ends with, and that note's text (null when the body is whole). */
internal fun splitTruncation(body: String): Pair<String, String?> {
  val note = CUT_NOTE.find(body) ?: return body to null
  return body.substring(0, note.range.first) to note.groupValues[1]
}

/** One-line JSON for a cURL `--data-raw`; text that is not JSON is returned as is. */
internal fun compactJson(text: String): String = runCatching { Json.parseToJsonElement(text).toString() }.getOrDefault(text)

/** Indented JSON for copy/share; null when [text] is not complete JSON. */
internal fun prettyJsonOrNull(text: String): String? =
  runCatching { prettyJson.encodeToString(JsonElement.serializer(), prettyJson.parseToJsonElement(text)) }.getOrNull()

/** A body as people read it: JSON indented (a cut-off body keeps its note), anything else unchanged. */
internal fun readableBody(body: String): String {
  val (content, _) = splitTruncation(body)
  val pretty = prettyJsonOrNull(content) ?: return body
  return pretty + body.substring(content.length)
}

/** An object or array only: the parser reads a bare word such as `<html>` as a literal, which is no tree. */
internal fun parseJsonOrNull(text: String?): JsonElement? =
  text
    ?.takeIf { it.isNotBlank() }
    ?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
    ?.takeIf { it is JsonObject || it is JsonArray }

/** Closes [prefix] as is, then backs off to the previous `,` / `{` / `[` until it parses. */
internal fun repairJson(prefix: String): JsonElement? {
  var end = prefix.length
  var searchFrom = prefix.lastIndex
  repeat(MAX_REPAIR_ATTEMPTS) {
    parseJsonOrNull(prefix.substring(0, end) + closersFor(prefix, end))?.takeIf(::hasOnlyJsonLiterals)?.let { return it }
    val cut = prefix.lastIndexOfAny(REPAIR_CUT_CHARS, searchFrom)
    if (cut < 0) return null
    end = if (prefix[cut] == ',') cut else cut + 1
    searchFrom = cut - 1
  }
  return null
}

/** The parser reads a bare word as a literal, so a cut `true` would come back as `tr`. */
private fun hasOnlyJsonLiterals(element: JsonElement): Boolean =
  when (element) {
    is JsonObject -> element.values.all(::hasOnlyJsonLiterals)
    is JsonArray -> element.all(::hasOnlyJsonLiterals)
    is JsonNull -> true
    is JsonPrimitive -> element.isString || element.booleanOrNull != null || element.content.toDoubleOrNull() != null
  }

/** The quote and brackets that close every string and container still open in `text[0, end)`. */
private fun closersFor(
  text: String,
  end: Int,
): String {
  val open = ArrayDeque<Char>()
  var inString = false
  var escaped = false
  for (index in 0 until end) {
    val char = text[index]
    when {
      escaped -> escaped = false
      inString && char == '\\' -> escaped = true
      char == '"' -> inString = !inString
      inString -> Unit
      char == '{' -> open.addLast('}')
      char == '[' -> open.addLast(']')
      char == '}' || char == ']' -> open.removeLastOrNull()
    }
  }
  return (if (inString) "\"" else "") + open.reversed().joinToString("")
}

