package io.github.phattran1201.ktorinspector.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.phattran1201.ktorinspector.HttpLogPending
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.KtorInspectorFloating
import io.github.phattran1201.ktorinspector.KtorInspectorFloatingStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val NO_CALL_YET = -1L
private const val MAX_BADGE = 99
private const val HALF = 0.5f
private val GRIP_WIDTH = 14.dp
private const val FAILED_ROW_ALPHA = 0.06f
private const val BUSY_HOLD_MS = 400L
private const val PENDING_TICK_MS = 100L
private val COMPACT_PADDING = 10.dp
private const val LONGEST_METHOD = "DELETE"
private val MENU_WIDTH = 240.dp
private val MENU_GAP = 4.dp
private val ROW_STEP = 48.dp
private val HEADER_ICON_WIDTH = 42.dp

private val STYLE_LABELS =
  listOf(
    KtorInspectorFloatingStyle.Expandable to "List",
    KtorInspectorFloatingStyle.Bubble to "Bubble",
  )

/**
 * The floating mini log the viewer minimizes into (see [KtorInspector.floating]): drag it anywhere, tap it to open the full
 * log ([onOpen], with the tapped call's id, or null), clear saved calls in place, collapse the list into a round red
 * bug bubble (tap to restore the list), and pick its look with the gear. While calls are running the bubble spins and
 * the lines show them first. Draws nothing while it is hidden. It opens no window: put it last in a full-size Box over
 * your app, so it moves within that Box and lets every other touch through.
 */
@Composable
public fun KtorInspectorFloatingOverlay(
  inspector: KtorInspector,
  onOpen: (focusId: Long?) -> Unit,
  modifier: Modifier = Modifier,
  colors: KtorInspectorColors = KtorInspectorDefaults.colors(),
  typography: KtorInspectorTypography = KtorInspectorTypography(),
  formats: KtorInspectorFormats = remember { KtorInspectorDefaults.formats() },
) {
  val state by inspector.floating.collectAsState()
  if (!state.visible) return
  CompositionLocalProvider(
    LocalKtorInspectorColors provides colors,
    LocalKtorInspectorTypography provides typography,
    LocalKtorInspectorFormats provides formats,
  ) {
    FloatingContent(inspector, state, onOpen, modifier)
  }
}

