package io.github.phattran1201.ktorinspector

/** How the floating mini log looks. */
public enum class KtorInspectorFloatingStyle {
  /** A round button with the last call's status and a count of new failures. */
  Bubble,

  /** The latest calls, open by default; closed, one line with the last call ([KtorInspectorFloating.expanded]). */
  Expandable,
}

/**
 * The floating mini log shown over the app after "Minimize": [style], how many calls the open line shows ([rows], from
 * [MIN_ROWS] to [MAX_ROWS]), whether the [KtorInspectorFloatingStyle.Expandable] line is open ([expanded]), whether only
 * failures show and which [method] (null: every method), its [width] in dp (from [MIN_WIDTH] to [MAX_WIDTH]), whether rows have a send-again button ([sendAgain], only where [KtorInspector.canResend]), where it sits ([x], [y] as fractions of the screen: [y] its top edge, so it opens downward; [x] its left edge up
 * to 0.5 and its right edge past it, so it widens away from the nearer side), and whether [docked] collapses the
 * [KtorInspectorFloatingStyle.Expandable] list into a round bubble (tapping it restores the list). Kept across restarts.
 */
public data class KtorInspectorFloating(
  val visible: Boolean = false,
  val style: KtorInspectorFloatingStyle = KtorInspectorFloatingStyle.Expandable,
  val rows: Int = DEFAULT_ROWS,
  val expanded: Boolean = true,
  val onlyFailures: Boolean = false,
  val method: String? = null,
  val width: Int = DEFAULT_WIDTH,
  val sendAgain: Boolean = false,
  val x: Float = 1f,
  val y: Float = DEFAULT_Y,
  val docked: Boolean = false,
) {
  public companion object {
    public const val DEFAULT_ROWS: Int = 5
    public const val MIN_ROWS: Int = 1
    public const val MAX_ROWS: Int = 20
    public const val DEFAULT_Y: Float = 0.1f
    public const val DEFAULT_WIDTH: Int = 560
    public const val MIN_WIDTH: Int = 500
    public const val MAX_WIDTH: Int = 1600
  }
}
