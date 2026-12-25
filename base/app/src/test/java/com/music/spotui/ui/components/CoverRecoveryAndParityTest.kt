package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverRecoveryAndParityTest {

    @Test
    fun retryPolicyAllowsSingleTransientRetryAndBlocksTerminalOrRepeatedFailure() {
        val policy = CoverRetryPolicy(maxAutoRetries = 1)
        assertTrue(policy.shouldRetry("row:aizo|https://example/1", transient = true))
        assertFalse(policy.shouldRetry("row:aizo|https://example/1", transient = true))
        assertFalse(policy.shouldRetry("row:404|https://example/2", transient = false))
        policy.clear("row:aizo|https://example/1")
        assertTrue(policy.shouldRetry("row:aizo|https://example/1", transient = true))
    }

    @Test
    fun coverTileAndCardUrlsShareCanonicalNormalizerAndSizes() {
        val tile = resolveCoverTileUrl("https://lh3.googleusercontent.com/abc=w60-h60-l90-rj", "ytmusic:track:123")
        val card = resolveCoverCardUrl("https://lh3.googleusercontent.com/abc=w60-h60-l90-rj", "ytmusic:track:123")
        assertTrue("tile URL should target >=240px: $tile", tile.contains("w240") || tile.contains("w544") || tile.contains("s240"))
        assertTrue("card URL should target >=480px: $card", card.contains("w480") || card.contains("w544") || card.contains("s480"))
        assertEquals(240, COVER_TILE_MIN_PX)
        assertEquals(480, COVER_CARD_MIN_PX)
    }
}