@Composable
private fun FloatingContent(
  inspector: KtorInspector,
  state: KtorInspectorFloating,
  onOpen: (Long?) -> Unit,
  modifier: Modifier,
) {
  val summaries by inspector.summaries.collectAsState(initial = emptyList())
  val running by inspector.inFlight.collectAsState()
  // Stays on a moment after the last call ends, so quick calls show as a blink instead of flicker.
  val busy by produceState(false, running > 0) {
    if (running > 0) {
      value = true
    } else {
      delay(BUSY_HOLD_MS)
      value = false
    }
  }
  val scope = rememberCoroutineScope()
  // Failures newer than this are "new": the ones before minimizing were already seen in the full log.
  var seenId by remember { mutableLongStateOf(NO_CALL_YET) }
  LaunchedEffect(summaries.isNotEmpty()) {
    if (seenId == NO_CALL_YET && summaries.isNotEmpty()) seenId = summaries.first().id
  }
  val newFailures = if (seenId == NO_CALL_YET) 0 else summaries.count { it.id > seenId && it.isFailure }
  // The row count being dragged at the bottom of the open line, kept until the saved one arrives.
  var draggedRows by remember { mutableStateOf<Int?>(null) }
  val rows = draggedRows ?: state.rows
  val limit = rows
  val pending by inspector.pending.collectAsState()
  // Ticks only while calls run, for their live milliseconds.
  val clock by produceState(inspector.now(), pending) {
    value = inspector.now()
    while (pending.isNotEmpty()) {
      delay(PENDING_TICK_MS)
      value = inspector.now()
    }
  }
  val shown =
    remember(summaries, pending, clock, state.onlyFailures, state.method, limit) {
      val method = state.method
      // Running calls first: they have no status yet, so "Issues" leaves them out.
      val running =
        if (state.onlyFailures) {
          emptyList()
        } else {
          pending.filter { method == null || it.method.equals(method, ignoreCase = true) }.take(limit).map {
            MiniCall.Running(
              it,
              clock - it.startedAtMillis,
            )
          }
        }
      running +
        summaries
          .asSequence()
          .filter { (!state.onlyFailures || it.isFailure) && (method == null || it.method.equals(method, ignoreCase = true)) }
          .take(limit - running.size)
          .map(MiniCall::Done)
          .toList()
    }
  val failureCount = remember(summaries) { summaries.count { it.isFailure } }
  val methodCounts = remember(summaries) { summaries.groupingBy { it.method.uppercase() }.eachCount() }
  val resendOn = inspector.canResend()
  val sendAgain = rememberSendAgain(inspector)
  val open = { id: Long? ->
    seenId = summaries.firstOrNull()?.id ?: seenId
    onOpen(id)
  }
  val update = { change: (KtorInspectorFloating) -> KtorInspectorFloating ->
    scope.launch { inspector.updateFloating(change) }
    Unit
  }

  // Settings belong to the open line, so closing it closes them too.
  // Where the button that opened the method menu or the settings is (root coordinates) while it is open.
  var methodMenu by remember { mutableStateOf<Rect?>(null) }
  var settingsAt by remember { mutableStateOf<Rect?>(null) }
  var confirmClear by remember { mutableStateOf(false) }
  LaunchedEffect(state.expanded, state.style, state.docked) {
    methodMenu = null
    settingsAt = null
    confirmClear = false
  }
  LaunchedEffect(summaries.isEmpty()) {
    if (summaries.isEmpty()) confirmClear = false
  }

  var origin by remember { mutableStateOf(Offset.Zero) }
  BoxWithConstraints(modifier = modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
    var dragged by remember { mutableStateOf<Offset?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val screen = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
    val current by rememberUpdatedState(state)
    val density = LocalDensity.current
    // The width being dragged, in dp, kept until the saved one arrives (like the position).
    var resized by remember { mutableStateOf<Float?>(null) }
    val widest =
      with(density) {
        constraints.maxWidth.toDp().value
      }.coerceIn(KtorInspectorFloating.MIN_WIDTH.toFloat(), KtorInspectorFloating.MAX_WIDTH.toFloat())
    val cardWidth = (resized ?: state.width.toFloat()).coerceIn(KtorInspectorFloating.MIN_WIDTH.toFloat(), widest)
    // The grip sits on the side facing the middle of the screen, so the card grows away from the edge it is kept at.
    val gripAtStart = state.x > HALF
    val grip =
      Grip(
        atStart = gripAtStart,
        onDrag = { dxPx ->
          val dx = with(density) { dxPx.toDp().value }
          resized = ((resized ?: cardWidth) + if (gripAtStart) -dx else dx).coerceIn(KtorInspectorFloating.MIN_WIDTH.toFloat(), widest)
        },
        onDragEnd = {
          resized?.let { end ->
            scope.launch {
              inspector.updateFloating { it.copy(width = end.roundToInt()) }
              resized = null
            }
          }
        },
      )
    val rowStepPx = with(density) { ROW_STEP.toPx() }
    var dragStartRows by remember { mutableIntStateOf(0) }
    var rowDrag by remember { mutableFloatStateOf(0f) }
    val rowsGrip =
      RowsGrip(
        onStart = {
          dragStartRows = rows
          rowDrag = 0f
        },
        onDrag = { dy ->
          rowDrag += dy
          draggedRows =
            (dragStartRows + (rowDrag / rowStepPx).roundToInt()).coerceIn(KtorInspectorFloating.MIN_ROWS, KtorInspectorFloating.MAX_ROWS)
        },
        onEnd = {
          draggedRows?.let { end ->
            scope.launch {
              inspector.updateFloating { it.copy(rows = end) }
              draggedRows = null
            }
          }
        },
      )
    val card: @Composable (@Composable () -> Unit) -> Unit = { content -> FloatingCard(cardWidth.dp, grip, content) }
    val toggleSettings = { anchor: Rect -> settingsAt = if (settingsAt == null) anchor else null }
    val again: SendAgainFor? =
      if (state.sendAgain &&
        resendOn
      ) {
        { call -> (call as? MiniCall.Done)?.let { sendAgain.forRow(it.row) } }
      } else {
        null
      }
    val hide = {
      settingsAt = null
      confirmClear = false
      update { it.copy(visible = false) }
    }
    val dock = {
      settingsAt = null
      methodMenu = null
      confirmClear = false
      update { it.copy(docked = true) }
    }
    val undock = {
      settingsAt = null
      update { it.copy(docked = false) }
    }
    val clearLog = {
      confirmClear = false
      scope.launch { inspector.clear() }
      Unit
    }
    var bubbleBounds by remember { mutableStateOf(Rect.Zero) }
    Box(
      modifier =
        Modifier
          // Placed from the size measured in this same pass, so opening or closing never shows a frame off its place.
          .layout { measurable, outer ->
            val placeable = measurable.measure(outer.copy(minWidth = 0, minHeight = 0))
            layout(outer.maxWidth, outer.maxHeight) {
              val at = dragged ?: anchoredTopLeft(current.x, current.y, IntSize(placeable.width, placeable.height), screen)
              placeable.place(at.x.roundToInt(), at.y.roundToInt())
            }
          }.onSizeChanged { size = it }
          .pointerInput(screen) {
            detectDragGestures(
              onDragEnd = {
                val end = dragged ?: return@detectDragGestures
                // Keeps the dragged spot until the saved one arrives, so it never jumps back for a frame.
                scope.launch {
                  val at = anchorFractions(end, size, screen)
                  inspector.updateFloating { it.copy(x = at.x, y = at.y) }
                  dragged = null
                }
              },
              onDragCancel = { dragged = null },
            ) { change, amount ->
              change.consume()
              val from = dragged ?: anchoredTopLeft(current.x, current.y, size, screen)
              dragged =
                Offset(
                  (from.x + amount.x).coerceIn(0f, (screen.width - size.width).coerceAtLeast(0f)),
                  (from.y + amount.y).coerceIn(0f, (screen.height - size.height).coerceAtLeast(0f)),
                )
            }
          },
    ) {
      if (state.docked) {
        Box(modifier = Modifier.onGloballyPositioned { bubbleBounds = it.boundsInRoot() }) {
          Bubble(
            summaries.firstOrNull(),
            newFailures,
            busy,
            running,
            contentDescription = "Show floating log",
            onClick = undock,
            onLongClick = { toggleSettings(bubbleBounds) },
          )
        }
      } else {
        when (state.style) {
          KtorInspectorFloatingStyle.Bubble -> {
            Box(modifier = Modifier.onGloballyPositioned { bubbleBounds = it.boundsInRoot() }) {
              Bubble(
                summaries.firstOrNull(),
                newFailures,
                busy,
                running,
                contentDescription = "Open Network Inspector",
                onClick = { open(null) },
                onLongClick = { toggleSettings(bubbleBounds) },
              )
            }
          }

          KtorInspectorFloatingStyle.Expandable -> {
            ExpandableLine(
              calls = shown,
              state = state,
              totalCount = summaries.size,
              confirmClear = confirmClear,
              newFailures = newFailures,
              failureCount = failureCount,
              methodMenuOpen = methodMenu != null,
              onMethodMenu = { anchor -> methodMenu = if (methodMenu == null) anchor else null },
              now = inspector::now,
              again = again,
              rowsGrip = rowsGrip,
              card = card,
              onOpen = open,
              onChange = update,
              onSettings = toggleSettings,
              onClearClick = { confirmClear = !confirmClear },
              onClearCancel = { confirmClear = false },
              onClearConfirm = clearLog,
              onDock = dock,
              onHide = hide,
            )
          }
        }
      }
    }
    val gap = with(density) { MENU_GAP.toPx() }
    methodMenu?.let { anchor ->
      DismissArea { methodMenu = null }
      MethodMenu(state.method, methodCounts, Modifier.dropDownAt(anchor, origin, gap)) { method ->
        methodMenu = null
        update { it.copy(method = method) }
      }
    }
    settingsAt?.let { anchor ->
      DismissArea { settingsAt = null }
      Box(modifier = Modifier.dropDownAt(anchor, origin, gap)) {
        FloatingSettings(
          state = state,
          rows = rows,
          totalCount = summaries.size,
          resendOn = resendOn,
          onChange = update,
          onDockToggle = if (state.docked) undock else dock,
          onClear = clearLog,
          onHide = hide,
          onDone = { settingsAt = null },
        )
      }
    }
  }
}

/** Covers the screen under a drop-down: a tap anywhere else closes it. */
@Composable
private fun DismissArea(onDismiss: () -> Unit) {
  val dismiss by rememberUpdatedState(onDismiss)
  Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { dismiss() } })
}

