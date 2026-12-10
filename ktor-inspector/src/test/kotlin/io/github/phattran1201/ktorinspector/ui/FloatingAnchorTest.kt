package io.github.phattran1201.ktorinspector.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FloatingAnchorTest {
  private val screen = Size(1920f, 1080f)

  @Test
  fun `a card keeps its top and its nearer side when it grows or shrinks`() {
    // Top right: the right and top edges stay.
    assertEquals(Offset(1360f, 108f), anchoredTopLeft(1f, 0.1f, IntSize(560, 60), screen))
    assertEquals(Offset(1360f, 108f), anchoredTopLeft(1f, 0.1f, IntSize(560, 400), screen))
    // Lower left: the top stays, so opening grows down and closing shrinks up.
    assertEquals(Offset(192f, 540f), anchoredTopLeft(0.1f, 0.5f, IntSize(560, 60), screen))
    assertEquals(Offset(192f, 540f), anchoredTopLeft(0.1f, 0.5f, IntSize(560, 400), screen))
    // Too tall for the room below: pushed up just enough to stay on screen.
    assertEquals(Offset(192f, 680f), anchoredTopLeft(0.1f, 0.9f, IntSize(560, 400), screen))
  }

  @Test
  fun `a dropped card comes back where it was dropped`() {
    listOf(Offset(100f, 50f), Offset(1300f, 50f), Offset(100f, 850f), Offset(1300f, 600f)).forEach { topLeft ->
      val size = IntSize(560, 200)
      val at = anchorFractions(topLeft, size, screen)
      val back = anchoredTopLeft(at.x, at.y, size, screen)
      assertEquals(topLeft.x, back.x, 0.5f)
      assertEquals(topLeft.y, back.y, 0.5f)
    }
  }

  @Test
  fun `a card bigger than the screen side stays on it`() {
    assertEquals(Offset(0f, 0f), anchoredTopLeft(1f, 1f, IntSize(2000, 1200), screen))
  }
}
