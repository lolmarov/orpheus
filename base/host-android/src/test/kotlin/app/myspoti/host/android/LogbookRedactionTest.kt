package app.myspoti.host.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogbookRedactionTest {

    @Test
    fun structuredEventsStripUrlsTokensSigParamsPlaylistNamesAndStableIds() {
        val buf = DiagnosticEventBuffer()
        val raw = DiagnosticEvent(
            monotonicMs = 10_000L,
            sessionId = 7L,
            queueGen = 3L,
            transitionId = 17L,
            itemIndex = 12,
            catalog = "ytm",
            engine = "local",
            mode = "online",
            commandSource = "bluetooth",
            clipAttempt = 2L,
            surfaceGen = 5L,
            category = "audio",
            stage = "open",
            trackAlias = "t1",
            decision = "accepted",
            reason = "opened https://rr1---sn.googlevideo.com/videoplayback?expire=999999&sig=ABCDEF12345&po_token=SECRET99&n=xyz",
            metrics = mapOf(
                "url" to "https://rr1---sn.googlevideo.com/videoplayback?sig=TOPSECRET",
                "token" to "Bearer eyJhbGciOiJIUzI1NiJ9.secret.sig",
                "playlistName" to "Alex Secret Roadtrip 2026",
                "videoId" to "dQw4w9WgXcQ",
                "trackId" to "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
                "httpCode" to "403",
                "detail" to "failed spotify:track:4uLU6hMCjMI75M1A2tKUQC ytmusic:track:dQw4w9WgXcQ user@example.com 550e8400-e29b-41d4-a716-446655440000",
                "emptyStage" to "",
            ),
        )
        val formatted = buf.record(raw).format()

        assertFalse("URL leaked: $formatted", formatted.contains("googlevideo.com"))
        assertFalse("sig leaked: $formatted", formatted.contains("ABCDEF12345"))
        assertFalse("TOPSECRET leaked: $formatted", formatted.contains("TOPSECRET"))
        assertFalse("po_token leaked: $formatted", formatted.contains("SECRET99"))
        assertFalse("token leaked: $formatted", formatted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse("playlist name leaked: $formatted", formatted.contains("Alex Secret Roadtrip"))
        assertFalse("videoId leaked: $formatted", formatted.contains("dQw4w9WgXcQ"))
        assertFalse("spotify track id leaked: $formatted", formatted.contains("4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse("email leaked: $formatted", formatted.contains("user@example.com"))
        assertFalse("uuid leaked: $formatted", formatted.contains("550e8400-e29b-41d4-a716-446655440000"))

        assertTrue("ephemeral alias preserved: $formatted", formatted.contains("ref=t1"))
        assertTrue("httpCode preserved: $formatted", formatted.contains("httpCode=403"))
        assertTrue("empty stage marked unknown: $formatted", formatted.contains("emptyStage=unknown"))
        assertTrue("transitionId preserved: $formatted", formatted.contains("tr=17"))
        assertTrue("clipAttempt preserved: $formatted", formatted.contains("clip=2"))
        assertTrue("surfaceGen preserved: $formatted", formatted.contains("surf=5"))
        assertTrue("commandSource preserved: $formatted", formatted.contains("src=bluetooth"))
    }

    @Test
    fun rawTrackIdPassedAsAliasIsRefused() {
        assertEquals("redacted", LogbookRedaction.sanitizeAlias("dQw4w9WgXcQ"))
        assertEquals("redacted", LogbookRedaction.sanitizeAlias("4uLU6hMCjMI75M1A2tKUQC"))
        assertEquals("t42", LogbookRedaction.sanitizeAlias("t42"))
        assertEquals("pl3", LogbookRedaction.sanitizeAlias("pl3"))
        assertEquals("none", LogbookRedaction.sanitizeAlias(""))
    }

    @Test
    fun ephemeralAliasMapProducesStableSessionScopedShortAliases() {
        val map = EphemeralAliasMap("t", maxEntries = 3)
        val a1 = map.aliasFor("dQw4w9WgXcQ")
        val a2 = map.aliasFor("9bZkp7q19f0")
        assertEquals("t1", a1)
        assertEquals("t2", a2)
        assertEquals("t1", map.aliasFor("dQw4w9WgXcQ"))
        assertEquals("none", map.aliasFor(""))
        map.clear()
        assertEquals("t1", map.aliasFor("newId"))
    }

    @Test
    fun faultBufferRetainsTwoMinPreFaultAndThirtySecPostFaultWithMonotonicTimestamps() {
        val buf = DiagnosticEventBuffer(
            preFaultWindowMs = 120_000L,
            postFaultWindowMs = 30_000L,
            maxEvents = 100,
        )
        fun ev(t: Long, reason: String) = DiagnosticEvent(
            monotonicMs = t,
            sessionId = 1L,
            queueGen = 1L,
            transitionId = 1L,
            itemIndex = 0,
            catalog = "ytm",
            engine = "local",
            mode = "online",
            commandSource = "user",
            clipAttempt = 0L,
            surfaceGen = 0L,
            category = "audio",
            stage = "buffer",
            trackAlias = "t1",
            decision = "",
            reason = reason,
            metrics = emptyMap(),
        )

        // Older than 2 min before fault (should NOT be in fault snapshot)
        buf.record(ev(10_000L, "too_old"))
        // Inside 2 min pre-fault window (fault at 200_000 -> cutoff 80_000)
        buf.record(ev(80_000L, "pre_edge"))
        buf.record(ev(195_000L, "pre_near"))
        buf.markFault(200_000L, "ytm_403_stall")

        // Inside 30s post-fault window
        buf.record(ev(210_000L, "post_mid"))
        buf.record(ev(230_000L, "post_edge"))
        // Outside 30s post-fault window (should NOT be tagged postFault or added to fault snapshot)
        buf.record(ev(235_000L, "after_window"))

        val snap = buf.snapshotEvents()
        val reasons = snap.map { it.reason }
        assertFalse("too_old excluded", "too_old" in reasons)
        assertTrue("pre_edge included", "pre_edge" in reasons)
        assertTrue("pre_near included", "pre_near" in reasons)
        assertTrue("post_mid included", "post_mid" in reasons)
        assertTrue("post_edge included", "post_edge" in reasons)
        assertFalse("after_window excluded from fault snapshot", "after_window" in reasons)

        assertFalse(snap.first { it.reason == "pre_near" }.postFault)
        assertTrue(snap.first { it.reason == "post_mid" }.postFault)
        assertTrue(snap.first { it.reason == "post_edge" }.postFault)
    }

    @Test
    fun ringBufferEnforcesHardEventBound() {
        val buf = DiagnosticEventBuffer(maxEvents = 10)
        for (i in 0 until 25) {
            buf.record(
                DiagnosticEvent(
                    monotonicMs = i * 1_000L,
                    sessionId = 1L, queueGen = 1L, transitionId = i.toLong(),
                    itemIndex = i, catalog = "ytm", engine = "local", mode = "online",
                    commandSource = "auto", clipAttempt = 0L, surfaceGen = 0L,
                    category = "audio", stage = "buffer", trackAlias = "t1",
                    decision = "", reason = "ev$i", metrics = emptyMap(),
                ),
            )
        }
        val recent = buf.recentEvents()
        assertEquals(10, recent.size)
        assertEquals("ev15", recent.first().reason)
        assertEquals("ev24", recent.last().reason)
    }
}