/**
 * Places a drop-down under the button at [anchor] (root coordinates; [origin] is this box's), or over it when there is
 * no room below; it lines up with the button's left edge, or its right edge when the button is past the screen middle.
 */
private fun Modifier.dropDownAt(
  anchor: Rect,
  origin: Offset,
  gap: Float,
): Modifier =
  layout { measurable, outer ->
    val placeable = measurable.measure(outer.copy(minWidth = 0, minHeight = 0))
    layout(outer.maxWidth, outer.maxHeight) {
      val button = anchor.translate(-origin)
      val left = if (button.center.x > outer.maxWidth / 2f) button.right - placeable.width else button.left
      val below = button.bottom + gap
      val top = if (below + placeable.height <= outer.maxHeight) below else button.top - gap - placeable.height
      placeable.place(
        left.coerceIn(0f, (outer.maxWidth - placeable.width).coerceAtLeast(0).toFloat()).roundToInt(),
        top.coerceIn(0f, (outer.maxHeight - placeable.height).coerceAtLeast(0).toFloat()).roundToInt(),
      )
    }
  }

/**
 * Top-left of a card of [size] as fractions of the [screen]: [y] is its top edge, so it opens downward and closes upward;
 * [x] is its left edge up to the middle and its right edge past it, so a resize grows away from the nearer side.
 */
