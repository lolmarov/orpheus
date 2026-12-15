package com.music.spotui.ai

import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CandidateVerifierTest {

    private fun cand(
        id: String,
        artist: String,
        title: String,
        album: String = "",
        source: CandidateSource = CandidateSource.PLAYLIST_MINED,
        service: ServiceSource = ServiceSource.SPOTIFY,
    ) = CandidateTrack(
        id = id,
        uri = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        title = title,
        artist = artist,
        album = album,
        service = service,
        playUrl = "play:$id",
        sourceKind = source,
        popularityScore = 0.80,
    )

    @Test
    fun `VerifierPrompt formats FRANCHISE_OST strict rules and valid JSON candidate list`() {
        val directive = DjDirective(
            intentMode = DjIntentMode.FRANCHISE_OST,
            tasteBlend = 0f,
            popularityTier = PopularityTier.BALANCED,
            energyArc = EnergyArc(75, 165, VocalPolicy.ANY, DynamicsCurve.WAVE_PEAKS),
            retrievalQueries = listOf("Gachiakuta OST"),
            anchorPicks = emptyList(),
            djLine = "OST Гачиакута.",
        )
        val candidates = listOf(
            cand("g1", "Taku Iwasaki", "Fiery \"Boss\" Theme", album = "Gachiakuta OST", source = CandidateSource.ALBUM_MINED),
            cand("bad1", "King Gnu", "SPECIALZ", album = "THE GREATEST UNKNOWN"),
        )
        val sys = VerifierPrompt.systemPrompt(directive)
        val usr = VerifierPrompt.userPrompt("ОСТ Гачиакута", directive, candidates)

        assertTrue("FRANCHISE_OST" in sys)
        assertTrue("меньше 8" in sys)
        assertTrue("Fiery" in usr)
        assertTrue("Gachiakuta OST" in usr)
        assertTrue("\"src\":\"ALBUM\"" in usr)
    }

    @Test
    fun `CandidateVerifierParser preserves LLM order deduplicates and falls back safely on bad JSON`() {
        val candidates = listOf(
            cand("a", "Taku Iwasaki", "Track A"),
            cand("b", "Taku Iwasaki", "Track B"),
            cand("c", "Other Artist", "Track C"),
        )

        val parsed = CandidateVerifierParser.parseVerifiedTracks(
            """```json
                {"verifiedIds": ["b", "a", "b", "unknown_id"]}
                ```""".trimIndent(),
            candidates,
        )
        assertNotNull(parsed)
        assertEquals(listOf("b", "a"), parsed!!.map { it.id })

        // Supports 1-based numeric index fallback too
        val byIndex = CandidateVerifierParser.parseVerifiedTracks("""{"ids":[3, 1]}""", candidates)
        assertEquals(listOf("c", "a"), byIndex?.map { it.id })

        // Empty or invalid returns null so caller uses deterministic fallback
        assertNull(CandidateVerifierParser.parseVerifiedTracks("""{"verifiedIds":[]}""", candidates))
        assertNull(CandidateVerifierParser.parseVerifiedTracks("""not json at all""", candidates))
        assertNull(CandidateVerifierParser.parseVerifiedTracks("""{"verifiedIds":["nonexistent"]}""", candidates))
    }

    @Test
    fun `CandidateVerifier returns null on network error and skips empty prompt`() = runBlocking {
        val failingLlm = object : LlmClient() {
            override suspend fun chatCompletionJson(
                config: AiConfig,
                systemPrompt: String,
                userPrompt: String,
            ): Result<String> = Result.failure(IOException("timeout"))
        }
        val verifier = CandidateVerifier(failingLlm)
        val config = AiConfig(AiProvider.DEEPSEEK, "https://api.deepseek.com/v1", "sk-test", "deepseek-chat")
        val directive = DjDirective(
            intentMode = DjIntentMode.MOOD_ACTIVITY,
            tasteBlend = 0.2f,
            popularityTier = PopularityTier.BALANCED,
            energyArc = EnergyArc(70, 110, VocalPolicy.SOFT_VOCALS, DynamicsCurve.STEADY_FOCUS),
            retrievalQueries = listOf("chill ambient"),
            anchorPicks = emptyList(),
            djLine = "Спокойный вайб.",
        )
        val candidates = listOf(cand("c1", "Tycho", "Awake"))

        assertTrue(verifier.verifyAndRerank(config, "спокойный вайб", directive, candidates) is VerificationResult.Unavailable)
        assertTrue(verifier.verifyAndRerank(config, "   ", directive, candidates) is VerificationResult.Unavailable)
        assertFalse(candidates.isEmpty())
    }
}
