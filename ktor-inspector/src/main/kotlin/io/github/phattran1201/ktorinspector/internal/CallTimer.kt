package io.github.phattran1201.ktorinspector.internal

import kotlin.time.TimeSource

/**
 * Times a call on the monotonic clock and dates it by [now] when it ends. The app's clock can jump mid-call (the first
 * server response sets it on a cold start), which would turn a 1 s call into minutes and date it before the app opened.
 */
internal class CallTimer(
  private val now: () -> Long,
) {
  private val mark = TimeSource.Monotonic.markNow()

  /** `startedAtMillis` to `durationMillis`. */
  fun finish(): Pair<Long, Long> {
    val took = mark.elapsedNow().inWholeMilliseconds
    return now() - took to took
  }
}
