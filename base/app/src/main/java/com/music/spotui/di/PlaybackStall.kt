package com.music.spotui.di

/** Main-thread history of one continuous segment, independent of Media3 callback order. */
internal class PlaybackStall {
    private var played = false
    private var previousAt = -1L
    private var previousBuffer = 0L
    var delivery = 1.0
        private set
    var starved = false
        private set
    var episode = 0L
        private set

    fun reset() {
        episode++
        played = false
        starved = false
        previousAt = -1L
        delivery = 1.0
    }

    /** True only on entry into a genuine rebuffer. */
    fun update(playing: Boolean, waiting: Boolean, moved: Boolean): Boolean {
        if (moved) reset()
        if (!waiting) {
            starved = false
            played = playing
            if (!playing) previousAt = -1L
            return false
        }
        if (!played || starved) return false
        played = false
        starved = true
        episode++
        return true
    }

    /** A full buffer draining while the loader is idle says nothing about network speed. */
    fun sample(nowMs: Long, aheadMs: Long, measuring: Boolean) {
        if (!measuring) {
            previousAt = -1L
            if (!starved) delivery = 1.0
            return
        }
        if (previousAt >= 0 && nowMs > previousAt) {
            val rate = 1.0 + (aheadMs - previousBuffer).toDouble() / (nowMs - previousAt)
            delivery = (delivery * 2.0 + rate.coerceIn(0.0, 5.0)) / 3.0
        }
        previousAt = nowMs
        previousBuffer = aheadMs
    }
}
