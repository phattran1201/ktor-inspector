package io.github.phattran1201.ktorinspector.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import io.github.phattran1201.ktorinspector.HttpLogEntry
import io.github.phattran1201.ktorinspector.HttpLogSummary
import io.github.phattran1201.ktorinspector.KtorInspector
import io.github.phattran1201.ktorinspector.internal.readableBody
import io.github.phattran1201.ktorinspector.isBodyPlaceholder
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

internal const val COPY_FEEDBACK_MS = 2500L
private const val HEADER_NAME_WIDTH_DP = 280
private const val JSON_INDENT_DP = 22

private enum class DetailTab(
  val title: String,
) {
  Summary("Summary"),
  Headers("Headers"),
  Payload("Payload"),
  Response("Response"),
}

/** Text that is not JSON shows as rows of at most this many chars, so one huge line never lays out at once. */
private const val RAW_ROW_CHARS = 2_000
private const val SEARCH_DEBOUNCE_MS = 250L
private const val SEARCH_MARK_ALPHA = 0.3f
private const val NOTICE_TINT_ALPHA = 0.08f

// Rows kept above a match when jumping to it, so it is not stuck to the top edge.
private const val SCROLL_CONTEXT_ROWS = 3
internal val READ_ONLY_METHODS = setOf("GET", "HEAD", "OPTIONS")

/**
 * One call: Summary (the problem in words), then DevTools-style tabs when its request was kept. A response that was
 * not kept can be fetched again once from the Response tab.
 */
@Composable
internal fun KtorInspectorDetail(
  inspector: KtorInspector,
  summary: HttpLogSummary,
  entry: HttpLogEntry?,
  modifier: Modifier = Modifier,
) {
  val tabs =
    remember(summary.id, entry != null) {
      when {
        entry == null -> listOf(DetailTab.Summary)
        entry.requestBody == null -> DetailTab.entries - DetailTab.Payload
        else -> DetailTab.entries
      }
    }
  val start = if (summary.isFailure || entry == null) DetailTab.Summary else DetailTab.Response
  var tab by rememberSaveable(summary.id) { mutableStateOf(start) }
  val current = tab.takeIf { it in tabs } ?: tabs.first()
  // Held here so switching tabs keeps the fresh response.
  var resent by remember(summary.id) { mutableStateOf<HttpLogEntry?>(null) }
  val colors = inspectorColors

  Column(modifier = modifier) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      tabs.forEach { item -> DetailTabButton(item.title, selected = item == current) { tab = item } }
      Spacer(Modifier.weight(1f))
      CurlActions(entry ?: summary.toRequestOnly(), Modifier.padding(bottom = 4.dp))
    }
    Surface(
      modifier = Modifier.fillMaxSize(),
      shape = RoundedCornerShape(topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 12.dp),
      color = colors.surface,
      border = BorderStroke(1.dp, colors.border.copy(alpha = SUBTLE_BORDER_ALPHA)),
    ) {
      val fresh = resent
      when {
        current == DetailTab.Summary || entry == null -> SummaryTab(summary, kept = entry != null)
        current == DetailTab.Headers -> HeadersTab(entry)
        current == DetailTab.Payload -> BodyTab(entry.requestBody, emptyText = "This request has no payload.")
        fresh != null -> ResentResponse(fresh)
        !entry.responseKept -> ResendPanel(inspector, entry, onResent = { resent = it })
        else -> BodyTab(entry.responseBody, emptyText = entry.error ?: "No response body.", isError = entry.error != null)
      }
    }
  }
}

