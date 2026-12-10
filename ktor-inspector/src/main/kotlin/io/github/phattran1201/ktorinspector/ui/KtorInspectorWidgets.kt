package io.github.phattran1201.ktorinspector.ui

import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspector
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel

internal const val HTTP_REDIRECT_MIN = 300
internal const val HTTP_CLIENT_ERROR_MIN = 400
internal const val HTTP_SERVER_ERROR_MIN = 500
internal const val SUBTLE_BORDER_ALPHA = 0.6f
private const val TINT_ALPHA = 0.14f
private const val PENDING_TINT_ALPHA = 0.18f
private const val PENDING_BORDER_ALPHA = 0.5f
internal const val JUST_FINISHED_FADE_MS = 3_000

// "9999 ms" in a monospace font is 7 characters of about 0.6 em.
private const val MILLIS_COLUMN_EMS = 4.4f
private const val DISABLED_ALPHA = 0.4f
private const val SELECTED_COUNT_ALPHA = 0.85f

internal val HTTP_METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE")

@Composable
internal fun methodColor(method: String): Color =
  when (method.uppercase()) {
    "GET" -> inspectorColors.blue
    "POST" -> inspectorColors.green
    "PUT" -> inspectorColors.orange
    "PATCH" -> inspectorColors.purple
    "DELETE" -> inspectorColors.danger
    else -> inspectorColors.textSubtle
  }

@Composable
internal fun statusColor(status: Int?): Color =
  when {
    status == null || status >= HTTP_SERVER_ERROR_MIN -> inspectorColors.danger
    status >= HTTP_CLIENT_ERROR_MIN -> inspectorColors.warning
    status >= HTTP_REDIRECT_MIN -> inspectorColors.info
    else -> inspectorColors.success
  }

@Composable
internal fun NText(
  text: String,
  modifier: Modifier = Modifier,
  size: TextUnit = inspectorType.body,
  color: Color = inspectorColors.text,
  weight: FontWeight? = null,
  mono: Boolean = false,
  maxLines: Int = Int.MAX_VALUE,
  textAlign: TextAlign? = null,
) {
  NText(AnnotatedString(text), modifier, size, color, weight, mono, maxLines, textAlign)
}

@Composable
internal fun NText(
  text: AnnotatedString,
  modifier: Modifier = Modifier,
  size: TextUnit = inspectorType.body,
  color: Color = inspectorColors.text,
  weight: FontWeight? = null,
  mono: Boolean = false,
  maxLines: Int = Int.MAX_VALUE,
  textAlign: TextAlign? = null,
) {
  Text(
    text = text,
    modifier = modifier,
    color = color,
    fontSize = size,
    fontWeight = weight,
    fontFamily = if (mono) FontFamily.Monospace else inspectorType.fontFamily,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
    textAlign = textAlign,
  )
}

@Composable
internal fun NIcon(
  @DrawableRes icon: Int,
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 24.dp,
  contentDescription: String? = null,
) {
  Icon(painter = painterResource(icon), contentDescription = contentDescription, tint = tint, modifier = modifier.size(size))
}

/** Outlined by default, filled when [filled]; at least 48 dp tall for touch. */
@Composable
internal fun NButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  @DrawableRes icon: Int? = null,
  color: Color = inspectorColors.accent,
  filled: Boolean = false,
  contentColor: Color = if (filled) inspectorColors.onAccent else color,
  enabled: Boolean = true,
  height: Dp = 56.dp,
  size: TextUnit = inspectorType.body,
  padding: Dp = 16.dp,
) {
  val shape = RoundedCornerShape(10.dp)
  Row(
    modifier =
      modifier
        .heightIn(min = height)
        .alpha(if (enabled) 1f else DISABLED_ALPHA)
        .clip(shape)
        .background(if (filled) color else Color.Transparent)
        .border(1.dp, color, shape)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = padding),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
  ) {
    icon?.let { NIcon(it, tint = contentColor, size = 22.dp) }
    NText(text, size = size, color = contentColor, weight = FontWeight.SemiBold, maxLines = 1)
  }
}

/** A 48 dp round icon button for toolbars with no room for a label. */
@Composable
internal fun NIconButton(
  @DrawableRes icon: Int,
  contentDescription: String,
  onClick: () -> Unit,
  enabled: Boolean = true,
  tint: Color = inspectorColors.text,
) {
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .alpha(if (enabled) 1f else DISABLED_ALPHA)
        .clip(CircleShape)
        .clickable(enabled = enabled, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    NIcon(icon, tint = tint, contentDescription = contentDescription)
  }
}

