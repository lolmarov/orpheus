package com.music.spotui.data.offline

import com.music.spotui.di.AudioQualityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ExtStreamCacheStartFromPrefixTest {
    private val minPrefix = 524_288L

    private fun canStart(
        formatKey: String = "itag251",
        position: Long = 0L,
        contiguousBytes: Long = minPrefix,
        maxKbps: Int? = null,
        mode: AudioQualityMode = AudioQualityMode.AUTO,
    ): Boolean = ExtStreamCache.canStartFromPrefix(formatKey, position, contiguousBytes, maxKbps, mode)

    @Test
    fun `exact boundaries are accepted`() {
        assertTrue(canStart())
        assertTrue(canStart(position = 0L, contiguousBytes = minPrefix, maxKbps = null, mode = AudioQualityMode.AUTO))
        assertTrue(canStart(maxKbps = 160))
        assertTrue(canStart(maxKbps = 256))
    }

    @Test
    fun `non-zero position is rejected`() {
        assertFalse(canStart(position = 1L))
        assertFalse(canStart(position = 1_024L))
    }

    @Test
    fun `prefix smaller than threshold is rejected`() {
        assertFalse(canStart(contiguousBytes = minPrefix - 1L))
        assertFalse(canStart(contiguousBytes = 0L))
    }

    @Test
    fun `foreign format keys are rejected`() {
        assertFalse(canStart(formatKey = "itag140"))
        assertFalse(canStart(formatKey = "itag250"))
        assertFalse(canStart(formatKey = "ITAG251"))
        assertFalse(canStart(formatKey = ""))
        assertFalse(canStart(formatKey = "251"))
    }

    @Test
    fun `bitrate cap below 160 or zero is rejected`() {
        assertFalse(canStart(maxKbps = 159))
        assertFalse(canStart(maxKbps = 128))
        assertFalse(canStart(maxKbps = 0))
    }

    @Test
    fun `only AUTO mode is accepted`() {
        assertFalse(canStart(mode = AudioQualityMode.MANUAL))
        AudioQualityMode.values()
            .filter { it != AudioQualityMode.AUTO }
            .forEach { assertFalse("mode $it", canStart(mode = it)) }
    }

    @Test
    fun `findCompleteCompatibleCopy never returns partial copies`() {
        val full = "ytm:native:vid:itag251"
        val low = "ytm:native:vid:itag249"

        fun recover(
            keys: List<String>,
            lengths: Map<String, Long>,
            cached: (String, Long, Long) -> Boolean = { key, position, length ->
                lengths[key]?.let { position >= 0L && length > 0L && position + length <= it } == true
            },
        ): ExtStreamCache.RecoveredCopy? = ExtStreamCache.findCompleteCompatibleCopy(
            keys = keys,
            videoId = "vid",
            uriFmt = null,
            knownFmt = null,
            maxKbps = null,
            qualityMode = AudioQualityMode.AUTO,
            contentLength = { lengths[it] ?: -1L },
            isCached = cached,
        )

        // Nothing cached for the only candidate: must not return it.
        assertNull(recover(listOf(full), mapOf(full to 1_000L)) { _, _, _ -> false })
        // Only the tail is cached: coverage from position 0 is missing.
        assertNull(recover(listOf(full), mapOf(full to 1_000L)) { _, position, length ->
            position >= 500L && position + length <= 1_000L
        })
        // Only the head is cached: full length is not covered.
        assertNull(recover(listOf(full), mapOf(full to 1_000L)) { _, position, length ->
            position == 0L && length <= 500L
        })
        // Zero/negative length is not a complete copy.
        assertNull(recover(listOf(full), mapOf(full to 0L)))
        assertNull(recover(listOf(full), mapOf(full to -1L)))

        // Partial high-bitrate copy plus a complete lower one: only the complete one is returned.
        val copy = recover(listOf(full, low), mapOf(full to 1_000L, low to 1_000L)) { key, position, length ->
            key == low && position == 0L && length == 1_000L
        }
        assertEquals(low, copy?.cacheKey)

        // A partial copy pinned by URI must not be returned either.
        val pinned = ExtStreamCache.findCompleteCompatibleCopy(
            keys = listOf(full),
            videoId = "vid",
            uriFmt = "itag251",
            knownFmt = null,
            maxKbps = null,
            qualityMode = AudioQualityMode.AUTO,
            contentLength = { 1_000L },
            isCached = { _, position, length -> position == 0L && length == 500L },
        )
        assertNull(pinned)
    }
}