/** The call in words: what went wrong and when. */
@Composable
private fun SummaryTab(
  summary: HttpLogSummary,
  kept: Boolean,
) {
  val colors = inspectorColors
  val type = inspectorType
  val formats = LocalKtorInspectorFormats.current
  Column(
    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    if (summary.isFailure) {
      NoticeCard(
        icon = KtorInspectorIcons.ErrorOutline,
        tint = colors.danger,
        title = summary.problem ?: summary.error ?: "Request failed",
        caption = "${summary.status?.let { "Status $it" } ?: "No response"} · ${summary.method} ${summary.url.pathOnly()}",
      )
    }
    SelectionContainer {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
          "URL" to summary.url,
          "Status" to (summary.status?.toString() ?: "Failed"),
          "Started" to formats.dateTime(summary.startedAtMillis),
          "Duration" to "${summary.durationMillis} ms",
        ).forEach { (name, value) ->
          Row {
            NText(name, size = type.label, weight = FontWeight.SemiBold, color = colors.purple, modifier = Modifier.width(140.dp))
            NText(value, size = type.label, mono = true, color = colors.text, modifier = Modifier.weight(1f))
          }
        }
      }
    }
    if (!kept) {
      NoticeCard(
        icon = KtorInspectorIcons.Info,
        tint = colors.info,
        title = "Headers and bodies are no longer kept for this call",
        caption = "The oldest details go first once the log reaches its size limit. Copy cURL still has the method and URL.",
      )
    }
  }
}

/** Successful calls keep only their request; this sends it once more to show what the server answers now. */
@Composable
private fun ResendPanel(
  inspector: KtorInspector,
  entry: HttpLogEntry,
  onResent: (HttpLogEntry) -> Unit,
) {
  val colors = inspectorColors
  val scope = rememberCoroutineScope()
  val allowed = remember(entry) { inspector.canResend() }
  val blocker = remember(entry) { inspector.resendBlocker(entry) }
  // Anything but a read can change data on the server, so it asks first.
  val changesData = entry.method.uppercase() !in READ_ONLY_METHODS
  var confirming by remember(entry.id) { mutableStateOf(false) }
  var sending by remember(entry.id) { mutableStateOf(false) }
  val send = {
    sending = true
    scope.launch { onResent(inspector.resend(entry)) }
    Unit
  }
  Column(
    modifier = Modifier.fillMaxSize().padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NIcon(KtorInspectorIcons.Info, tint = colors.info, size = 48.dp)
    NText("The response was not kept", size = inspectorType.title, weight = FontWeight.Bold, color = colors.text)
    NText(
      if (allowed) {
        "Successful calls keep only their request. Send it once more to see what the server answers now."
      } else {
        "Successful calls keep only their request. Turn on Diagnostic and repeat the action to keep responses."
      },
      color = colors.textSubtle,
    )
    when {
      !allowed -> Unit
      blocker != null -> NText("Can't send it again: $blocker", color = colors.warning)
      sending -> CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(48.dp))
      confirming -> {
        NText(
          "This sends the ${entry.method} again. It can change data on the server, for example create something twice.",
          color = colors.warning,
          weight = FontWeight.SemiBold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          NButton("Cancel", onClick = { confirming = false }, color = colors.textSubtle)
          NButton(
            "Send ${entry.method} again",
            icon = KtorInspectorIcons.Refresh,
            filled = true,
            color = colors.warning,
            contentColor = colors.onAccent,
            onClick = send,
          )
        }
      }
      else ->
        NButton("Show response", icon = KtorInspectorIcons.Refresh, filled = true, onClick = { if (changesData) confirming = true else send() })
    }
  }
}

/** A response fetched by resending, labelled so nobody takes it for the original. */
@Composable
private fun ResentResponse(fresh: HttpLogEntry) {
  val colors = inspectorColors
  Column(modifier = Modifier.fillMaxSize()) {
    NText(
      "Fresh response, sent again at ${LocalKtorInspectorFormats.current.time(fresh.startedAtMillis)} · ${fresh.statusLabel} · " +
        "${fresh.durationMillis} ms. It is not the original response.",
      size = inspectorType.label,
      color = colors.info,
      modifier =
        Modifier
          .fillMaxWidth()
          .background(colors.info.copy(alpha = NOTICE_TINT_ALPHA))
          .padding(horizontal = 16.dp, vertical = 10.dp),
    )
    Box(modifier = Modifier.weight(1f)) {
      BodyTab(fresh.responseBody, emptyText = fresh.error ?: "No response body.", isError = fresh.error != null)
    }
  }
}