@Composable
internal fun NCheckbox(
  state: ToggleableState,
  onClick: () -> Unit,
) {
  TriStateCheckbox(
    state = state,
    onClick = onClick,
    colors =
      CheckboxDefaults.colors(
        checkedColor = inspectorColors.accent,
        uncheckedColor = inspectorColors.textSubtle,
        checkmarkColor = inspectorColors.onAccent,
      ),
  )
}

/** Tinted pill: [color] text on a light wash of itself, so the label reads in both themes. */
@Composable
internal fun HttpTag(
  text: String,
  color: Color,
  modifier: Modifier = Modifier,
  minWidth: Boolean = true,
) {
  Box(
    modifier =
      modifier
        .then(if (minWidth) Modifier.widthIn(min = 64.dp) else Modifier)
        .clip(RoundedCornerShape(6.dp))
        .background(color.copy(alpha = TINT_ALPHA))
        .padding(horizontal = 8.dp, vertical = 3.dp),
    contentAlignment = Alignment.Center,
  ) {
    NText(text, size = inspectorType.caption, color = color, weight = FontWeight.Bold, mono = true, maxLines = 1, textAlign = TextAlign.Center)
  }
}

/**
 * Square tabs side by side in one frame, split by [TabDivider]s; each tab is an [HttpFilterChip] with `segment = true`.
 */
@Composable
internal fun SegmentedTabs(content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Row(
    modifier = Modifier.height(IntrinsicSize.Min).clip(shape).border(1.dp, inspectorColors.border, shape),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    content()
  }
}

@Composable
internal fun TabDivider() {
  Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(inspectorColors.border))
}

/** Quick-filter chip: a [color] frame when off, filled with [color] when on; [count] trails the label. */
@Composable
internal fun HttpFilterChip(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  count: Int,
  color: Color = inspectorColors.accent,
  onColor: Color = inspectorColors.onAccent,
  segment: Boolean = false,
  padding: Dp = 16.dp,
) {
  val shape = RoundedCornerShape(8.dp)
  Row(
    modifier =
      Modifier
        .heightIn(min = 48.dp)
        .then(if (segment) Modifier else Modifier.clip(shape).border(1.dp, color, shape))
        .background(if (selected) color else inspectorColors.surface)
        .clickable(onClick = onClick)
        .padding(horizontal = padding),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    NText(label, size = inspectorType.body, color = if (selected) onColor else color, weight = FontWeight.Bold)
    NText(
      count.toString(),
      size = inspectorType.label,
      color = if (selected) onColor.copy(alpha = SELECTED_COUNT_ALPHA) else inspectorColors.textSubtle,
    )
  }
}

@Composable
internal fun SearchField(
  value: String,
  onValueChange: (String) -> Unit,
  placeholder: String,
  modifier: Modifier = Modifier,
  height: Dp = 56.dp,
) {
  val colors = inspectorColors
  val shape = RoundedCornerShape(10.dp)
  BasicTextField( // windowGuard:allow library has no RInput; local state, so no delayed-echo caret jump
    value = value,
    onValueChange = onValueChange,
    singleLine = true,
    textStyle = TextStyle(color = colors.text, fontSize = inspectorType.body, fontFamily = inspectorType.fontFamily),
    cursorBrush = SolidColor(colors.accent),
    modifier =
      modifier
        .heightIn(min = height)
        .clip(shape)
        .background(colors.surface)
        .border(1.dp, colors.border, shape),
    decorationBox = { field ->
      Row(modifier = Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.weight(1f)) {
          if (value.isEmpty()) NText(placeholder, color = colors.textSubtle, maxLines = 1)
          field()
        }
        if (value.isNotEmpty()) {
          Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).clickable { onValueChange("") },
            contentAlignment = Alignment.Center,
          ) {
            NIcon(KtorInspectorIcons.Close, tint = colors.textSubtle, contentDescription = "Clear search")
          }
        }
      }
    },
  )
}

/** The thumb never gets smaller than this share of the track, so it stays easy to grab. */
private const val SCROLLBAR_MIN_THUMB = 0.08f
private const val SCROLLBAR_THUMB_ALPHA = 0.55f

/** Where a list is, in pixels estimated from the average height of the rows on screen. */
private data class ScrollMetrics(
  val thumb: Float,
  val progress: Float,
)

