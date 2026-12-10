package io.github.phattran1201.ktorinspector.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.KtorInspectorSupportSender

/** Whether the full log is open and the call it opens on; [open] it from a menu, a debug button or a shake. */
@Stable
public class KtorInspectorHostState {
  public var isOpen: Boolean by mutableStateOf(false)
    private set

  public var focusId: Long? by mutableStateOf(null)
    private set

  public fun open(focusId: Long? = null) {
    this.focusId = focusId
    isOpen = true
  }

  public fun close() {
    isOpen = false
  }
}

@Composable
public fun rememberKtorInspectorHostState(): KtorInspectorHostState = remember { KtorInspectorHostState() }

/**
 * The whole viewer in one call: [KtorInspectorScreen] while [state] is open, inside [container] (your dialog or
 * full-screen sheet; by default it fills this spot), and [KtorInspectorFloatingOverlay] once it is minimized. Put it last
 * in your root Box. With [enabled] false nothing shows, though calls are still recorded.
 */
@Composable
public fun KtorInspectorHost(
  inspector: KtorInspector,
  state: KtorInspectorHostState = rememberKtorInspectorHostState(),
  enabled: Boolean = true,
  // For the floating log, e.g. padding from the screen edges.
  modifier: Modifier = Modifier,
  colors: KtorInspectorColors = KtorInspectorDefaults.colors(),
  typography: KtorInspectorTypography = KtorInspectorTypography(),
  formats: KtorInspectorFormats = remember { KtorInspectorDefaults.formats() },
  share: KtorInspectorShareOptions = remember { KtorInspectorShareOptions() },
  supportSender: KtorInspectorSupportSender? = null,
  container: @Composable (onDismiss: () -> Unit, content: @Composable () -> Unit) -> Unit = { _, content -> content() },
) {
  if (!enabled) return
  if (state.isOpen) {
    container(state::close) {
      KtorInspectorScreen(
        inspector = inspector,
        modifier = Modifier.fillMaxSize(),
        colors = colors,
        typography = typography,
        formats = formats,
        share = share,
        focusId = state.focusId,
        onMinimize = state::close,
        supportSender = supportSender,
      )
    }
  } else {
    KtorInspectorFloatingOverlay(inspector, onOpen = state::open, modifier = modifier, colors = colors, typography = typography, formats = formats)
  }
}