internal fun anchoredTopLeft(
  x: Float,
  y: Float,
  size: IntSize,
  screen: Size,
): Offset {
  val left = if (x > HALF) x * screen.width - size.width else x * screen.width
  val top = y * screen.height
  return Offset(
    left.coerceIn(0f, (screen.width - size.width).coerceAtLeast(0f)),
    top.coerceIn(0f, (screen.height - size.height).coerceAtLeast(0f)),
  )
}

/** The x and y that put a card of [size] back at [topLeft] (see [anchoredTopLeft]). */
internal fun anchorFractions(
  topLeft: Offset,
  size: IntSize,
  screen: Size,
): Offset {
  val right = topLeft.x + size.width
  val x = if (topLeft.x + size.width / 2f > screen.width / 2) right / screen.width else topLeft.x / screen.width
  val y = topLeft.y / screen.height
  return Offset(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
}

/**
 * Round red bug button: the last call's status as its ring, a spinning ring and the count while calls run, new failures
 * as a badge; long press for settings.
 */
@Composable
private fun Bubble(
  latest: HttpLogSummary?,
  newFailures: Int,
  busy: Boolean,
  running: Int,
  contentDescription: String = "Open Network Inspector",
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val colors = inspectorColors
  val ringColor = latest?.let { statusColor(it.status) }?.takeIf { it != colors.danger } ?: colors.surface
  Box(contentAlignment = Alignment.Center) {
    if (busy) CircularProgressIndicator(color = colors.accent, strokeWidth = 4.dp, modifier = Modifier.size(72.dp))
    Surface(
      modifier = Modifier.size(72.dp).padding(4.dp),
      shape = CircleShape,
      color = colors.danger,
      shadowElevation = 8.dp,
      border = BorderStroke(3.dp, ringColor),
    ) {
      Box(modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick), contentAlignment = Alignment.Center) {
        NIcon(KtorInspectorIcons.BugReport, tint = colors.onDanger, size = 30.dp, contentDescription = contentDescription)
      }
    }
    if (newFailures > 0) FailureBadge(newFailures, Modifier.align(Alignment.TopEnd))
    if (running > 0) CountBadge(running, colors.accent, colors.onAccent, Modifier.align(Alignment.BottomEnd))
  }
}

/** The closed list: the last call (or failure) with its status and time, plus the controls; [extra] goes before them. */
@Composable
private fun ClosedLine(
  latest: MiniCall?,
  newFailures: Int,
  now: () -> Long,
  again: SendAgainFor?,
  onOpen: (Long?) -> Unit,
  onHide: () -> Unit,
  extra: @Composable () -> Unit = {},
) {
  val colors = inspectorColors
  val rowAgain = latest?.let { again?.invoke(it) }
  Column {
    Row(
      modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      if (latest == null) {
        NText("No calls yet", size = inspectorType.label, color = colors.textSubtle, modifier = Modifier.weight(1f).padding(start = 8.dp))
      } else {
        key(latest.key) {
          Box(
            modifier =
              Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .background(latest.tint(colors.surface, now), RoundedCornerShape(8.dp))
                .clickable { onOpen(latest.openId) }
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterStart,
          ) {
            CallLine(latest, rowAgain)
          }
        }
      }
      if (newFailures > 0) FailureBadge(newFailures)
      extra()
      NIconButton(KtorInspectorIcons.Close, "Hide floating log", onHide, tint = colors.textSubtle)
    }
    if (latest is MiniCall.Done && rowAgain?.confirming == true) {
      Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { SendAgainConfirm(latest.row.method, rowAgain) }
    }
  }
}

/**
 * Closed: the last call on one line with the arrow, minimize and close. Open: a header of icons (clear, open the full log,
 * settings, collapse, minimize, close) over the latest [KtorInspectorFloating.rows] calls. Both are kept ([KtorInspectorFloating.expanded]).
 */