private fun LazyListState.scrollMetrics(): ScrollMetrics? {
  val info = layoutInfo
  val rows = info.visibleItemsInfo
  if (rows.isEmpty()) return null
  val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
  val rowPx = rows.sumOf { it.size }.toFloat() / rows.size
  val content = rowPx * info.totalItemsCount
  if (content <= viewport) return null
  val scrolled = firstVisibleItemIndex * rowPx + firstVisibleItemScrollOffset
  return ScrollMetrics(
    thumb = (viewport / content).coerceIn(SCROLLBAR_MIN_THUMB, 1f),
    progress = (scrolled / (content - viewport)).coerceIn(0f, 1f),
  )
}

/** Scrolls to [fraction] of the list to the pixel, not to the nearest row, so dragging the thumb glides. */
private suspend fun LazyListState.scrollToFraction(fraction: Float) {
  val info = layoutInfo
  val rows = info.visibleItemsInfo
  if (rows.isEmpty()) return
  val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
  val rowPx = rows.sumOf { it.size }.toFloat() / rows.size
  val target = fraction * (rowPx * info.totalItemsCount - viewport).coerceAtLeast(0f)
  val index = (target / rowPx).toInt().coerceIn(0, info.totalItemsCount - 1)
  scrollToItem(index, (target - index * rowPx).roundToInt())
}

/** A scrollbar for long lists: drag the thumb, or tap anywhere on the track to jump there. */
@Composable
internal fun NFastScrollbar(
  state: LazyListState,
  modifier: Modifier = Modifier,
) {
  val metrics by remember(state) { derivedStateOf { state.scrollMetrics() } }
  val thumb = metrics?.thumb ?: return
  var dragFraction by remember(state) { mutableStateOf<Float?>(null) }
  // Conflated: while a jump is being laid out, only the finger's latest spot is kept.
  val targets = remember(state) { Channel<Float>(Channel.CONFLATED) }
  LaunchedEffect(state) { for (fraction in targets) state.scrollToFraction(fraction) }
  val currentThumb by rememberUpdatedState(thumb)

  BoxWithConstraints(
    modifier =
      modifier
        .width(40.dp)
        .pointerInput(state) {
          // Puts the thumb's middle under the finger.
          fun jump(y: Float) {
            val thumbPx = size.height * currentThumb
            val fraction = ((y - thumbPx / 2) / (size.height - thumbPx)).coerceIn(0f, 1f)
            dragFraction = fraction
            targets.trySend(fraction)
          }
          awaitEachGesture {
            val down = awaitFirstDown()
            jump(down.position.y)
            down.consume()
            verticalDrag(down.id) { change ->
              jump(change.position.y)
              change.consume()
            }
            dragFraction = null
          }
        },
  ) {
    val thumbHeight = maxHeight * thumb
    val travelPx = constraints.maxHeight * (1 - thumb)
    Box(
      Modifier
        .align(Alignment.TopCenter)
        .width(6.dp)
        .fillMaxHeight()
        .clip(CircleShape)
        .background(inspectorColors.surfaceVariant),
    )
    Box(
      Modifier
        .align(Alignment.TopCenter)
        // Read at layout time: scrolling moves the thumb without recomposing the bar.
        .offset { IntOffset(0, (travelPx * (dragFraction ?: metrics?.progress ?: 0f)).roundToInt()) }
        .width(10.dp)
        .height(thumbHeight)
        .clip(CircleShape)
        .background(inspectorColors.textSubtle.copy(alpha = SCROLLBAR_THUMB_ALPHA)),
    )
  }
}

/** Light yellow behind a call that is still running. */
internal val KtorInspectorColors.pendingTint: Color get() = warning.copy(alpha = PENDING_TINT_ALPHA)

internal val KtorInspectorColors.pendingBorder: Color get() = warning.copy(alpha = PENDING_BORDER_ALPHA)

/**
 * How much of the finished tint a call that ended at [endedAtMillis] still carries: 1 as it ends, down to 0 over
 * [JUST_FINISHED_FADE_MS], so a call that has just finished stands out. Older calls get 0 and never animate.
 */
@Composable
internal fun rememberJustFinished(
  key: Any,
  endedAtMillis: Long,
  now: () -> Long,
): Float {
  val fade = remember(key) { Animatable((1f - (now() - endedAtMillis).toFloat() / JUST_FINISHED_FADE_MS).coerceIn(0f, 1f)) }
  LaunchedEffect(key) {
    if (fade.value > 0f) fade.animateTo(0f, tween((fade.value * JUST_FINISHED_FADE_MS).roundToInt(), easing = LinearEasing))
  }
  return fade.value
}