/** What a row alone can replay: the method and URL. */
private fun HttpLogSummary.toRequestOnly() =
  HttpLogEntry(id, startedAtMillis, durationMillis, method, url, requestHeaders = emptyList(), requestBody = null, responseKept = false)

@Composable
private fun NoticeCard(
  @DrawableRes icon: Int,
  tint: Color,
  title: String,
  caption: String,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = tint.copy(alpha = NOTICE_TINT_ALPHA),
    border = BorderStroke(1.dp, tint.copy(alpha = SUBTLE_BORDER_ALPHA)),
  ) {
    Row(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      NIcon(icon, tint = tint, size = 32.dp)
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SelectionContainer { NText(title, size = inspectorType.title, weight = FontWeight.Bold, color = inspectorColors.text) }
        NText(caption, size = inspectorType.label, color = inspectorColors.textSubtle)
      }
    }
  }
}

@Composable
private fun DetailTabButton(
  title: String,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val colors = inspectorColors
  val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
  Box(
    modifier =
      Modifier
        .heightIn(min = 48.dp)
        .clip(shape)
        .background(if (selected) colors.surface else colors.surfaceVariant)
        .border(1.dp, colors.border.copy(alpha = SUBTLE_BORDER_ALPHA), shape)
        .clickable(onClick = onClick)
        .padding(horizontal = 20.dp),
    contentAlignment = Alignment.Center,
  ) {
    NText(
      title,
      color = if (selected) colors.text else colors.textSubtle,
      weight = if (selected) FontWeight.Bold else FontWeight.Medium,
      maxLines = 1,
    )
  }
}

@Composable
private fun CurlActions(
  entry: HttpLogEntry,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val share = LocalKtorInspectorShare.current
  var copied by remember(entry.id) { mutableStateOf(false) }
  LaunchedEffect(copied) {
    if (copied) {
      delay(COPY_FEEDBACK_MS)
      copied = false
    }
  }
  Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    CopyButton("Copy cURL", KtorInspectorIcons.Terminal, done = copied, height = 44.dp) {
      copied = context.copyText(share.title, entry.toCurl())
    }
    NButton(text = "Share cURL", icon = KtorInspectorIcons.Share, height = 44.dp, onClick = { context.shareText(entry.toCurl(), share) })
  }
}

/** Turns green with a check for a moment after it copied, so the tap is confirmed without a toast. */
@Composable
private fun CopyButton(
  label: String,
  @DrawableRes icon: Int,
  done: Boolean,
  height: Dp = 44.dp,
  failed: Boolean = false,
  size: TextUnit = inspectorType.body,
  onClick: () -> Unit,
) {
  val colors = inspectorColors
  NButton(
    text =
      when {
        done -> "Copied!"
        failed -> "Too large · shared as file"
        else -> label
      },
    icon = if (done) KtorInspectorIcons.Check else icon,
    filled = done || failed,
    color =
      when {
        done -> colors.success
        failed -> colors.danger
        else -> colors.accent
      },
    contentColor =
      when {
        done -> colors.onSuccess
        failed -> colors.onDanger
        else -> colors.accent
      },
    height = height,
    size = size,
    onClick = onClick,
  )
}

@Composable
private fun HeadersTab(entry: HttpLogEntry) {
  val general =
    listOfNotNull(
      "Request URL" to entry.url,
      "Request Method" to entry.method,
      "Status Code" to (entry.status?.let { entry.statusLabel } ?: "Failed"),
      "Started" to "${LocalKtorInspectorFormats.current.dateTime(entry.startedAtMillis)}  (${entry.startedAtIso()})",
      "Duration" to "${entry.durationMillis} ms",
      entry.error?.let { "Error" to it },
    )
  Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
    HeaderSection("General", general, valueColors = mapOf("Status Code" to statusColor(entry.status), "Error" to inspectorColors.danger))
    HeaderSection("Response Headers", entry.responseHeaders)
    HeaderSection("Request Headers", entry.requestHeaders)
  }
}

