package com.music.spotui.ai

import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveScorerTest {

    private fun cand(
        id: String,
        artist: String,
        title: String,
        popularity: Double = 0.80,
        sourceKind: CandidateSource = CandidateSource.PLAYLIST_MINED,
        bpm: Double? = null,
        loudnessDb: Double = -10.0,
        vocalRisk: Float? = null,
        tags: List<String> = emptyList(),
        service: ServiceSource = ServiceSource.SPOTIFY,
    ) = CandidateTrack(
        id = id,
        uri = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        title = title,
        artist = artist,
        service = service,
        playUrl = "play:$id",
        sourceKind = sourceKind,
        popularityScore = popularity,
        tags = tags,
        audioProfile = if (bpm != null || vocalRisk != null) {
            TrackAudioProfile(
                bpm = bpm ?: 110.0,
                loudnessDb = loudnessDb,
                meanVocalRisk = vocalRisk ?: 0.35f,
                steady = true,
            )
        } else null,
    )

    @Test
    fun `rejects karaoke cover 8d nightcore slowed sped-up and obscure remixes in MAINSTREAM_HITS`() {
        val memory = TasteMemory()
        val directive = DjDirective(
            intentMode = DjIntentMode.EXPLICIT_THEME,
            tasteBlend = 0.1f,
            popularityTier = PopularityTier.MAINSTREAM_HITS,
            energyArc = EnergyArc(95, 170, VocalPolicy.ANY, DynamicsCurve.WAVE_PEAKS),
            retrievalQueries = listOf("Top Anime Openings"),
            anchorPicks = listOf(AnchorPick("YOASOBI", "Idol")),
            djLine = "Хиты из аниме!",
        )

        val candidates = listOf(
            cand("slop1", "Random Band", "Unravel (Karaoke Version)", popularity = 0.90),
            cand("slop2", "Cover Artist", "Idol (Acoustic Cover)", popularity = 0.90),
            cand("slop3", "8D Lab", "Gurenge (8D Audio)", popularity = 0.90),
            cand("slop4", "NC", "Blue Bird (Nightcore)", popularity = 0.90),
            cand("slop5", "Slowed", "KICK BACK (Slowed + Reverb)", popularity = 0.90),
            cand("obscure", "3Kaleki DJ", "Idol (Bedroom Bootleg Remix)", popularity = 0.10, sourceKind = CandidateSource.SEARCH_TRACK),
            cand("ok1", "YOASOBI", "Idol", popularity = 0.95, sourceKind = CandidateSource.ANCHOR_RESOLVED),
            cand("ok2", "LiSA", "Gurenge", popularity = 0.92),
            cand("ok3", "TK from Ling tosite sigure", "Unravel", popularity = 0.91),
            cand("ok4", "Kenshi Yonezu", "KICK BACK", popularity = 0.94),
            cand("ok5", "Ado", "New Genesis", popularity = 0.89),
            cand("ok6", "Creepy Nuts", "Bling-Bang-Bang-Born", popularity = 0.96),
            cand("ok7", "King Gnu", "SPECIALZ", popularity = 0.88),
            cand("ok8", "Official HIGE DANdism", "Cry Baby", popularity = 0.87),
        )

        val wave = WaveScorer.selectWave(
            candidates = candidates,
            directive = directive,
            tasteMemory = memory,
            prompt = "ОСТ популярный из аниме",
            waveSize = 8,
        )

        assertEquals(8, wave.size)
        val ids = wave.map { it.id }.toSet()
        assertFalse("Karaoke leaked", "slop1" in ids)
        assertFalse("Cover leaked", "slop2" in ids)
        assertFalse("8D leaked", "slop3" in ids)
        assertFalse("Nightcore leaked", "slop4" in ids)
        assertFalse("Slowed leaked", "slop5" in ids)
        assertFalse("Obscure zero-pop remix leaked", "obscure" in ids)
    }

    @Test
    fun `STEADY_FOCUS filters aggressive and loud vocals when softer alternatives exist`() {
        val memory = TasteMemory()
        val directive = DjDirective(
            intentMode = DjIntentMode.MOOD_ACTIVITY,
            tasteBlend = 0.6f,
            popularityTier = PopularityTier.BALANCED,
            energyArc = EnergyArc(72, 114, VocalPolicy.SOFT_VOCALS, DynamicsCurve.STEADY_FOCUS),
            retrievalQueries = listOf("chill lofi work focus"),
            anchorPicks = listOf(AnchorPick("Nujabes", "Feather")),
            djLine = "Спокойный поток под работу.",
        )

        val candidates = listOf(
            cand("loud1", "Screamo Kid", "RAGE SCREAM", popularity = 0.95, bpm = 96.0, loudnessDb = -4.0, vocalRisk = 0.92f, tags = listOf("screamo", "metalcore")),
            cand("loud2", "Phonk Lord", "DRIFT AGGRESSIVE", popularity = 0.95, bpm = 100.0, loudnessDb = -4.5, vocalRisk = 0.88f, tags = listOf("phonk")),
            cand("soft1", "Nujabes", "Feather", popularity = 0.85, bpm = 90.0, loudnessDb = -13.0, vocalRisk = 0.25f, tags = listOf("lofi", "focus")),
            cand("soft2", "Tycho", "Awake", popularity = 0.80, bpm = 94.0, loudnessDb = -14.0, vocalRisk = 0.05f, tags = listOf("ambient", "instrumental")),
            cand("soft3", "Bonobo", "Cirrus", popularity = 0.82, bpm = 100.0, loudnessDb = -12.5, vocalRisk = 0.10f, tags = listOf("instrumental")),
            cand("soft4", "Khruangbin", "White Gloves", popularity = 0.81, bpm = 86.0, loudnessDb = -13.5, vocalRisk = 0.30f, tags = listOf("chill")),
            cand("soft5", "Kiasmos", "Blurred", popularity = 0.78, bpm = 105.0, loudnessDb = -13.0, vocalRisk = 0.04f, tags = listOf("ambient")),
            cand("soft6", "Emancipator", "Soon It Will Be Cold Enough", popularity = 0.77, bpm = 92.0, loudnessDb = -14.0, vocalRisk = 0.05f, tags = listOf("chill")),
            cand("soft7", "Jinsang", "Affection", popularity = 0.76, bpm = 82.0, loudnessDb = -15.0, vocalRisk = 0.05f, tags = listOf("lofi")),
            cand("soft8", "Ólafur Arnalds", "Near Light", popularity = 0.79, bpm = 88.0, loudnessDb = -16.0, vocalRisk = 0.02f, tags = listOf("piano", "instrumental")),
        )

        val wave = WaveScorer.selectWave(
            candidates = candidates,
            directive = directive,
            tasteMemory = memory,
            prompt = "Вайбовая лёгкая музыка под работу",
            waveSize = 8,
        )

        assertEquals(8, wave.size)
        val ids = wave.map { it.id }.toSet()
        assertFalse("Aggressive vocal track must be filtered", "loud1" in ids)
        assertFalse("Loud phonk track must be filtered", "loud2" in ids)
    }

    @Test
    fun `RAMP_UP orders tracks from lower to higher BPM and energy`() {
        val memory = TasteMemory()
        val directive = DjDirective(
            intentMode = DjIntentMode.MOOD_ACTIVITY,
            tasteBlend = 0.5f,
            popularityTier = PopularityTier.MAINSTREAM_HITS,
            energyArc = EnergyArc(125, 175, VocalPolicy.ANY, DynamicsCurve.RAMP_UP),
            retrievalQueries = listOf("high energy drive"),
            anchorPicks = listOf(AnchorPick("Pendulum", "Propane Nightmares")),
            djLine = "Погнали на разгон!",
        )

        val candidates = listOf(
            cand("b170", "Pendulum", "Track 170", bpm = 170.0, loudnessDb = -6.0),
            cand("b128", "Kavinsky", "Track 128", bpm = 128.0, loudnessDb = -10.0),
            cand("b150", "DVRST", "Track 150", bpm = 150.0, loudnessDb = -7.0),
            cand("b135", "Gesaffelstein", "Track 135", bpm = 135.0, loudnessDb = -9.0),
            cand("b160", "The Prodigy", "Track 160", bpm = 160.0, loudnessDb = -6.5),
            cand("b142", "Carpenter Brut", "Track 142", bpm = 142.0, loudnessDb = -8.0),
            cand("b130", "Justice", "Track 130", bpm = 130.0, loudnessDb = -9.5),
            cand("b165", "Kordhell", "Track 165", bpm = 165.0, loudnessDb = -6.2),
        )

        val wave = WaveScorer.selectWave(
            candidates = candidates,
            directive = directive,
            tasteMemory = memory,
            prompt = "Драйв музыка",
            waveSize = 8,
        )

        assertEquals(listOf("b128", "b130", "b135", "b142", "b150", "b160", "b165", "b170"), wave.map { it.id })
    }

    @Test
    fun `enforces max 1 track per artist in any 6-track window and 7-day anti-repeat`() {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        memory.recordPlayback("played_recent", "Artist X", "Already Heard", 180_000L, 190_000L, atMs = now - 3_600_000L)

        val directive = DjDirective(
            intentMode = DjIntentMode.OPEN_FLOW,
            tasteBlend = 0.85f,
            popularityTier = PopularityTier.BALANCED,
            energyArc = EnergyArc(80, 140, VocalPolicy.ANY, DynamicsCurve.WAVE_PEAKS),
            retrievalQueries = listOf("mix"),
            anchorPicks = emptyList(),
            djLine = "Поток.",
        )

        // Heavy concentration of Artist A, plus enough other artists for valid 6-track spacing
        val candidates = listOf(
            cand("played_recent", "Artist X", "Already Heard", popularity = 0.99),
            cand("a1", "Artist A", "Song 1", popularity = 0.98),
            cand("a2", "Artist A", "Song 2", popularity = 0.97),
            cand("a3", "Artist A", "Song 3", popularity = 0.96),
            cand("b1", "Artist B", "Song B1", popularity = 0.90),
            cand("c1", "Artist C", "Song C1", popularity = 0.89),
            cand("d1", "Artist D", "Song D1", popularity = 0.88),
            cand("e1", "Artist E", "Song E1", popularity = 0.87),
            cand("f1", "Artist F", "Song F1", popularity = 0.86),
            cand("g1", "Artist G", "Song G1", popularity = 0.85),
            cand("h1", "Artist H", "Song H1", popularity = 0.84),
        )

        val wave = WaveScorer.selectWave(
            candidates = candidates,
            directive = directive,
            tasteMemory = memory,
            waveSize = 8,
            nowMs = now,
        )

        assertEquals(8, wave.size)
        assertFalse("7-day anti-repeat must block recent track", wave.any { it.id == "played_recent" })

        // Verify max 1 track per artist in EVERY window of 6 consecutive tracks
        for (start in 0..(wave.size - 6)) {
            val window = wave.subList(start, start + 6)
            val distinctArtists = window.map { it.artist.lowercase() }.toSet()
            assertEquals("Window $start..${start + 5} repeated an artist: $window", 6, distinctArtists.size)
        }

        // Now test explicit song request bypasses 7-day anti-repeat
        val explicitWave = WaveScorer.selectWave(
            candidates = candidates,
            directive = directive,
            tasteMemory = memory,
            prompt = "Already Heard",
            waveSize = 8,
            nowMs = now,
        )
        assertTrue("Explicit song request should bypass cooldown", explicitWave.any { it.id == "played_recent" })
    }

    @Test
    fun `FRANCHISE_OST relaxes single-artist window and prioritizes ALBUM_MINED tracks`() {
        val memory = TasteMemory()
        val directive = DjDirective(
            intentMode = DjIntentMode.FRANCHISE_OST,
            tasteBlend = 0f,
            popularityTier = PopularityTier.BALANCED,
            energyArc = EnergyArc(75, 165, VocalPolicy.ANY, DynamicsCurve.WAVE_PEAKS),
            retrievalQueries = listOf("Gachiakuta Original Soundtrack", "Taku Iwasaki"),
            anchorPicks = emptyList(),
            djLine = "OST Гачиакута.",
        )

        val ostTracks = (1..9).map { i ->
            cand(
                id = "ost_$i",
                artist = "Taku Iwasaki",
                title = if (i == 1) "Fiery" else "Gachiakuta Theme $i",
                popularity = 0.72,
                sourceKind = CandidateSource.ALBUM_MINED,
            )
        }
        val unrelatedOpenings = listOf(
            cand("jjk", "King Gnu", "SPECIALZ", popularity = 0.98, sourceKind = CandidateSource.PLAYLIST_MINED),
            cand("aot", "SiM", "The Rumbling", popularity = 0.97, sourceKind = CandidateSource.PLAYLIST_MINED),
            cand("tg", "TK", "Unravel", popularity = 0.96, sourceKind = CandidateSource.PLAYLIST_MINED),
        )

        val wave = WaveScorer.selectWave(
            candidates = unrelatedOpenings + ostTracks,
            directive = directive,
            tasteMemory = memory,
            prompt = "ОСТ Гачиакута",
            waveSize = 9,
        )

        assertEquals(9, wave.size)
        assertTrue("All 9 tracks should be Taku Iwasaki OST tracks", wave.all { it.artist == "Taku Iwasaki" })
        assertFalse(WaveScorer.shouldEnforceArtistWindow(directive, "ОСТ Гачиакута"))
        assertTrue(WaveScorer.shouldEnforceArtistWindow(directive.copy(intentMode = DjIntentMode.MOOD_ACTIVITY), "спокойный вайб"))
        assertFalse(WaveScorer.shouldEnforceArtistWindow(directive.copy(intentMode = DjIntentMode.ARTIST_SEED), "треки Taku Iwasaki"))
    }
}
