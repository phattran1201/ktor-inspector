package io.github.phattran1201.ktorinspector.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.HttpLogPending
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.KtorInspectorSendResult
import io.github.phattran1201.ktorinspector.KtorInspectorSupportSender
import io.github.phattran1201.ktorinspector.toCurl
import io.github.phattran1201.ktorinspector.toShareText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val LIST_WEIGHT = 0.36f
private const val DETAIL_WEIGHT = 0.64f
private const val SELECTED_ROW_ALPHA = 0.08f
private const val SELECTION_BORDER_ALPHA = 0.4f
private const val DIAGNOSTIC_TICK_MS = 15_000L
private const val MILLIS_PER_MINUTE = 60_000L
private const val PENDING_TICK_MS = 100L

/**
 * The request log as content only: search, method/error filters, a list of calls and a DevTools-style detail, with
 * multi-select to copy, copy as cURL or share. It opens no window of its own; host it in your screen, dialog or sheet
 * and give it the full size (it is a two-pane layout meant for tablets and landscape).
 *
 * [focusId] opens on that call, with every call listed, e.g. one tapped in [KtorInspectorFloatingOverlay].
 * [onMinimize] adds a "Minimize" button: show [KtorInspectorFloatingOverlay] over the app and close the screen there. The
 * screen itself marks the floating log visible before calling it.
 * With [supportSender], "Send to support" uploads the log (or the selected calls) through it and shows the reference
 * to give support; without one it shares a text file.
 */
@Composable
public fun KtorInspectorScreen(
  inspector: KtorInspector,
  modifier: Modifier = Modifier,
  colors: KtorInspectorColors = KtorInspectorDefaults.colors(),
  typography: KtorInspectorTypography = KtorInspectorTypography(),
  formats: KtorInspectorFormats = remember { KtorInspectorDefaults.formats() },
  share: KtorInspectorShareOptions = remember { KtorInspectorShareOptions() },
  focusId: Long? = null,
  onMinimize: (() -> Unit)? = null,
  supportSender: KtorInspectorSupportSender? = null,
) {
  CompositionLocalProvider(
    LocalKtorInspectorColors provides colors,
    LocalKtorInspectorTypography provides typography,
    LocalKtorInspectorFormats provides formats,
    LocalKtorInspectorShare provides share,
  ) {
    KtorInspectorContent(inspector, modifier, focusId, onMinimize, supportSender)
  }
}

