package io.github.phattran1201.ktorinspector.ui

import io.github.phattran1201.ktorinspector.internal.parseJsonOrNull
import io.github.phattran1201.ktorinspector.internal.repairJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JsonTreeTest {
  private val root = requireNotNull(parseJsonOrNull("""{"data":{"items":[1,2],"name":"Ann"},"ok":true,"none":null}"""))

  private fun render(isOpen: (String, Int) -> Boolean) =
    flattenJson(root, isOpen).joinToString("\n") { line ->
      "  ".repeat(line.depth) + listOfNotNull(line.key?.let { "$it:" }, line.value).joinToString(" ") + if (line.trailingComma) "," else ""
    }

  @Test
  fun `default depth folds containers below the envelope`() {
    val text = render { _, depth -> depth < JSON_DEFAULT_OPEN_DEPTH }

    assertEquals(
      """
      {
        data: {
          items: […],
          name: "Ann"
        },
        ok: true,
        none: null
      }
      """.trimIndent(),
      text,
    )
  }

  @Test
  fun `folding a container hides its children and keeps the count`() {
    val lines = flattenJson(root) { path, _ -> path != "$/data" }
    val data = lines.single { it.key == "data" }

    assertEquals(JsonLineKind.Folded, data.kind)
    assertEquals(2, data.childCount)
    assertEquals(5, lines.size)
  }

  @Test
  fun `short fields come first, long ones after from smallest to biggest`() {
    val body = requireNotNull(parseJsonOrNull("""{"items":[1,2,3,4],"id":7,"tags":["a"],"note":"${"x".repeat(200)}","name":"Ann"}"""))

    val sorted = shortFieldsFirst(body) as kotlinx.serialization.json.JsonObject

    assertEquals(listOf("id", "name", "tags", "items", "note"), sorted.keys.toList())
    assertEquals(body, sorted)
  }

  @Test
  fun `non json text is not a tree`() {
    assertNull(parseJsonOrNull("<html>"))
    assertNull(parseJsonOrNull(""))
  }

  @Test
  fun `a cut-off body is closed at its last complete value`() {
    listOf(
      """{"items":[{"id":1},{"id":2,"name":"An""" to """{"items":[{"id":1},{"id":2,"name":"An"}]}""",
      """{"items":[{"id":1},{"id":2,"na""" to """{"items":[{"id":1},{"id":2}]}""",
      """{"a":1,"b":tr""" to """{"a":1}""",
      """[1,2,{"x":""" to """[1,2,{}]""",
      """{"s":"ends with \""" to """{}""",
    ).forEach { (prefix, expected) -> assertEquals(expected, repairJson(prefix).toString(), prefix) }
  }

  @Test
  fun `parseBody repairs only bodies that carry the truncation note`() {
    val cut = parseBody("{\"a\":[1,2\n… [truncated, first 9 chars shown]")
    assertEquals("truncated, first 9 chars shown", cut.note)
    assertEquals("""{"a":[1,2]}""", cut.root.toString())

    val broken = parseBody("""{"a":[1,2""")
    assertNull(broken.note)
    assertNull(broken.root)
  }

  @Test
  fun `search finds keys and values case-insensitively and opens their parents`() {
    val byValue = searchJson(root, "ann")
    assertEquals(listOf("$/data/name"), byValue.matches)
    assertEquals(setOf("$", "$/data"), byValue.openPaths)

    assertEquals(listOf("$/data/items", "$/data/items/1"), searchJson(root, "ITEMS").matches + searchJson(root, "2").matches)
    assertEquals(emptyList<String>(), searchJson(root, "  ").matches)
  }
}
