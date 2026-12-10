package io.github.phattran1201.ktorinspector.ui

import io.github.phattran1201.ktorinspector.HttpLogSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KtorInspectorFilterTest {
  private fun row(
    id: Long,
    method: String,
    path: String,
    status: Int?,
    error: String? = null,
  ) = HttpLogSummary(id, 0, 10, method, "https://api.test$path", status, error)

  private val rows =
    listOf(
      row(1, "GET", "/ticket/list", 200),
      row(2, "POST", "/ticket", 500),
      row(3, "PUT", "/ticket/7", null, "IOException"),
      row(4, "GET", "/customer", 404),
    )

  private fun ids(filter: KtorInspectorFilter) = rows.filter(filter::matches).map { it.id }

  @Test
  fun `method, errors and search combine with AND`() {
    assertEquals(listOf(1L, 4L), ids(KtorInspectorFilter(method = "GET")))
    assertEquals(listOf(2L, 3L, 4L), ids(KtorInspectorFilter(errorsOnly = true)))
    assertEquals(listOf(4L), ids(KtorInspectorFilter(method = "GET", errorsOnly = true)))
    assertEquals(listOf(3L), ids(KtorInspectorFilter(query = " err ")))
    assertEquals(listOf(2L), ids(KtorInspectorFilter(query = "500")))
  }

  @Test
  fun `default filter is inactive and shows everything`() {
    assertFalse(KtorInspectorFilter().isActive)
    assertTrue(KtorInspectorFilter(method = "PUT").isActive)
    assertEquals(4, ids(KtorInspectorFilter()).size)
  }
}