@Composable
private fun KtorInspectorContent(
  inspector: KtorInspector,
  modifier: Modifier,
  focusId: Long?,
  onMinimize: (() -> Unit)?,
  supportSender: KtorInspectorSupportSender?,
) {
  val summaries by inspector.summaries.collectAsState(initial = emptyList())
  val diagnosticUntil by inspector.diagnosticUntil.collectAsState()
  var filter by remember { mutableStateOf(KtorInspectorFilter()) }
  // Opening on a given call skips the Issues view, which could hide it.
  var viewChosen by remember { mutableStateOf(focusId != null) }
  val context = LocalContext.current
  val share = LocalKtorInspectorShare.current
  var selectMode by remember { mutableStateOf(false) }
  var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
  var focusedId by remember { mutableStateOf(focusId) }
  val listState = rememberLazyListState()
  var scrolledToFocus by remember { mutableStateOf(focusId == null) }
  var confirmClear by remember { mutableStateOf(false) }
  var chooseSend by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()

  // Opens on the failures when there are any: that is what someone opening the log is looking for.
  LaunchedEffect(summaries.isNotEmpty()) {
    if (!viewChosen && summaries.isNotEmpty()) {
      filter = filter.copy(errorsOnly = summaries.any { it.isFailure })
      viewChosen = true
    }
  }
  val filtered = remember(summaries, filter) { summaries.filter(filter::matches) }
  val pending by inspector.pending.collectAsState()
  val running = remember(pending, filter) { pending.filter(filter::matches) }
  LaunchedEffect(filtered) {
    val index = filtered.indexOfFirst { it.id == focusId }
    if (!scrolledToFocus && index >= 0) {
      listState.scrollToItem(index + running.size)
      scrolledToFocus = true
    }
  }
  val focused = filtered.firstOrNull { it.id == focusedId } ?: filtered.firstOrNull()
  val loaded by produceState<LoadedDetail?>(null, focused?.id, focused?.hasDetail) {
    val row = focused
    value = row?.let { LoadedDetail(it.id, if (it.hasDetail) inspector.entries(listOf(it.id)).firstOrNull() else null) }
  }

  var upload by remember { mutableStateOf<UploadState?>(null) }
  val sendToSupport = { ids: Collection<Long>? ->
    scope.launch {
      val header = share.header()
      if (supportSender == null) {
        val text = if (ids == null) inspector.supportReport(header) else inspector.entries(ids).toShareText(header)
        context.shareTextFile(text, share)
      } else {
        upload = UploadState(ids, sent = 0, total = 0)
        val result = inspector.sendToSupport(supportSender, ids, header) { sent, total -> upload = UploadState(ids, sent, total) }
        upload = UploadState(ids, result.sent, result.total, result)
      }
    }
    Unit
  }
  val sending = upload?.let { it.result == null } == true

  Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    when {
      confirmClear -> {
        ConfirmClearBar(
          count = summaries.size,
          onCancel = { confirmClear = false },
          onConfirm = {
            confirmClear = false
            selectedIds = emptySet()
            scope.launch { inspector.clear() }
          },
        )
      }

      chooseSend -> {
        val failedIds = summaries.filter { it.isFailure }.map { it.id }
        SendChoiceBar(
          issues = failedIds.size,
          all = summaries.size,
          onIssues = {
            chooseSend = false
            sendToSupport(failedIds)
          },
          onAll = {
            chooseSend = false
            sendToSupport(null)
          },
          onCancel = { chooseSend = false },
        )
      }

      selectMode -> {
        SelectionBar(
          inspector = inspector,
          selectedIds = selectedIds,
          visibleIds = filtered.map { it.id },
          onSelectionChange = { selectedIds = it },
          onSend = { sendToSupport(selectedIds) }.takeIf { supportSender != null && !sending },
          onDone = {
            selectMode = false
            selectedIds = emptySet()
          },
        )
      }

      else -> {
        Toolbar(
          canSelect = filtered.isNotEmpty(),
          canClear = summaries.isNotEmpty(),
          onSelect = { selectMode = true },
          onClear = { confirmClear = true },
          filters = {
            FilterChips(summaries = summaries, filter = filter, onFilter = { filter = it })
            NText(
              (if (filtered.size == summaries.size) "${summaries.size} calls" else "${filtered.size} of ${summaries.size} calls") +
                (if (pending.isEmpty()) "" else " · ${pending.size} running") + " · newest first",
              size = inspectorType.label,
              color = inspectorColors.textSubtle,
              maxLines = 1,
            )
          },
        ) {
          DiagnosticButton(
            until = diagnosticUntil,
            now = inspector::now,
            onStart = { scope.launch { inspector.startDiagnostic() } },
            onStop = { scope.launch { inspector.stopDiagnostic() } },
          )
          NButton(
            "Send to support",
            icon = KtorInspectorIcons.SupportAgent,
            filled = true,
            enabled = summaries.isNotEmpty() && !sending,
            onClick = { chooseSend = true },
          )
          onMinimize?.let { minimize ->
            NButton(
              "Minimize",
              icon = KtorInspectorIcons.PictureInPicture,
              onClick = {
                scope.launch {
                  inspector.updateFloating { it.copy(visible = true, docked = false) }
                  minimize()
                }
              },
            )
          }
        }
      }
    }

    upload?.let { state ->
      UploadBar(
        state = state,
        onRetry = { sendToSupport(state.ids) },
        onShareFile = {
          scope.launch {
            val header = share.header()
            val ids = state.ids
            context.shareTextFile(if (ids == null) inspector.supportReport(header) else inspector.entries(ids).toShareText(header), share)
          }
        },
        onClose = { upload = null },
      )
    }

    KtorInspectorBody(
      inspector = inspector,
      filtered = filtered,
      running = running,
      focused = focused,
      loaded = loaded,
      total = summaries.size,
      listState = listState,
      selectMode = selectMode,
      selectedIds = selectedIds,
      onRowClick = { row ->
        focusedId = row.id
        if (selectMode) selectedIds = selectedIds.toggle(row.id)
      },
      onRowLongClick = { row ->
        focusedId = row.id
        selectMode = true
        selectedIds = selectedIds + row.id
      },
      onResetFilters = { filter = KtorInspectorFilter() }.takeIf { filter.isActive },
      search = {
        SearchField(
          value = filter.query,
          onValueChange = { filter = filter.copy(query = it) },
          placeholder = "Filter by URL, method or status code",
          modifier = Modifier.fillMaxWidth(),
        )
      },
      modifier = Modifier.fillMaxWidth().weight(1f),
    )
  }
}