@Composable
private fun ExpandableLine(
  calls: List<MiniCall>,
  state: KtorInspectorFloating,
  totalCount: Int,
  confirmClear: Boolean,
  newFailures: Int,
  failureCount: Int,
  methodMenuOpen: Boolean,
  onMethodMenu: (Rect) -> Unit,
  now: () -> Long,
  again: SendAgainFor?,
  rowsGrip: RowsGrip,
  card: @Composable (@Composable () -> Unit) -> Unit,
  onOpen: (Long?) -> Unit,
  onChange: ((KtorInspectorFloating) -> KtorInspectorFloating) -> Unit,
  onSettings: (Rect) -> Unit,
  onClearClick: () -> Unit,
  onClearCancel: () -> Unit,
  onClearConfirm: () -> Unit,
  onDock: () -> Unit,
  onHide: () -> Unit,
) {
  val colors = inspectorColors
  val toggle = { onChange { it.copy(expanded = !it.expanded) } }
  var gearBounds by remember { mutableStateOf(Rect.Zero) }
  card {
    // Opening grows down and closing shrinks up from the header, which keeps its place (see anchoredTopLeft).
    Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
      if (!state.expanded) {
        ClosedLine(calls.firstOrNull(), newFailures, now, again, onOpen, onHide) {
          NIconButton(KtorInspectorIcons.KeyboardArrowDown, "Show more calls", toggle, tint = colors.accent)
          NIconButton(KtorInspectorIcons.Remove, "Minimize to bubble", onDock, tint = colors.textSubtle)
        }
      } else {
        Column {
          Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Row(
              modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              HttpFilterChip(
                label = "Issues",
                selected = state.onlyFailures,
                count = failureCount,
                color = colors.danger,
                onColor = colors.onDanger,
                padding = COMPACT_PADDING,
                onClick = { onChange { it.copy(onlyFailures = !it.onlyFailures) } },
              )
              MethodButton(state.method, open = methodMenuOpen, onClick = onMethodMenu)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
              FloatingHeaderIcon(KtorInspectorIcons.Delete, "Clear log", onClearClick, enabled = totalCount > 0, tint = colors.danger)
              FloatingHeaderIcon(KtorInspectorIcons.OpenInFull, "Open Network Inspector", { onOpen(null) }, tint = colors.textSubtle)
              Box(modifier = Modifier.onGloballyPositioned { gearBounds = it.boundsInRoot() }) {
                FloatingHeaderIcon(
                  KtorInspectorIcons.Settings,
                  "Floating log settings",
                  { onSettings(gearBounds) },
                  tint = colors.textSubtle,
                )
              }
              FloatingHeaderIcon(KtorInspectorIcons.KeyboardArrowUp, "Show fewer calls", toggle, tint = colors.accent)
              FloatingHeaderIcon(KtorInspectorIcons.Remove, "Minimize to bubble", onDock, tint = colors.textSubtle)
              FloatingHeaderIcon(KtorInspectorIcons.Close, "Hide floating log", onHide, tint = colors.textSubtle)
            }
          }
          Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.border))
          if (confirmClear && totalCount > 0) {
            FloatingConfirmClear(totalCount, onCancel = onClearCancel, onConfirm = onClearConfirm)
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.border))
          }
          if (calls.isEmpty()) {
            NText(
              listOfNotNull("No", state.method, if (state.onlyFailures) "failed calls" else "calls").joinToString(" "),
              size = inspectorType.label,
              color = colors.textSubtle,
              modifier = Modifier.padding(16.dp),
            )
          }
          calls.forEach { call -> key(call.key) { CallRow(call, now, again, onOpen) } }
          RowsHandle(rowsGrip)
        }
      }
    }
  }
}

@Composable
private fun FloatingHeaderIcon(
  icon: Int,
  contentDescription: String,
  onClick: () -> Unit,
  enabled: Boolean = true,
  tint: Color = inspectorColors.text,
) {
  Box(
    modifier =
      Modifier
        .size(HEADER_ICON_WIDTH)
        .alpha(if (enabled) 1f else 0.4f)
        .clip(CircleShape)
        .clickable(enabled = enabled, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    NIcon(icon, tint = tint, contentDescription = contentDescription)
  }
}

@Composable
private fun FloatingConfirmClear(
  count: Int,
  onCancel: () -> Unit,
  onConfirm: () -> Unit,
) {
  val colors = inspectorColors
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .background(colors.danger.copy(alpha = FAILED_ROW_ALPHA).compositeOver(colors.surface))
        .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    NText("Delete all $count saved calls?", size = inspectorType.label, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
    NButton("Cancel", color = colors.textSubtle, height = 48.dp, size = inspectorType.label, padding = COMPACT_PADDING, onClick = onCancel)
    NButton(
      "Delete",
      icon = KtorInspectorIcons.Delete,
      color = colors.danger,
      contentColor = colors.onDanger,
      filled = true,
      height = 48.dp,
      size = inspectorType.label,
      padding = COMPACT_PADDING,
      onClick = onConfirm,
    )
  }
}

/**
 * A tappable [call] in a list, yellow while it runs, then green or red fading out, and light red if it failed; opens the
 * full log (on it, once it has a row). With [again], a finished call that can be sent again has ↻ at its end.
 */
@Composable
private fun CallRow(
  call: MiniCall,
  now: () -> Long,
  again: SendAgainFor?,
  onOpen: (Long?) -> Unit,
) {
  val colors = inspectorColors
  val failed = call is MiniCall.Done && call.row.isFailure
  val rowAgain = again?.invoke(call)
  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .background(
          call.tint(if (failed) colors.danger.copy(alpha = FAILED_ROW_ALPHA).compositeOver(colors.surface) else colors.surface, now),
        ),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(
        modifier =
          Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .clickable { onOpen(call.openId) }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        CallLine(call, rowAgain)
      }
    }
    if (call is MiniCall.Done && rowAgain?.confirming == true) {
      Box(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { SendAgainConfirm(call.row.method, rowAgain) }
    }
  }
}

