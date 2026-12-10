package io.github.phattran1201.ktorinspector.internal

import io.github.phattran1201.ktorinspector.KtorInspectorConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonShrinkTest {
  private val customers =
    (0 until 5_000).joinToString(",", prefix = """{"success":true,"data":{"total":5000,"items":[""", postfix = """],"page":1}}""") {
      """{"id":$it,"name":"Customer $it","phone":"555-01$it"}"""
    }

  @Test
  fun `a long list keeps every other field and only loses its tail`() {
    val shrunk = shrinkJson(Json.parseToJsonElement(customers), budget = 2_000).jsonObject
    val data = shrunk.getValue("data").jsonObject
    val items = data.getValue("items").jsonArray

    assertEquals("true", shrunk.getValue("success").toString())
    assertEquals("5000", data.getValue("total").toString())
    assertEquals("1", data.getValue("page").toString())
    assertEquals("""{"id":0,"name":"Customer 0","phone":"555-010"}""", items.first().toString())
    assertTrue(items.last().jsonPrimitive.content.matches(Regex("… \\d+ more items")), items.last().toString())
    assertTrue(shrunk.toString().length <= 2_000, "${shrunk.toString().length}")
  }

  @Test
  fun `only the field that is too big gets cut`() {
    val body = Json.parseToJsonElement("""{"note":"${"x".repeat(10_000)}","id":7,"tags":["a","b"],"name":"Ann"}""")

    val shrunk = shrinkJson(body, budget = 500).jsonObject

    assertEquals("""["a","b"]""", shrunk.getValue("tags").toString())
    assertEquals("\"Ann\"", shrunk.getValue("name").toString())
    assertEquals(listOf("note", "id", "tags", "name"), shrunk.keys.toList())
    assertTrue(shrunk.getValue("note").jsonPrimitive.content.contains("… [+"))
    assertTrue(jsonSize(shrunk) <= 500)
  }

  @Test
  fun `size matches the compact text`() {
    val body = Json.parseToJsonElement("""{"a":[1,"two",null,{"b":true}],"c":"q\"uote"}""")

    assertEquals(body.toString().length, jsonSize(body))
  }

  @Test
  fun `a big json body is stored shortened, still parses and says so`() {
    val config = KtorInspectorConfig(clock = { 0L }, maxBodyChars = 5_000)

    val (content, note) = splitTruncation(requireNotNull(Redactor(config).redactBody(customers, credentialCall = false)))

    assertEquals("shortened: long lists and texts cut to fit 5000 chars", note)
    assertTrue(content.length <= 5_000)
    assertEquals("5000", Json.parseToJsonElement(content).jsonObject.getValue("data").jsonObject.getValue("total").toString())
  }

  @Test
  fun `a body cut while reading is closed, then shortened`() {
    val config = KtorInspectorConfig(clock = { 0L }, maxBodyChars = 3_000, maxCaptureChars = 20_000)

    val (content, note) = splitTruncation(requireNotNull(Redactor(config).redactBody(customers, credentialCall = false)))

    assertTrue(note.orEmpty().startsWith("shortened"), note)
    val items = Json.parseToJsonElement(content).jsonObject.getValue("data").jsonObject.getValue("items").jsonArray
    assertTrue(items.size > 10)
  }
}