/** The view and method filters with the call count, scrolling sideways when narrow, then the actions. */
@Composable
private fun Toolbar(
  canSelect: Boolean,
  canClear: Boolean,
  onSelect: () -> Unit,
  onClear: () -> Unit,
  filters: @Composable () -> Unit,
  trailing: @Composable () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
      modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      filters()
    }
    NButton("Select", icon = KtorInspectorIcons.Checklist, enabled = canSelect, onClick = onSelect)
    NButton("Clear", icon = KtorInspectorIcons.Delete, color = inspectorColors.danger, enabled = canClear, onClick = onClear)
    trailing()
  }
}

/** An upload to support: [ids] null for the whole log; [result] null while it is still sending. */
private data class UploadState(
  val ids: Collection<Long>?,
  val sent: Int,
  val total: Int,
  val result: KtorInspectorSendResult? = null,
)

/** Progress of an upload, then its reference to give support, or what was not sent with a retry. */
@Composable
private fun UploadBar(
  state: UploadState,
  onRetry: () -> Unit,
  onShareFile: () -> Unit,
  onClose: () -> Unit,
) {
  val colors = inspectorColors
  val context = LocalContext.current
  val result = state.result
  val failed = result != null && !result.complete
  ActionBar(tint = if (failed) colors.danger else colors.accent) {
    when {
      result == null -> CircularProgressIndicator(color = colors.accent, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
      failed -> NIcon(KtorInspectorIcons.ErrorOutline, tint = colors.danger)
      else -> NIcon(KtorInspectorIcons.Check, tint = colors.success)
    }
    Column(modifier = Modifier.weight(1f)) {
      val what = if (state.ids == null) "the whole log" else "${state.ids.size} calls"
      NText(
        when {
          result == null && state.total == 0 -> "Preparing $what…"
          result == null -> "Sending $what to support… ${state.sent} of ${state.total}"
          failed -> "Sent ${result.sent} of ${result.total} parts — the rest did not go through"
          else -> "Sent to support · reference ${result.reportId}"
        },
        size = inspectorType.title,
        weight = FontWeight.Bold,
      )
      NText(
        when {
          result == null -> "Keep this screen open until it finishes."
          failed -> "Check the connection and try again, or share the log as a file."
          else -> "Give support this reference so they can find it."
        },
        size = inspectorType.label,
        color = colors.textSubtle,
      )
    }
    if (result != null && result.complete) {
      NButton("Copy reference", icon = KtorInspectorIcons.ContentCopy, onClick = { context.copyText("Support reference", result.reportId) })
    }
    if (failed) {
      NButton("Share file", icon = KtorInspectorIcons.Share, color = colors.textSubtle, onClick = onShareFile)
      NButton("Try again", icon = KtorInspectorIcons.Refresh, color = colors.danger, contentColor = colors.onDanger, filled = true, onClick = onRetry)
    }
    if (result != null) NIconButton(KtorInspectorIcons.Close, "Close", onClose, tint = colors.textSubtle)
  }
}

/** A full call, or null when only its timeline row was kept. */
private data class LoadedDetail(
  val id: Long,
  val entry: HttpLogEntry?,
)

/** Off: one tap keeps every call for 30 minutes. On: shows the minutes left; a tap ends it early. */
@Composable
private fun DiagnosticButton(
  until: Long?,
  now: () -> Long,
  onStart: () -> Unit,
  onStop: () -> Unit,
) {
  var left by remember(until) { mutableLongStateOf(until?.let { it - now() } ?: 0L) }
  // Ticks only while the screen shows a running countdown.
  LaunchedEffect(until) {
    while (until != null && left > 0) {
      delay(DIAGNOSTIC_TICK_MS)
      left = until - now()
    }
  }
  if (left > 0) {
    val minutes = (left + MILLIS_PER_MINUTE - 1) / MILLIS_PER_MINUTE
    NButton(
      "Diagnostic · $minutes min",
      icon = KtorInspectorIcons.Timer,
      filled = true,
      color = inspectorColors.warning,
      contentColor = inspectorColors.onAccent,
      onClick = onStop,
    )
  } else {
    NButton("Diagnostic", icon = KtorInspectorIcons.Troubleshoot, color = inspectorColors.warning, onClick = onStart)
  }
}

/** Clearing is confirmed in place: the log opens no dialog of its own. */
@Composable
private fun ConfirmClearBar(
  count: Int,
  onCancel: () -> Unit,
  onConfirm: () -> Unit,
) {
  val colors = inspectorColors
  ActionBar(tint = colors.danger) {
    NIcon(KtorInspectorIcons.Delete, tint = colors.danger)
    Column(modifier = Modifier.weight(1f)) {
      NText("Delete all $count saved calls?", size = inspectorType.title, weight = FontWeight.Bold)
      NText("They are removed from this device and cannot be shared afterwards.", size = inspectorType.label, color = colors.textSubtle)
    }
    NButton("Cancel", color = colors.textSubtle, onClick = onCancel)
    NButton("Delete", icon = KtorInspectorIcons.Delete, color = colors.danger, contentColor = colors.onDanger, filled = true, onClick = onConfirm)
  }
}

/** Send to support asks first: the failed calls only, or the whole log. Selected calls go without asking. */
@Composable
private fun SendChoiceBar(
  issues: Int,
  all: Int,
  onIssues: () -> Unit,
  onAll: () -> Unit,
  onCancel: () -> Unit,
) {
  val colors = inspectorColors
  ActionBar(tint = colors.accent) {
    NIcon(KtorInspectorIcons.SupportAgent, tint = colors.accent)
    Column(modifier = Modifier.weight(1f)) {
      NText("Send to support", size = inspectorType.title, weight = FontWeight.Bold)
      NText("Only the failed calls, or every call with the whole timeline? To send some calls, use Select.", size = inspectorType.label, color = colors.textSubtle)
    }
    NButton("Cancel", color = colors.textSubtle, onClick = onCancel)
    NButton(
      "Issues only · $issues",
      icon = KtorInspectorIcons.ErrorOutline,
      color = colors.danger,
      contentColor = colors.onDanger,
      filled = true,
      enabled = issues > 0,
      onClick = onIssues,
    )
    NButton("All calls · $all", icon = KtorInspectorIcons.SupportAgent, filled = true, onClick = onAll)
  }
}

@Composable
private fun ActionBar(
  tint: Color,
  content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = tint.copy(alpha = SELECTED_ROW_ALPHA),
    border = BorderStroke(1.dp, tint.copy(alpha = SELECTION_BORDER_ALPHA)),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      content = content,
    )
  }
}