/** The send-again button of a row in the mini log; null on running calls, which have nothing to send yet. */
private typealias SendAgainFor = (MiniCall) -> SendAgain?

/** Drag handle under the open line's calls: down shows more, up fewer, one call per [ROW_STEP]. */
private class RowsGrip(
  val onStart: () -> Unit,
  val onDrag: (dyPx: Float) -> Unit,
  val onEnd: () -> Unit,
)

@Composable
private fun RowsHandle(grip: RowsGrip) {
  val current by rememberUpdatedState(grip)
  Box(
    modifier =
      Modifier
        .fillMaxWidth()
        .height(20.dp)
        .pointerInput(Unit) {
          detectVerticalDragGestures(
            onDragStart = { current.onStart() },
            onDragEnd = { current.onEnd() },
            onDragCancel = { current.onEnd() },
          ) { change, amount ->
            change.consume()
            current.onDrag(amount)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(modifier = Modifier.width(32.dp).height(4.dp).background(inspectorColors.border, CircleShape))
  }
}

/** − count + for how many calls a list shows, within [KtorInspectorFloating.MIN_ROWS]..[KtorInspectorFloating.MAX_ROWS]. */
@Composable
private fun RowsStepper(
  rows: Int,
  onRows: (Int) -> Unit,
) {
  val colors = inspectorColors
  Row(verticalAlignment = Alignment.CenterVertically) {
    NIconButton(
      KtorInspectorIcons.Remove,
      "Fewer calls",
      { onRows(rows - 1) },
      enabled = rows > KtorInspectorFloating.MIN_ROWS,
      tint = colors.accent,
    )
    NText(
      rows.toString(),
      size = inspectorType.label,
      weight = FontWeight.Bold,
      textAlign = TextAlign.Center,
      modifier = Modifier.width(32.dp),
    )
    NIconButton(
      KtorInspectorIcons.Add,
      "More calls",
      { onRows(rows + 1) },
      enabled = rows < KtorInspectorFloating.MAX_ROWS,
      tint = colors.accent,
    )
  }
}

/** A row of the mini log: a finished call, or one still waiting for its answer. */
private sealed interface MiniCall {
  /** The call to open the full log on; a running call has no row yet, so the log opens as is. */
  val openId: Long?

  val key: Any

  data class Done(
    val row: HttpLogSummary,
  ) : MiniCall {
    override val openId: Long get() = row.id
    override val key: Any get() = row.id
  }

  data class Running(
    val call: HttpLogPending,
    val elapsedMillis: Long,
  ) : MiniCall {
    override val openId: Long? get() = null
    override val key: Any get() = "pending-${call.key}"
  }
}

/** Yellow while the call runs; once done, green (or red if it failed) over [base], fading out over the first seconds. */
@Composable
private fun MiniCall.tint(
  base: Color,
  now: () -> Long,
): Color =
  when (this) {
    is MiniCall.Running -> {
      inspectorColors.pendingTint.compositeOver(base)
    }

    is MiniCall.Done -> {
      inspectorColors.withFinishedTint(
        base,
        rememberJustFinished(key, row.startedAtMillis + row.durationMillis, now),
        row.isFailure,
      )
    }
  }

@Composable
private fun CallLine(
  call: MiniCall,
  again: SendAgain?,
) {
  when (call) {
    is MiniCall.Done -> DoneLine(call.row, again)
    is MiniCall.Running -> RunningLine(call)
  }
}

/** Method, path, the milliseconds it has waited and its start time, and a spinner where the status goes. */
@Composable
private fun RunningLine(running: MiniCall.Running) {
  val colors = inspectorColors
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    HttpTag(running.call.method, methodColor(running.call.method))
    NText(
      running.call.url.pathOnly(),
      size = inspectorType.label,
      weight = FontWeight.SemiBold,
      maxLines = 1,
      modifier = Modifier.weight(1f),
    )
    MillisText(running.elapsedMillis, inspectorType.caption)
    NText(
      "· ${LocalKtorInspectorFormats.current.time(running.call.startedAtMillis)}",
      size = inspectorType.caption,
      color = colors.textSubtle,
      maxLines = 1,
    )
    StatusTag(null, colors.warning)
  }
}

/** Method, path, ↻ when [call] can be sent again, its duration and time, and its status last. */
@Composable
private fun DoneLine(
  call: HttpLogSummary,
  again: SendAgain?,
) {
  val colors = inspectorColors
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    HttpTag(call.method, methodColor(call.method))
    NText(
      call.url.pathOnly(),
      size = inspectorType.label,
      weight = FontWeight.SemiBold,
      color = if (call.isFailure) colors.danger else colors.text,
      maxLines = 1,
      modifier = Modifier.weight(1f),
    )
    if (again?.available == true || again?.sending == true) SendAgainSlot(again)
    MillisText(call.durationMillis, inspectorType.caption)
    NText(
      "· ${LocalKtorInspectorFormats.current.time(call.startedAtMillis)}",
      size = inspectorType.caption,
      color = colors.textSubtle,
      maxLines = 1,
    )
    StatusTag(call.status?.toString() ?: "ERR", statusColor(call.status))
  }
}

