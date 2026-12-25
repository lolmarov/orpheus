package com.music.spotui.data.offline

import com.music.spotui.di.AudioQualityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ExtStreamCacheRecoveryTest {
    private fun recover(
        keys: List<String>,
        videoId: String = "vid",
        uriFmt: String? = null,
        knownFmt: String? = null,
        maxKbps: Int? = null,
        mode: AudioQualityMode = AudioQualityMode.AUTO,
        lengths: Map<String, Long> = keys.associateWith { 1_000L },
        cached: (String, Long, Long) -> Boolean = { key, position, length ->
            lengths[key]?.let { position >= 0L && length > 0L && position + length <= it } == true
        },
    ): ExtStreamCache.RecoveredCopy? = ExtStreamCache.findCompleteCompatibleCopy(
        keys = keys,
        videoId = videoId,
        uriFmt = uriFmt,
        knownFmt = knownFmt,
        maxKbps = maxKbps,
        qualityMode = mode,
        contentLength = { lengths[it] ?: -1L },
        isCached = cached,
    )

    @Test
    fun `full compatible copy is recovered from existing keys`() {
        val full = "ytm:native:vid:itag251"
        val copy = recover(listOf("ytm:native:vid", full))
        assertEquals(full, copy?.cacheKey)
        assertEquals("itag251", copy?.formatKey)
        assertEquals(1_000L, copy?.length ?: 0L)
    }

    @Test
    fun `partial or untagged entries are never guessed`() {
        assertNull(recover(listOf("ytm:native:vid:itag251")) { _, _, _ -> false })
        assertNull(recover(listOf("ytm:native:vid")))
        assertNull(recover(listOf("ytm:native:vid:muxed")))
        assertNull(recover(listOf("ytm:native:vid:itag251"), lengths = mapOf("ytm:native:vid:itag251" to 0L)))
        assertNull(recover(listOf("ytm:native:vid:itag251"), lengths = mapOf("ytm:native:vid:itag251" to -1L)))
    }

    @Test
    fun `quality incompatibility does not reuse a higher bitrate copy`() {
        val high = "ytm:native:vid:itag251"
        val low = "ytm:native:vid:itag249"
        assertNull(recover(listOf(high), maxKbps = 64))
        assertEquals(low, recover(listOf(high, low), maxKbps = 64)?.cacheKey)
        assertNull(recover(listOf(high, low), mode = AudioQualityMode.MANUAL))
        assertNull(recover(listOf(high), uriFmt = "itag250"))
        assertEquals("ytm:native:vid:itag250", recover(listOf(high, "ytm:native:vid:itag250"), uriFmt = "itag250")?.cacheKey)
        assertEquals("ytm:native:vid:itag140", recover(listOf(high, "ytm:native:vid:itag140"), knownFmt = "itag140")?.cacheKey)
    }

    @Test
    fun `stale or evicted entries are rejected while a complete sibling is used`() {
        val stale = "ytm:native:vid:itag251"
        val full = "ytm:native:vid:itag249"
        assertNull(recover(listOf(stale)) { _, _, _ -> false })
        assertEquals(
            full,
            recover(listOf(stale, full)) { key, _, _ -> key == full }?.cacheKey,
        )
    }

    @Test
    fun `cold lookup uses complete disk data before resolving and skips scanning for pinned formats`() {
        val full = "ytm:native:vid:itag251"
        val copy = ExtStreamCache.recoverBeforeResolve(null, null) { recover(listOf(full)) }
        val key = copy?.cacheKey ?: ExtStreamCache.openKey("vid", null, null) { error("network called") }
        assertEquals(full, key)
        assertNull(ExtStreamCache.recoverBeforeResolve("itag140", null) { error("disk scan") })
        assertNull(ExtStreamCache.recoverBeforeResolve(null, "itag250") { error("disk scan") })
    }
}