@Composable
private fun KtorInspectorBody(
  inspector: KtorInspector,
  filtered: List<HttpLogSummary>,
  running: List<HttpLogPending>,
  focused: HttpLogSummary?,
  loaded: LoadedDetail?,
  total: Int,
  listState: LazyListState,
  selectMode: Boolean,
  selectedIds: Set<Long>,
  onRowClick: (HttpLogSummary) -> Unit,
  onRowLongClick: (HttpLogSummary) -> Unit,
  onResetFilters: (() -> Unit)?,
  search: @Composable () -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    // The search stays above the list even when nothing matches, so it can be changed back.
    Column(modifier = Modifier.weight(LIST_WEIGHT).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      search()
      if (focused == null && running.isEmpty()) return@Column
      // Marked only where the app lets calls be sent again; elsewhere every row would carry it.
      val resendOn = inspector.canResend()
      val sendAgain = rememberSendAgain(inspector)
      LazyColumn(modifier = Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(running, key = { "pending-${it.key}" }, contentType = { "pending" }) { call -> PendingRow(call, inspector::now) }
        items(filtered, key = { it.id }) { row ->
          KtorInspectorRow(
            row = row,
            justFinished = rememberJustFinished(row.id, row.startedAtMillis + row.durationMillis, inspector::now),
            focused = row.id == focused?.id,
            noResend = row.cannotResend.takeIf { resendOn },
            again = if (resendOn) sendAgain.forRow(row, available = !selectMode) else null,
            selectMode = selectMode,
            checked = row.id in selectedIds,
            onClick = { onRowClick(row) },
            onLongClick = { onRowLongClick(row) },
          )
        }
      }
    }
    Box(modifier = Modifier.weight(DETAIL_WEIGHT).fillMaxHeight(), contentAlignment = Alignment.Center) {
      if (focused == null) {
        EmptyState(hasAny = total > 0, onResetFilters = onResetFilters)
        return@Box
      }
      val detail = loaded?.takeIf { it.id == focused.id }
      if (detail == null) {
        CircularProgressIndicator(color = inspectorColors.accent, modifier = Modifier.size(56.dp))
      } else {
        KtorInspectorDetail(inspector = inspector, summary = focused, entry = detail.entry, modifier = Modifier.fillMaxSize())
      }
    }
  }
}