/** The method filter: the picked method in its colour, or a grey "All" when every method shows; opens [MethodMenu]. */
@Composable
private fun MethodButton(
  method: String?,
  open: Boolean,
  onClick: (Rect) -> Unit,
) {
  val colors = inspectorColors
  var bounds by remember { mutableStateOf(Rect.Zero) }
  val color = method?.let { methodColor(it) } ?: colors.border
  val shape = RoundedCornerShape(8.dp)
  Row(
    modifier =
      Modifier
        .heightIn(min = 48.dp)
        .onGloballyPositioned { bounds = it.boundsInRoot() }
        .clip(shape)
        .border(1.dp, color, shape)
        .clickable { onClick(bounds) }
        .padding(start = COMPACT_PADDING, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    // Sized by the longest method, so the button keeps its width whatever is picked.
    Box(contentAlignment = Alignment.CenterStart) {
      NText(LONGEST_METHOD, size = inspectorType.body, weight = FontWeight.Bold, modifier = Modifier.alpha(0f).clearAndSetSemantics {})
      NText(method ?: "All", size = inspectorType.body, color = method?.let { color } ?: colors.textSubtle, weight = FontWeight.Bold)
    }
    NIcon(
      if (open) KtorInspectorIcons.KeyboardArrowUp else KtorInspectorIcons.KeyboardArrowDown,
      tint =
        method?.let { color } ?: colors.textSubtle,
      size = 22.dp,
    )
  }
}

/** Drop-down over the log: All (grey), then each method with its count; the picked one is ticked. */
@Composable
private fun MethodMenu(
  selected: String?,
  counts: Map<String, Int>,
  modifier: Modifier = Modifier,
  onPick: (String?) -> Unit,
) {
  val colors = inspectorColors
  Surface(
    modifier = modifier.width(MENU_WIDTH),
    shape = RoundedCornerShape(12.dp),
    color = colors.surface,
    shadowElevation = 12.dp,
    border = BorderStroke(1.dp, colors.border),
  ) {
    Column(modifier = Modifier.padding(vertical = 6.dp)) {
      (listOf<String?>(null) + HTTP_METHODS).forEach { method ->
        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .background(if (method == selected) colors.surfaceVariant else colors.surface)
              .clickable { onPick(method) }
              .padding(horizontal = 16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          if (method == null) {
            Box(modifier = Modifier.weight(1f)) { HttpTag("All", colors.textSubtle) }
            NText(counts.values.sum().toString(), size = inspectorType.label, color = colors.textSubtle)
          } else {
            Box(modifier = Modifier.weight(1f)) { HttpTag(method, methodColor(method)) }
            NText((counts[method] ?: 0).toString(), size = inspectorType.label, color = colors.textSubtle)
          }
          Box(modifier = Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            if (method == selected) NIcon(KtorInspectorIcons.Check, tint = colors.accent, size = 22.dp)
          }
        }
      }
    }
  }
}

@Composable
private fun FailureBadge(
  count: Int,
  modifier: Modifier = Modifier,
) {
  CountBadge(count, inspectorColors.danger, inspectorColors.onDanger, modifier)
}

@Composable
private fun CountBadge(
  count: Int,
  color: Color,
  contentColor: Color,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .widthIn(min = 26.dp)
        .heightIn(min = 26.dp)
        .background(color, CircleShape)
        .border(1.5.dp, inspectorColors.surface, CircleShape)
        .padding(horizontal = 6.dp),
    contentAlignment = Alignment.Center,
  ) {
    val label = if (count > MAX_BADGE) "$MAX_BADGE+" else count.toString()
    NText(label, size = inspectorType.caption, color = contentColor, weight = FontWeight.Bold)
  }
}

/** Drag handle on one side of the card that sets its width. */
private class Grip(
  val atStart: Boolean,
  val onDrag: (dxPx: Float) -> Unit,
  val onDragEnd: () -> Unit,
)

@Composable
private fun FloatingCard(
  width: Dp = Dp.Unspecified,
  grip: Grip? = null,
  content: @Composable () -> Unit,
) {
  Surface(
    modifier = if (width == Dp.Unspecified) Modifier else Modifier.width(width),
    shape = RoundedCornerShape(14.dp),
    color = inspectorColors.surface,
    shadowElevation = 8.dp,
    border = BorderStroke(1.dp, inspectorColors.border),
  ) {
    if (grip == null) {
      content()
    } else {
      // The grip is laid over the content's side, not sized by intrinsics, so the content can animate its height.
      Box {
        Box(
          modifier = Modifier.padding(start = if (grip.atStart) GRIP_WIDTH else 0.dp, end = if (grip.atStart) 0.dp else GRIP_WIDTH),
        ) { content() }
        Box(modifier = Modifier.matchParentSize(), contentAlignment = if (grip.atStart) Alignment.CenterStart else Alignment.CenterEnd) {
          ResizeGrip(grip)
        }
      }
    }
  }
}

