package com.music.spotui.di

import androidx.media3.common.Player

internal enum class DiscontinuityHistoryAction {
    /** Emit final leaving report (`isFinal = true`) and close the active YTM session. */
    REPORT_FINAL,
    /** Emit non-final leaving report (`isFinal = false`), preserving the active `cpn`. */
    REPORT_NON_FINAL,
    /** Suppress leaving report for a discontinuity that does not leave the track (e.g. internal). */
    SUPPRESS,
}

/**
 * Pure JVM-testable classifier for `LocalPlayer.onPositionDiscontinuity` history reporting.
 *
 * A seek inside the current queue entry stays in the track: it flushes a non-final watchtime
 * interval and keeps the active `cpn`. Any move to another queue entry (seek, skip, auto
 * transition, remove) closes the outgoing session exactly once, including between two queue
 * entries that carry the very same videoId.
 */
internal fun classifyLocalDiscontinuity(
    reason: Int,
    oldMediaItemIndex: Int,
    newMediaItemIndex: Int,
): DiscontinuityHistoryAction = when (reason) {
    Player.DISCONTINUITY_REASON_SEEK ->
        if (oldMediaItemIndex != newMediaItemIndex) {
            DiscontinuityHistoryAction.REPORT_FINAL
        } else {
            DiscontinuityHistoryAction.REPORT_NON_FINAL
        }
    Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
    Player.DISCONTINUITY_REASON_SKIP,
    Player.DISCONTINUITY_REASON_REMOVE,
    -> DiscontinuityHistoryAction.REPORT_FINAL
    else -> DiscontinuityHistoryAction.SUPPRESS
}