/** [base] with [fraction] of a just-finished call's tint over it: green when it worked, red when it [failed]. */
internal fun KtorInspectorColors.withFinishedTint(
  base: Color,
  fraction: Float,
  failed: Boolean,
): Color {
  if (fraction <= 0f) return base
  val tint = (if (failed) danger else success).copy(alpha = PENDING_TINT_ALPHA)
  return lerp(base, tint.compositeOver(base), fraction)
}

private val STATUS_TAG_WIDTH = 56.dp

/**
 * The status as the last thing on a call's line, always as wide as a 3-character status so they line up down a list;
 * a call still running (null [text]) shows a spinner in the same box.
 */
@Composable
internal fun StatusTag(
  text: String?,
  color: Color,
) {
  if (text != null) {
    HttpTag(text, color, modifier = Modifier.width(STATUS_TAG_WIDTH).heightIn(min = 26.dp), minWidth = false)
    return
  }
  Box(
    modifier =
      Modifier
        .width(STATUS_TAG_WIDTH)
        .heightIn(min = 26.dp)
        .clip(RoundedCornerShape(6.dp))
        .background(color.copy(alpha = TINT_ALPHA)),
    contentAlignment = Alignment.Center,
  ) {
    CircularProgressIndicator(color = color, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
  }
}

/** Which rows are being sent again or wait for a yes; the new call is recorded, so it shows up as running, then done. */
internal class SendAgainState(
  private val inspector: KtorInspector,
  private val scope: CoroutineScope,
) {
  private var sendingIds by mutableStateOf(emptySet<Long>())
  private var confirmingId by mutableStateOf<Long?>(null)

  fun forRow(
    row: HttpLogSummary,
    available: Boolean = true,
  ): SendAgain =
    SendAgain(
      available = available && row.cannotResend == null,
      sending = row.id in sendingIds,
      confirming = confirmingId == row.id,
      // Anything but a read can change data on the server, so it asks first.
      onClick = { if (row.method.uppercase() in READ_ONLY_METHODS) send(row) else confirmingId = row.id },
      onConfirm = { send(row) },
      onCancel = { confirmingId = null },
    )

  private fun send(row: HttpLogSummary) {
    confirmingId = null
    sendingIds = sendingIds + row.id
    scope.launch {
      try {
        inspector.entries(listOf(row.id)).firstOrNull()?.let { inspector.resend(it) }
      } finally {
        sendingIds = sendingIds - row.id
      }
    }
  }
}

@Composable
internal fun rememberSendAgain(inspector: KtorInspector): SendAgainState {
  val scope = rememberCoroutineScope()
  return remember(inspector) { SendAgainState(inspector, scope) }
}

/** One row's send-again button: shown when [available], a spinner while [sending], asking first while [confirming]. */
internal class SendAgain(
  val available: Boolean,
  val sending: Boolean,
  val confirming: Boolean,
  val onClick: () -> Unit,
  val onConfirm: () -> Unit,
  val onCancel: () -> Unit,
)

@Composable
internal fun SendAgainSlot(again: SendAgain) {
  Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
    when {
      again.sending -> CircularProgressIndicator(color = inspectorColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
      again.available -> NIconButton(KtorInspectorIcons.Refresh, "Send this call again", again.onClick, enabled = !again.confirming, tint = inspectorColors.accent)
    }
  }
}

@Composable
internal fun SendAgainConfirm(
  method: String,
  again: SendAgain,
) {
  val colors = inspectorColors
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    NText(
      "This sends the $method again. It can change data on the server, for example create something twice.",
      size = inspectorType.label,
      color = colors.warning,
      weight = FontWeight.SemiBold,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      NButton("Cancel", color = colors.textSubtle, height = 48.dp, onClick = again.onCancel)
      NButton(
        "Send $method again",
        icon = KtorInspectorIcons.Refresh,
        filled = true,
        color = colors.warning,
        contentColor = colors.onAccent,
        height = 48.dp,
        onClick = again.onConfirm,
      )
    }
  }
}


/** "85 ms", right-aligned in a column as wide as 4 digits, so what follows lines up down a list. */
@Composable
internal fun MillisText(
  millis: Long,
  size: TextUnit,
) {
  val minWidth = with(LocalDensity.current) { (size.value * MILLIS_COLUMN_EMS).sp.toDp() }
  NText(
    "${millis.coerceAtLeast(0)} ms",
    size = size,
    color = inspectorColors.textSubtle,
    mono = true,
    maxLines = 1,
    textAlign = TextAlign.End,
    modifier = Modifier.widthIn(min = minWidth),
  )
}
