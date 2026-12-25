package com.music.spotui.video

internal enum class DriftAction { NORMAL, WAIT, SEEK, RECOVER }

/** Only for the silent picture. Never reposition audio to hide a video stall. */
internal class ClipDriftBudget {
    private var waitingSince = -1L
    private var sought = false

    fun reset() {
        waitingSince = -1L
        sought = false
    }

    fun tick(now: Long, drift: Long, buffered: Long): DriftAction {
        if (drift !in -15_000L..-4_001L || buffered >= -drift + 800L) {
            if (drift >= -800L || drift < -15_000L) reset()
            else waitingSince = -1L
            return DriftAction.NORMAL
        }
        if (waitingSince < 0) waitingSince = now
        if (now - waitingSince < 4_000L) return DriftAction.WAIT
        if (sought) return DriftAction.RECOVER
        waitingSince = now
        sought = true
        return DriftAction.SEEK
    }
}