@Composable
private fun EmptyState(
  hasAny: Boolean,
  onResetFilters: (() -> Unit)?,
) {
  val colors = inspectorColors
  Column(
    modifier = Modifier.fillMaxSize(),
    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NIcon(if (hasAny) KtorInspectorIcons.FilterList else KtorInspectorIcons.CloudOff, tint = colors.textSubtle, size = 64.dp)
    NText(if (hasAny) "No calls match these filters" else "No server calls yet", size = inspectorType.title, weight = FontWeight.Bold)
    NText(
      if (hasAny) "Try another method, status or search term." else "Calls appear here as soon as the app talks to the server.",
      color = colors.textSubtle,
    )
    if (hasAny && onResetFilters != null) {
      NButton("Reset filters", icon = KtorInspectorIcons.Refresh, onClick = onResetFilters)
    }
  }
}

/** Search text, one method and "errors only", combined with AND. */
internal data class KtorInspectorFilter(
  val query: String = "",
  val method: String? = null,
  val errorsOnly: Boolean = false,
) {
  val isActive: Boolean get() = this != KtorInspectorFilter()

  /** A running call has no status yet, so the Issues view leaves it out. */
  fun matches(call: HttpLogPending): Boolean =
    !errorsOnly &&
      (method == null || call.method.equals(method, ignoreCase = true)) &&
      (query.isBlank() || "${call.method} ${call.url}".contains(query.trim(), ignoreCase = true))

  fun matches(row: HttpLogSummary): Boolean {
    val needle = query.trim()
    return (method == null || row.method.equals(method, ignoreCase = true)) &&
      (!errorsOnly || row.isFailure) &&
      (needle.isEmpty() || "${row.method} ${row.url} ${row.status ?: "ERR"}".contains(needle, ignoreCase = true))
  }
}

