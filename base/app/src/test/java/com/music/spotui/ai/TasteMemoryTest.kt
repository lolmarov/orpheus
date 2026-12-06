package com.music.spotui.ai

import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

class TasteMemoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `passive learning raises affinity after 3 completed listens over 80 percent without any likes`() {
        var now = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { now })

        // 3 passive completions >= 80% duration, zero explicit likes
        repeat(3) { i ->
            memory.recordPlayback(
                trackId = "sp_t_$i",
                artist = "Kavinsky",
                title = "Nightcall $i",
                playedMs = 170_000L,
                durationMs = 200_000L, // 85%
                genreHints = listOf("synthwave"),
                atMs = now,
            )
            now += 250_000L
        }

        // Competing artist with early skips (<15s)
        repeat(2) { i ->
            memory.recordPlayback(
                trackId = "sp_bad_$i",
                artist = "Random Noise",
                title = "Skip Me $i",
                playedMs = 8_000L, // <15s
                durationMs = 210_000L,
                explicitlySkipped = true,
                atMs = now,
            )
            now += 15_000L
        }

        val goodAffinity = memory.artistAffinity("Kavinsky", nowMs = now)
        val skippedAffinity = memory.artistAffinity("Random Noise", nowMs = now)

        assertTrue("Expected strong passive affinity ($goodAffinity)", goodAffinity > 0.65)
        assertTrue("Expected negative/low affinity for early skips ($skippedAffinity)", skippedAffinity <= 0.0)
        assertTrue(memory.isSuppressed("sp_bad_0", "Random Noise", "Skip Me 0", now))
        assertFalse(memory.isSuppressed("sp_t_0", "Kavinsky", "Nightcall 0", now))
    }

    @Test
    fun `replays boost affinity and time-of-day buckets differentiate morning vs night`() {
        // 2023-11-14 23:30 UTC (NIGHT) and 09:30 UTC (MORNING)
        val nightMs = 1_699_999_800_000L + 3_000_000L
        val utc = TimeZone.getTimeZone("UTC")
        val nightBucket = TimeBucket.current(nightMs, utc)
        val morningBucket = TimeBucket.MORNING
        assertNotEquals(morningBucket, nightBucket)

        val memory = TasteMemory(storageFile = null, clock = { nightMs }, timeZone = utc)
        memory.recordPlayback(
            trackId = "yt_night",
            artist = "Nujabes",
            title = "Aruarian Dance",
            playedMs = 240_000L,
            durationMs = 250_000L,
            replayCount = 2,
            genreHints = listOf("lofi", "chill"),
            atMs = nightMs,
        )

        val nightScore = memory.artistAffinity("Nujabes", nightBucket, nightMs)
        val morningScore = memory.artistAffinity("Nujabes", morningBucket, nightMs)
        assertTrue("Night score ($nightScore) should exceed morning score ($morningScore)", nightScore > morningScore)
    }

    @Test
    fun `computes 4 to 6 distinct TasteIslands and rotates across them`() {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { now })

        memory.syncLibrarySnapshot(
            LibraryTasteSnapshot(
                spotifyLikedTracks = listOf(
                    TasteSeedTrack("1", "spotify:track:1", "Unravel", "TK from Ling tosite sigure", service = ServiceSource.SPOTIFY, genreHints = listOf("anime", "ost")),
                    TasteSeedTrack("2", "spotify:track:2", "Nightcall", "Kavinsky", service = ServiceSource.SPOTIFY, genreHints = listOf("synthwave")),
                    TasteSeedTrack("3", "spotify:track:3", "Borderline", "Tame Impala", service = ServiceSource.SPOTIFY, genreHints = listOf("indie")),
                    TasteSeedTrack("4", "spotify:track:4", "Feather", "Nujabes", service = ServiceSource.SPOTIFY, genreHints = listOf("lofi", "focus")),
                ),
                ytmLikedTracks = listOf(
                    TasteSeedTrack("5", "ytmusic:track:5", "Close Eyes", "DVRST", service = ServiceSource.YTM, genreHints = listOf("phonk", "drive")),
                    TasteSeedTrack("6", "ytmusic:track:6", "Blinding Lights", "The Weeknd", service = ServiceSource.YTM, genreHints = listOf("pop")),
                ),
            ),
            atMs = now,
        )

        val islands = memory.computeIslands(now)
        assertTrue("Expected 4..6 islands, got ${islands.size}", islands.size in 4..6)
        val ids = islands.map { it.id }.toSet()
        assertEquals("Islands should be distinct", islands.size, ids.size)

        val first = memory.selectIsland(rotationIndex = 0, nowMs = now)
        val second = memory.selectIsland(rotationIndex = 1, nowMs = now)
        val third = memory.selectIsland(rotationIndex = 2, nowMs = now)
        assertNotEquals(first?.id, second?.id)
        assertNotEquals(second?.id, third?.id)
    }

    @Test
    fun `7-day anti-repeat blocks exact and cross-service duplicates until window expires`() {
        var now = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { now })

        memory.recordPlayback(
            trackId = "sp_123",
            artist = "YOASOBI",
            title = "Idol",
            playedMs = 190_000L,
            durationMs = 210_000L,
            atMs = now,
        )

        // Same Spotify ID blocked
        assertTrue(memory.isRecentlyPlayed("sp_123", "YOASOBI", "Idol", now + 3_600_000L))
        // Cross-service YTM duplicate with different ID also blocked
        assertTrue(memory.isRecentlyPlayed("yt_999", "YOASOBI - Topic", "Idol (Official Audio)", now + 3_600_000L))
        // Day 6 still blocked
        assertTrue(memory.isRecentlyPlayed("sp_123", "YOASOBI", "Idol", now + 6L * 24 * 60 * 60 * 1000L))

        // After 7 days + 1ms, cooldown expires
        now += AntiRepeatHistory.WINDOW_MS + 1L
        assertFalse(memory.isRecentlyPlayed("sp_123", "YOASOBI", "Idol", now))
    }

    @Test
    fun `persists and reloads state cleanly from disk`() {
        val file = File(tmp.root, "taste_memory.json")
        val now = 1_700_000_000_000L
        val m1 = TasteMemory(storageFile = file, clock = { now })
        m1.recordPlayback("sp_1", "Daft Punk", "Veridis Quo", 300_000L, 345_000L, genreHints = listOf("electronic"), atMs = now)

        val m2 = TasteMemory(storageFile = file, clock = { now + 10_000L })
        assertTrue(m2.artistAffinity("Daft Punk", nowMs = now + 10_000L) > 0.3)
        assertTrue(m2.isRecentlyPlayed("sp_1", "Daft Punk", "Veridis Quo", now + 10_000L))
    }
}