@Composable
private fun HeaderSection(
  title: String,
  rows: List<Pair<String, String>>,
  valueColors: Map<String, Color> = emptyMap(),
) {
  val colors = inspectorColors
  val type = inspectorType
  var open by rememberSaveable(title) { mutableStateOf(true) }
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = 44.dp)
        .clickable { open = !open }
        .background(colors.surfaceVariant.copy(alpha = 0.5f))
        .padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    NIcon(
      if (open) KtorInspectorIcons.KeyboardArrowDown else KtorInspectorIcons.KeyboardArrowRight,
      tint = colors.textSubtle,
      contentDescription = if (open) "Collapse $title" else "Expand $title",
    )
    NText(title, weight = FontWeight.Bold)
    NText("(${rows.size})", size = type.label, color = colors.textSubtle)
  }
  if (!open) return
  if (rows.isEmpty()) {
    NText("None", size = type.label, color = colors.textSubtle, modifier = Modifier.padding(start = 44.dp, top = 8.dp, bottom = 8.dp))
    return
  }
  SelectionContainer {
    Column(modifier = Modifier.padding(start = 44.dp, end = 12.dp, top = 6.dp, bottom = 10.dp)) {
      rows.forEach { (name, value) ->
        Row(modifier = Modifier.padding(vertical = 2.dp)) {
          NText(
            name,
            size = type.label,
            weight = FontWeight.SemiBold,
            color = colors.purple,
            mono = true,
            modifier = Modifier.width(HEADER_NAME_WIDTH_DP.dp),
          )
          NText(value, size = type.label, mono = true, color = valueColors[name] ?: colors.green, modifier = Modifier.weight(1f))
        }
      }
    }
  }
}

/** Parsed off the main thread: a 200k-char body takes a noticeable moment to read. */
private data class BodyView(
  val parsed: ParsedBody,
  val rawRows: List<String>,
  val shortFirstRoot: JsonElement?,
)

private fun bodyView(body: String): BodyView {
  if (isBodyPlaceholder(body)) return BodyView(ParsedBody(null, note = null), listOf(body), null)
  val parsed = parseBody(body)
  val rows = if (parsed.root != null) emptyList() else body.lines().flatMap { line -> line.chunked(RAW_ROW_CHARS).ifEmpty { listOf("") } }
  return BodyView(parsed, rows, parsed.root?.let(::shortFieldsFirst))
}