@Composable
private fun ResizeGrip(grip: Grip) {
  val current by rememberUpdatedState(grip)
  Box(
    modifier =
      Modifier
        .width(GRIP_WIDTH)
        .fillMaxHeight()
        .pointerInput(Unit) {
          detectHorizontalDragGestures(onDragEnd = { current.onDragEnd() }, onDragCancel = { current.onDragEnd() }) { change, amount ->
            change.consume()
            current.onDrag(amount)
          }
        },
    contentAlignment = Alignment.Center,
  ) {
    Box(modifier = Modifier.width(4.dp).height(32.dp).background(inspectorColors.border, CircleShape))
  }
}

/** Settings drop-down of the floating log: style, how many calls, the send-again button, minimize, clear & hide; close at the top. */
@Composable
private fun FloatingSettings(
  state: KtorInspectorFloating,
  rows: Int,
  totalCount: Int,
  resendOn: Boolean,
  onChange: ((KtorInspectorFloating) -> KtorInspectorFloating) -> Unit,
  onDockToggle: () -> Unit,
  onClear: () -> Unit,
  onHide: () -> Unit,
  onDone: () -> Unit,
) {
  val colors = inspectorColors
  var confirmingClear by remember { mutableStateOf(false) }
  LaunchedEffect(totalCount) {
    if (totalCount == 0) confirmingClear = false
  }
  FloatingCard {
    // As wide as its widest row, so the title row can push Close to the end.
    Column(modifier = Modifier.width(IntrinsicSize.Max).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        NText("Settings", size = inspectorType.title, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
        NIconButton(KtorInspectorIcons.Close, "Close settings", onDone, tint = colors.textSubtle)
      }
      SettingRow("Show as") {
        STYLE_LABELS.forEach { (style, label) ->
          Choice(label, selected = state.style == style) { onChange { it.copy(style = style, expanded = true, docked = false) } }
        }
      }
      if (state.style == KtorInspectorFloatingStyle.Expandable) {
        SettingRow("Rows") { RowsStepper(rows) { count -> onChange { it.copy(rows = count) } } }
      }
      // Only where the app lets calls be sent again.
      if (resendOn) {
        SettingRow("Send again") {
          Choice("Off", selected = !state.sendAgain) { onChange { it.copy(sendAgain = false) } }
          Choice("On", selected = state.sendAgain) { onChange { it.copy(sendAgain = true) } }
        }
      }
      SettingRow("Quick") {
        if (confirmingClear && totalCount > 0) {
          NButton("Cancel", color = colors.textSubtle, height = 48.dp, size = inspectorType.label, padding = COMPACT_PADDING, onClick = {
            confirmingClear =
              false
          })
          NButton(
            "Delete",
            icon = KtorInspectorIcons.Delete,
            color = colors.danger,
            contentColor = colors.onDanger,
            filled = true,
            height = 48.dp,
            size = inspectorType.label,
            padding = COMPACT_PADDING,
            onClick = {
              confirmingClear = false
              onClear()
              onDone()
            },
          )
        } else {
          if (state.style == KtorInspectorFloatingStyle.Expandable || state.docked) {
            NButton(
              if (state.docked) "Show" else "Minimize",
              icon = if (state.docked) KtorInspectorIcons.KeyboardArrowDown else KtorInspectorIcons.Remove,
              height = 48.dp,
              size = inspectorType.label,
              padding = COMPACT_PADDING,
              onClick = onDockToggle,
            )
          }
          NButton(
            "Clear",
            icon = KtorInspectorIcons.Delete,
            color = colors.danger,
            enabled = totalCount > 0,
            height = 48.dp,
            size = inspectorType.label,
            padding = COMPACT_PADDING,
            onClick = { confirmingClear = true },
          )
          NButton(
            "Hide",
            color = colors.textSubtle,
            height = 48.dp,
            size = inspectorType.label,
            padding = COMPACT_PADDING,
            onClick = onHide,
          )
        }
      }
    }
  }
}

@Composable
private fun SettingRow(
  label: String,
  choices: @Composable () -> Unit,
) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    NText(label, size = inspectorType.label, color = inspectorColors.textSubtle, maxLines = 1, modifier = Modifier.width(112.dp))
    choices()
  }
}

@Composable
private fun Choice(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
) {
  NButton(label, filled = selected, height = 48.dp, size = inspectorType.label, padding = COMPACT_PADDING, onClick = onClick)
}