private fun Set<Long>.toggle(id: Long): Set<Long> = if (id in this) this - id else this + id

@Composable
private fun FilterChips(
  summaries: List<HttpLogSummary>,
  filter: KtorInspectorFilter,
  onFilter: (KtorInspectorFilter) -> Unit,
) {
  val counts = remember(summaries) { summaries.groupingBy { it.method.uppercase() }.eachCount() }
  val errorCount = remember(summaries) { summaries.count { it.isFailure } }
  SegmentedTabs {
    HttpFilterChip(
      label = "Issues",
      selected = filter.errorsOnly,
      count = errorCount,
      color = inspectorColors.danger,
      onColor = inspectorColors.onDanger,
      segment = true,
      onClick = { onFilter(filter.copy(errorsOnly = true)) },
    )
    TabDivider()
    HttpFilterChip(
      label = "All calls",
      selected = !filter.errorsOnly,
      count = summaries.size,
      segment = true,
      onClick = { onFilter(filter.copy(errorsOnly = false)) },
    )
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    HTTP_METHODS.forEach { item ->
      HttpFilterChip(
        label = item,
        selected = filter.method == item,
        count = counts[item] ?: 0,
        color = methodColor(item),
        onClick = { onFilter(filter.copy(method = item.takeUnless { filter.method == it })) },
      )
    }
  }
}

/** A call still waiting for its answer: a spinner where the status goes and the milliseconds it has taken so far. */
@Composable
private fun PendingRow(
  call: HttpLogPending,
  now: () -> Long,
) {
  val colors = inspectorColors
  val elapsed by produceState(now() - call.startedAtMillis, call.key) {
    while (true) {
      delay(PENDING_TICK_MS)
      value = now() - call.startedAtMillis
    }
  }
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(10.dp),
    color = colors.pendingTint,
    border = BorderStroke(1.dp, colors.pendingBorder),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(start = 15.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        HttpTag(call.method, methodColor(call.method))
        NText(call.url.pathOnly(), weight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MillisText(elapsed, inspectorType.label)
        NText(
          "· ${LocalKtorInspectorFormats.current.time(call.startedAtMillis)} · ${call.url.hostOnly()}",
          size = inspectorType.label,
          color = colors.textSubtle,
          maxLines = 1,
          modifier = Modifier.weight(1f),
        )
        StatusTag(null, colors.warning)
      }
    }
  }
}

@Composable
private fun KtorInspectorRow(
  row: HttpLogSummary,
  justFinished: Float,
  focused: Boolean,
  noResend: String?,
  again: SendAgain?,
  selectMode: Boolean,
  checked: Boolean,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val colors = inspectorColors
  val highlighted = focused || (selectMode && checked)
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(10.dp),
    color = if (highlighted) colors.accent.copy(alpha = SELECTED_ROW_ALPHA) else colors.withFinishedTint(colors.surface, justFinished, row.isFailure),
    border = BorderStroke(if (focused) 2.dp else 1.dp, if (focused) colors.accent else colors.border.copy(alpha = SUBTLE_BORDER_ALPHA)),
  ) {
    Row(
      modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick).height(IntrinsicSize.Min),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // A failed call is marked by a stripe and red path as well as its status text, never by colour alone.
      Box(modifier = Modifier.width(5.dp).fillMaxHeight().background(if (row.isFailure) statusColor(row.status) else Color.Transparent))
      Row(
        modifier = Modifier.weight(1f).heightIn(min = 80.dp).padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (selectMode) NCheckbox(ToggleableState(checked), onClick)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HttpTag(row.method, methodColor(row.method))
            NText(
              row.url.pathOnly(),
              weight = FontWeight.SemiBold,
              color = if (row.isFailure) colors.danger else colors.text,
              maxLines = 1,
              modifier = Modifier.weight(1f),
            )
          }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MillisText(row.durationMillis, inspectorType.label)
            NText(
              "· ${LocalKtorInspectorFormats.current.time(row.startedAtMillis)} ·",
              size = inspectorType.label,
              color = colors.textSubtle,
              maxLines = 1,
            )
            NText(
              row.problem ?: if (row.hasDetail) row.url.hostOnly() else "${row.url.hostOnly()} · summary only",
              size = inspectorType.label,
              color = if (row.problem != null) colors.danger else colors.textSubtle,
              weight = if (row.problem != null) FontWeight.SemiBold else null,
              maxLines = 1,
              modifier = Modifier.weight(1f),
            )
            if (noResend != null) HttpTag("NO RESEND", colors.textSubtle, minWidth = false)
            if (again?.available == true || again?.sending == true) SendAgainSlot(again)
            // Last on every row, so the statuses line up whether or not the row has ↻.
            StatusTag(row.status?.toString() ?: "ERR", statusColor(row.status))
          }
          if (again?.confirming == true) SendAgainConfirm(row.method, again)
        }
      }
    }
  }
}