@Composable
private fun BodyTab(
  body: String?,
  emptyText: String,
  isError: Boolean = false,
) {
  if (body.isNullOrBlank()) {
    BodyEmpty(emptyText, isError)
    return
  }
  val context = LocalContext.current
  val share = LocalKtorInspectorShare.current
  val view by produceState<BodyView?>(null, body) { value = withContext(Dispatchers.Default) { bodyView(body) } }
  var shortFirst by rememberSaveable { mutableStateOf(true) }
  val root = if (shortFirst) view?.shortFirstRoot else view?.parsed?.root
  // Keyed on the body, not the order: paths are keys, so folds survive switching the order.
  val overrides = remember(view) { mutableStateMapOf<String, Boolean>() }
  var allOpen by remember(view) { mutableStateOf<Boolean?>(null) }
  // True once copied; false when too large for the clipboard, so it was shared as a file instead.
  var copyResult by remember(body) { mutableStateOf<Boolean?>(null) }
  val listState = remember(body) { LazyListState() }
  var searching by remember(body) { mutableStateOf(false) }
  var query by remember(body) { mutableStateOf("") }
  val needle by produceState("", query) {
    if (query.isNotBlank()) delay(SEARCH_DEBOUNCE_MS)
    value = query.trim()
  }
  val search by produceState<BodySearch?>(null, view, root, needle) {
    val current = view
    value =
      when {
        current == null || needle.isEmpty() -> null
        root != null -> withContext(Dispatchers.Default) { BodySearch.Json(searchJson(root, needle)) }
        else ->
          withContext(Dispatchers.Default) {
            BodySearch.Raw(current.rawRows.indices.filter { current.rawRows[it].contains(needle, ignoreCase = true) })
          }
      }
  }
  var currentMatch by remember(search) { mutableIntStateOf(0) }
  LaunchedEffect(copyResult) {
    if (copyResult != null) {
      delay(COPY_FEEDBACK_MS)
      copyResult = null
    }
  }
  // A new search opens the path to every match; the user's earlier folds would hide them.
  LaunchedEffect(search) { if (search is BodySearch.Json) overrides.clear() }

  Column(modifier = Modifier.fillMaxSize()) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        NText(
          "${if (root != null) "JSON" else "Text"} · ${"%,d".format(body.length)} chars",
          size = inspectorType.label,
          color = inspectorColors.textSubtle,
          maxLines = 1,
        )
        view?.parsed?.note?.let { note ->
          NText(
            note.replaceFirstChar(Char::uppercaseChar),
            size = inspectorType.label,
            weight = FontWeight.SemiBold,
            color = inspectorColors.orange,
            maxLines = 1,
          )
        }
      }
      NButton(
        "Search",
        icon = KtorInspectorIcons.Search,
        filled = searching,
        height = 44.dp,
        size = inspectorType.label,
        onClick = {
          searching = !searching
          if (!searching) query = ""
        },
      )
      if (root != null) {
        // On: plain values before nested objects and arrays, so the readable fields come first. Off: the order sent.
        NButton(
          "Simple fields first",
          icon = KtorInspectorIcons.SwapVert,
          filled = shortFirst,
          height = 44.dp,
          size = inspectorType.label,
          onClick = { shortFirst = !shortFirst },
        )
        NButton("Expand all", icon = KtorInspectorIcons.UnfoldMore, height = 44.dp, size = inspectorType.label, onClick = {
          overrides.clear()
          allOpen = true
        })
        NButton("Collapse all", icon = KtorInspectorIcons.UnfoldLess, height = 44.dp, size = inspectorType.label, onClick = {
          overrides.clear()
          allOpen = false
        })
      }
      CopyButton("Copy body", KtorInspectorIcons.ContentCopy, done = copyResult == true, failed = copyResult == false, size = inspectorType.label) {
        val text = readableBody(body)
        copyResult = context.copyText(share.title, text)
        if (copyResult == false) context.shareText(text, share)
      }
    }
    if (searching) {
      BodySearchBar(
        query = query,
        onQuery = { query = it },
        matchCount = search?.count,
        current = currentMatch,
        onStep = { step -> search?.count?.takeIf { it > 0 }?.let { currentMatch = (currentMatch + step).mod(it) } },
        onClose = {
          searching = false
          query = ""
        },
      )
    }
    HorizontalDivider(color = inspectorColors.border.copy(alpha = SUBTLE_BORDER_ALPHA))
    val current = view
    when {
      current == null -> {
        BodyEmpty("Formatting…", isError = false)
      }

      root != null -> {
        val jsonSearch = (search as? BodySearch.Json)?.result
        val lines by remember(root) {
          derivedStateOf {
            val forced = (search as? BodySearch.Json)?.result?.openPaths.orEmpty()
            flattenJson(root) { path, depth ->
              overrides[path] ?: if (path in forced) true else allOpen ?: (depth < JSON_DEFAULT_OPEN_DEPTH)
            }
          }
        }
        val matchRows = remember(lines, jsonSearch) { jsonSearch?.let { found -> matchingRows(lines, found) }.orEmpty() }
        val currentRow = matchRows.getOrNull(currentMatch)
        LaunchedEffect(currentRow) { currentRow?.let { listState.scrollToItem((it - SCROLL_CONTEXT_ROWS).coerceAtLeast(0)) } }
        ScrollableList(listState) {
          itemsIndexed(lines, key = { index, line -> "$index:${line.path}" }, contentType = { _, line -> line.kind }) { index, line ->
            JsonLineRow(
              line = line,
              showCuts = current.parsed.note != null,
              needle = if (jsonSearch != null) needle else "",
              isCurrent = index == currentRow,
            ) { overrides[line.path] = line.kind != JsonLineKind.Open }
          }
        }
      }

      else -> {
        val rawMatches = (search as? BodySearch.Raw)?.rows.orEmpty()
        val currentRow = rawMatches.getOrNull(currentMatch)
        LaunchedEffect(currentRow) { currentRow?.let { listState.scrollToItem((it - SCROLL_CONTEXT_ROWS).coerceAtLeast(0)) } }
        SelectionContainer {
          ScrollableList(listState) {
            itemsIndexed(current.rawRows) { index, row ->
              RawRow(row, needle = if (rawMatches.isNotEmpty()) needle else "", isCurrent = index == currentRow)
            }
          }
        }
      }
    }
  }
}

