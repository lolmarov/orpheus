package com.music.spotui.extensions

import org.junit.Assert.*
import org.junit.Test

class NativeRangeTest {
    private val mib = 1024L * 1024

    @Test fun onlyLongNativeOpenEndedRequestsAreSplit() {
        assertNull(nativeRangeEnd(0, -1, null))
        assertNull(nativeRangeEnd(0, 100, 8_000_000))
        assertNull(nativeRangeEnd(7_500_000, -1, 8_000_000))
        assertEquals(524287L, nativeRangeEnd(0, -1, 8_000_000))
        assertEquals(1_032_287L, nativeRangeEnd(508_000, -1, 8_000_000))
    }
    @Test fun neverJoinUnknownOrOverlappingChunks() {
        assertTrue(isExactPart("bytes 8-11/16", 8, 11, 16))
        assertFalse(isExactPart("bytes 0-11/16", 8, 11, 16))
        assertFalse(isExactPart("bytes 8-10/16", 8, 11, 16))
        assertFalse(isExactPart("bytes 8-11/17", 8, 11, 16))
        assertFalse(isExactPart(null, 8, 11, 16))
    }

    /** Video parts are 2 MiB, everything else is left alone. */
    @Test fun videoOnlySplitsLongOpenEndedRequestsWithKnownSize() {
        assertNull(videoRangeEnd(0, -1, null))
        assertNull(videoRangeEnd(0, -1, 2 * mib))
        assertEquals(2 * mib - 1, videoRangeEnd(0, -1, 8 * mib))
        assertEquals(2 * mib - 1, videoRangeEnd(0, -1, 2 * mib + 1))
    }

    @Test fun videoLeavesBoundedCacheGapsUntouched() {
        assertNull(videoRangeEnd(0, 100, 8 * mib))
        assertNull(videoRangeEnd(0, 2 * mib, 8 * mib))
        // A tail shorter than a part is not split, wherever it starts.
        assertNull(videoRangeEnd(7 * mib, -1, 8 * mib))
        assertEquals(6 * mib - 1, videoRangeEnd(4 * mib, -1, 8 * mib))
        assertNull(videoRangeEnd(6 * mib, -1, 8 * mib))
        assertNull(videoRangeEnd(0, -1, 0))
        assertNull(videoRangeEnd(-1, -1, 8 * mib))
        assertNull(videoRangeEnd(8 * mib, -1, 8 * mib))
        assertNull(videoRangeEnd(8 * mib + 1, -1, 8 * mib))
    }

    @Test fun videoSeekSplitsFromTheRequestedPosition() {
        assertEquals(3 * mib + 2 * mib - 1, videoRangeEnd(3 * mib, -1, 64 * mib))
        assertEquals(1000L + 2 * mib - 1, videoRangeEnd(1000, -1, 64 * mib))
    }

    @Test fun videoNearLongMaxDoesNotOverflow() {
        val part = 2 * mib
        // Exactly one part left: no split.
        assertNull(videoRangeEnd(Long.MAX_VALUE - part, -1, Long.MAX_VALUE))
        // Nothing left at all: no split.
        assertNull(videoRangeEnd(Long.MAX_VALUE, -1, Long.MAX_VALUE))
        // One byte more than a part: the end stays inside the size, no negative wrap.
        assertEquals(Long.MAX_VALUE - 2, videoRangeEnd(Long.MAX_VALUE - part - 1, -1, Long.MAX_VALUE))
    }

    @Test fun nativeAndVideoShareTheSameArithmetic() {
        assertEquals(512 * 1024L - 1, nativeRangeEnd(0, -1, 8 * mib))
        assertEquals(2 * mib - 1, videoRangeEnd(0, -1, 8 * mib))
        // A short tail is not split for either mode, even when it is a whole video part.
        assertNull(nativeRangeEnd(0, -1, 512 * 1024L))
        assertNull(videoRangeEnd(0, -1, 512 * 1024L))
    }
}