@Composable
private fun SelectionBar(
  inspector: KtorInspector,
  selectedIds: Set<Long>,
  visibleIds: List<Long>,
  onSelectionChange: (Set<Long>) -> Unit,
  onSend: (() -> Unit)?,
  onDone: () -> Unit,
) {
  val context = LocalContext.current
  val share = LocalKtorInspectorShare.current
  val colors = inspectorColors
  val scope = rememberCoroutineScope()
  var feedback by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(feedback) {
    if (feedback != null) {
      delay(COPY_FEEDBACK_MS)
      feedback = null
    }
  }
  val allVisible = visibleIds.isNotEmpty() && selectedIds.containsAll(visibleIds)
  val hasSelection = selectedIds.isNotEmpty()

  fun withSelected(action: (List<HttpLogEntry>) -> Unit) {
    scope.launch { action(inspector.entries(selectedIds)) }
  }

  fun copy(
    text: String,
    done: String,
  ) {
    feedback = if (context.copyText(share.title, text)) done else TOO_LARGE
  }

  ActionBar(tint = colors.accent) {
    NCheckbox(
      state =
        when {
          allVisible -> ToggleableState.On
          hasSelection -> ToggleableState.Indeterminate
          else -> ToggleableState.Off
        },
      onClick = { onSelectionChange(if (allVisible) selectedIds - visibleIds.toSet() else selectedIds + visibleIds) },
    )
    Column(modifier = Modifier.weight(1f)) {
      NText("${selectedIds.size} selected", size = inspectorType.title, weight = FontWeight.Bold)
      NText(
        feedback ?: if (allVisible) "Tap the box to deselect all" else "Tap the box to select all ${visibleIds.size} shown",
        size = inspectorType.label,
        color = if (feedback == TOO_LARGE) colors.danger else colors.textSubtle,
      )
    }
    NButton("Copy cURL", icon = KtorInspectorIcons.Terminal, enabled = hasSelection, onClick = {
      withSelected { copy(it.toCurl(), "cURL copied") }
    })
    NButton("Copy", icon = KtorInspectorIcons.ContentCopy, enabled = hasSelection, onClick = {
      withSelected { copy(it.toShareText(), "Copied") }
    })
    NButton("Share", icon = KtorInspectorIcons.Share, enabled = hasSelection, onClick = {
      withSelected { context.shareTextFile(it.toShareText(share.header()), share) }
    })
    onSend?.let { send -> NButton("Send to support", icon = KtorInspectorIcons.SupportAgent, filled = true, enabled = hasSelection, onClick = send) }
    NButton("Done", filled = onSend == null, onClick = onDone)
  }
}

private const val TOO_LARGE = "Too large to copy — use Share"
