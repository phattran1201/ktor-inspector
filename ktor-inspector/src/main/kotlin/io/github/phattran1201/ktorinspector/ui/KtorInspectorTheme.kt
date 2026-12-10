package io.github.phattran1201.ktorinspector.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.text.DateFormat

/**
 * Every color the log paints with. Map your design system onto it; [blue]/[green]/[orange]/[purple] tint the HTTP
 * methods (GET/POST/PUT/PATCH) and the JSON syntax (numbers/strings/booleans/keys), DELETE uses [danger].
 */
public data class KtorInspectorColors(
  val surface: Color,
  val surfaceVariant: Color,
  val border: Color,
  val text: Color,
  val textSubtle: Color,
  val accent: Color,
  val onAccent: Color,
  val success: Color,
  val onSuccess: Color,
  val warning: Color,
  val danger: Color,
  val onDanger: Color,
  val info: Color,
  val blue: Color,
  val green: Color,
  val orange: Color,
  val purple: Color,
)

/** Text sizes, largest first; the defaults suit a tablet at arm's length. */
public data class KtorInspectorTypography(
  val fontFamily: FontFamily = FontFamily.Default,
  val title: TextUnit = 20.sp,
  val body: TextUnit = 18.sp,
  val label: TextUnit = 16.sp,
  val caption: TextUnit = 14.sp,
)

/** How call times are shown: [time] in the list, [dateTime] in the detail. */
public class KtorInspectorFormats(
  public val time: (Long) -> String,
  public val dateTime: (Long) -> String,
)

/** What Copy/Share produce: the share-sheet [title], the attachment [fileName], and a [header] put above the calls. */
public class KtorInspectorShareOptions(
  public val title: String = "Network Inspector",
  public val fileName: String = "network-inspector.txt",
  public val header: () -> String? = { null },
)

public object KtorInspectorDefaults {
  @Composable
  public fun colors(): KtorInspectorColors = if (isSystemInDarkTheme()) darkColors() else lightColors()

  // colorGuard:off library default palette; apps pass their own palette instead
  public fun lightColors(): KtorInspectorColors =
    KtorInspectorColors(
      surface = Color(0xFFFFFFFF),
      surfaceVariant = Color(0xFFEEF0F3),
      border = Color(0xFFD0D7DE),
      text = Color(0xFF1F2328),
      textSubtle = Color(0xFF59636E),
      accent = Color(0xFF0969DA),
      onAccent = Color(0xFFFFFFFF),
      success = Color(0xFF1A7F37),
      onSuccess = Color(0xFFFFFFFF),
      warning = Color(0xFF9A6700),
      danger = Color(0xFFCF222E),
      onDanger = Color(0xFFFFFFFF),
      info = Color(0xFF0550AE),
      blue = Color(0xFF0550AE),
      green = Color(0xFF116329),
      orange = Color(0xFFBC4C00),
      purple = Color(0xFF8250DF),
    )

  public fun darkColors(): KtorInspectorColors =
    KtorInspectorColors(
      surface = Color(0xFF161B22),
      surfaceVariant = Color(0xFF21262D),
      border = Color(0xFF3D444D),
      text = Color(0xFFF0F6FC),
      textSubtle = Color(0xFF9198A1),
      accent = Color(0xFF4493F8),
      onAccent = Color(0xFF0D1117),
      success = Color(0xFF3FB950),
      onSuccess = Color(0xFF0D1117),
      warning = Color(0xFFD29922),
      danger = Color(0xFFF85149),
      onDanger = Color(0xFF0D1117),
      info = Color(0xFF79C0FF),
      blue = Color(0xFF79C0FF),
      green = Color(0xFF7EE787),
      orange = Color(0xFFFFA657),
      purple = Color(0xFFD2A8FF),
    )
  // colorGuard:on

  /** Device locale and time zone (DateFormat takes epoch millis as a Number); pass your own for another time policy. */
  public fun formats(): KtorInspectorFormats =
    KtorInspectorFormats(
      time = { DateFormat.getTimeInstance(DateFormat.MEDIUM).format(it) },
      dateTime = { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(it) },
    )
}

internal val LocalKtorInspectorColors = staticCompositionLocalOf { KtorInspectorDefaults.lightColors() }
internal val LocalKtorInspectorTypography = staticCompositionLocalOf { KtorInspectorTypography() }
internal val LocalKtorInspectorFormats = staticCompositionLocalOf { KtorInspectorDefaults.formats() }
internal val LocalKtorInspectorShare = staticCompositionLocalOf { KtorInspectorShareOptions() }

internal val inspectorColors: KtorInspectorColors
  @Composable get() = LocalKtorInspectorColors.current

internal val inspectorType: KtorInspectorTypography
  @Composable get() = LocalKtorInspectorTypography.current