/** What a body search found: JSON paths for the tree, or row numbers for plain text. */
private sealed interface BodySearch {
  val count: Int

  data class Json(
    val result: JsonSearch,
  ) : BodySearch {
    override val count: Int get() = result.matches.size
  }

  data class Raw(
    val rows: List<Int>,
  ) : BodySearch {
    override val count: Int get() = rows.size
  }
}

/** Indices in [lines] of the matched rows, in the order of [search]'s matches. */
private fun matchingRows(
  lines: List<JsonLine>,
  search: JsonSearch,
): List<Int> {
  val wanted = search.matches.toHashSet()
  return lines.indices.filter { lines[it].kind != JsonLineKind.Close && lines[it].path in wanted }
}

@Composable
private fun BodySearchBar(
  query: String,
  onQuery: (String) -> Unit,
  matchCount: Int?,
  current: Int,
  onStep: (Int) -> Unit,
  onClose: () -> Unit,
) {
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Row(
    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    SearchField(
      value = query,
      onValueChange = onQuery,
      placeholder = "Find a key or value",
      height = 48.dp,
      modifier = Modifier.weight(1f).focusRequester(focus),
    )
    val label =
      when {
        matchCount == null -> ""
        matchCount == 0 -> "No matches"
        matchCount >= MAX_SEARCH_MATCHES -> "${current + 1} / $MAX_SEARCH_MATCHES+"
        else -> "${current + 1} / $matchCount"
      }
    NText(label, size = inspectorType.label, color = inspectorColors.textSubtle, maxLines = 1)
    val canStep = (matchCount ?: 0) > 1
    NIconButton(KtorInspectorIcons.KeyboardArrowUp, "Previous match", onClick = { onStep(-1) }, enabled = canStep)
    NIconButton(KtorInspectorIcons.KeyboardArrowDown, "Next match", onClick = { onStep(1) }, enabled = canStep)
    NIconButton(KtorInspectorIcons.Close, "Close search", onClick = onClose)
  }
}

/** A body list with a scrollbar on its right edge that can be dragged or tapped to jump. */
@Composable
private fun ScrollableList(
  state: LazyListState,
  content: LazyListScope.() -> Unit,
) {
  Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
      state = state,
      modifier = Modifier.fillMaxSize().padding(start = 8.dp, end = 44.dp, top = 6.dp, bottom = 6.dp),
      content = content,
    )
    NFastScrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp))
  }
}

@Composable
private fun BodyEmpty(
  text: String,
  isError: Boolean,
) {
  val color = if (isError) inspectorColors.danger else inspectorColors.textSubtle
  Column(
    modifier = Modifier.fillMaxSize().padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NIcon(if (isError) KtorInspectorIcons.ErrorOutline else KtorInspectorIcons.Info, tint = color, size = 48.dp)
    NText(text, color = color)
  }
}

