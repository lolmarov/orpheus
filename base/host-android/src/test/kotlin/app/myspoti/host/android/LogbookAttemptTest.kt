package app.myspoti.host.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogbookAttemptTest {

    @Test
    fun playbackAttemptProducesMonotonicIdsAndRedactsSecretsInMilestones() {
        var nowMs = 1_000L
        val prevClock = Logbook.elapsedClockMs
        Logbook.elapsedClockMs = { nowMs }
        try {
            val a1 = Logbook.newAttempt("dQw4w9WgXcQ", role = "audio", qGen = 4L)
            val a2 = Logbook.newAttempt("9bZkp7q19f0", role = "video", qGen = 5L)
            assertTrue("attemptId must be strictly monotonic", a2.attemptId > a1.attemptId)
            assertEquals(4L, a1.qGen)
            assertEquals("audio", a1.role)
            assertTrue("raw videoId must be aliased", a1.trackAlias.startsWith("t"))
            assertFalse("raw videoId must not leak", a1.trackAlias.contains("dQw4w9WgXcQ"))

            nowMs = 1_245L
            val buf = DiagnosticEventBuffer()
            val dtMs = (nowMs - a1.startedAtMs).coerceAtLeast(0L)
            val ev = buf.record(
                DiagnosticEvent(
                    monotonicMs = nowMs,
                    sessionId = 1L,
                    queueGen = a1.qGen,
                    transitionId = a1.attemptId,
                    itemIndex = -1,
                    catalog = "ytm",
                    engine = "local",
                    mode = "online",
                    commandSource = "user",
                    clipAttempt = 0L,
                    surfaceGen = 0L,
                    category = "playback",
                    stage = "format_fetch",
                    trackAlias = a1.trackAlias,
                    decision = "ok",
                    reason = "fetched",
                    metrics = mapOf(
                        "role" to a1.role,
                        "dtMs" to dtMs.toString(),
                        "url" to "https://rr1.googlevideo.com/videoplayback?sig=TOPSECRET",
                        "token" to "Bearer eyJhbGciOiJIUzI1NiJ9.secret.sig",
                    ),
                ),
            ).format()

            assertTrue("dtMs missing: $ev", ev.contains("dtMs=245"))
            assertTrue("role missing: $ev", ev.contains("role=audio"))
            assertTrue("qGen missing: $ev", ev.contains("qGen=4"))
            assertTrue("tr missing: $ev", ev.contains("tr=${a1.attemptId}"))
            assertFalse("url leaked: $ev", ev.contains("googlevideo.com"))
            assertFalse("token leaked: $ev", ev.contains("eyJhbGciOiJIUzI1NiJ9"))
        } finally {
            Logbook.elapsedClockMs = prevClock
        }
    }
}