@Composable
private fun JsonLineRow(
  line: JsonLine,
  showCuts: Boolean,
  needle: String,
  isCurrent: Boolean,
  onToggle: () -> Unit,
) {
  val colors = inspectorColors
  val foldable = line.kind == JsonLineKind.Open || line.kind == JsonLineKind.Folded
  val valueColor =
    when (line.valueKind) {
      JsonValueKind.Text -> if (showCuts && line.isCutMarker()) colors.orange else colors.green
      JsonValueKind.Number -> colors.blue
      JsonValueKind.Bool -> colors.orange
      JsonValueKind.Null -> colors.textSubtle
      JsonValueKind.Punctuation -> colors.text
    }
  val mark = colors.orange.copy(alpha = SEARCH_MARK_ALPHA)
  val text =
    remember(line, colors, showCuts, needle) {
      buildAnnotatedString {
        line.key?.let { key ->
          appendMarked("\"$key\"", needle, SpanStyle(color = colors.purple), mark)
          withStyle(SpanStyle(color = colors.text)) { append(": ") }
        }
        appendMarked(line.value, needle, SpanStyle(color = valueColor), mark)
        if (line.kind == JsonLineKind.Folded) {
          val unit = if (line.isArray) "item" else "key"
          withStyle(SpanStyle(color = colors.textSubtle)) { append("  ${line.childCount} $unit${if (line.childCount == 1) "" else "s"}") }
        }
        if (line.trailingComma) withStyle(SpanStyle(color = colors.text)) { append(",") }
      }
    }
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .background(if (isCurrent) mark else Color.Transparent)
        .then(if (foldable) Modifier.clickable(onClick = onToggle) else Modifier)
        .heightIn(min = if (foldable) 40.dp else 28.dp)
        .padding(start = (line.depth * JSON_INDENT_DP).dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(modifier = Modifier.size(28.dp), contentAlignment = Alignment.Center) {
      if (foldable) {
        NIcon(
          if (line.kind == JsonLineKind.Open) KtorInspectorIcons.KeyboardArrowDown else KtorInspectorIcons.KeyboardArrowRight,
          tint = colors.textSubtle,
          contentDescription = if (line.kind == JsonLineKind.Open) "Collapse" else "Expand",
        )
      }
    }
    Spacer(Modifier.width(2.dp))
    NText(text, size = inspectorType.label, mono = true)
  }
}

@Composable
private fun RawRow(
  row: String,
  needle: String,
  isCurrent: Boolean,
) {
  val colors = inspectorColors
  val mark = colors.orange.copy(alpha = SEARCH_MARK_ALPHA)
  val text = remember(row, needle, colors) { buildAnnotatedString { appendMarked(row, needle, SpanStyle(color = colors.text), mark) } }
  NText(
    text,
    size = inspectorType.label,
    mono = true,
    modifier = Modifier.fillMaxWidth().background(if (isCurrent) mark else Color.Transparent),
  )
}

/** Appends [text] in [style], with every occurrence of [needle] (any case) on a [mark] background. */
private fun AnnotatedString.Builder.appendMarked(
  text: String,
  needle: String,
  style: SpanStyle,
  mark: Color,
) {
  withStyle(style) {
    if (needle.isEmpty()) {
      append(text)
      return
    }
    var from = 0
    while (true) {
      val at = text.indexOf(needle, from, ignoreCase = true)
      if (at < 0) break
      append(text.substring(from, at))
      withStyle(SpanStyle(background = mark)) { append(text.substring(at, at + needle.length)) }
      from = at + needle.length
    }
    append(text.substring(from))
  }
}

/** The `"… 12 more items"` / `"…[+300 chars]"` text a shortened body puts where it cut. */
private fun JsonLine.isCutMarker(): Boolean = value.startsWith("\"… ") || value.contains("… [+") || key == "…"

private fun HttpLogEntry.startedAtIso(): String = Instant.fromEpochMilliseconds(startedAtMillis).toString()

internal fun String.pathOnly(): String = "/" + substringAfter("://").substringAfter('/')

internal fun String.hostOnly(): String = substringAfter("://").substringBefore('/')
