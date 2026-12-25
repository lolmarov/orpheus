package com.music.spotui.di

import app.myspoti.extensions.AudioStream
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.YtmSignInRequiredException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException

/**
 * YouTube Music's sign-in/bot check keeps its typed reason from the extractor through the
 * resolver, the route helper and the player's error wrapping: the player can ask to sign in
 * instead of treating the song as missing audio and skipping it.
 */
class YtmSignInPropagationTest {
    private fun stream(url: String = "https://yt.example/ok.m4a") = AudioStream(
        url = url,
        headers = emptyMap(),
        mimeType = "audio/mp4",
        durationMs = 180_000L,
        providerId = "ytmusic",
    )

    private fun failingEngine(failure: Throwable) = YtmResolverEngine(
        hasAudioExtension = { false },
        askExtension = { _, _ -> null },
        fetchYoutube = { _, _, _ -> throw failure },
    )

    @Test
    fun wrappedSignInIsItsOwnKindNeitherNetworkNorSingleTrack() {
        val direct = YtmResolverEngine.defaultClassifyError(
            SignInConfirmNotBotException("Sign in to confirm you're not a bot"),
        ).first
        assertEquals(ResolveFailureKind.SIGN_IN_REQUIRED, direct)

        // The extractor's exception arrives wrapped before the generic IOException check runs.
        val engine = failingEngine(
            java.io.IOException(
                "metadata",
                SignInConfirmNotBotException("Sign in to confirm you're not a bot"),
            ),
        )
        val outcome = engine.resolveDetailed(YtmTrackRequest("vsignin"))
        assertEquals(ResolveFailureKind.SIGN_IN_REQUIRED, outcome.failureKind)
        assertNull(outcome.stream)
        assertFalse(outcome.isNetworkFailure)
        assertFalse(outcome.isSingleTrackFailure)
    }

    @Test
    fun typedNoAudioSurvivesPlaybackWrappingAndBothPredicatesFindIt() {
        val outcome = failingEngine(
            java.io.IOException(
                "metadata",
                SignInConfirmNotBotException("Sign in to confirm you're not a bot"),
            ),
        ).resolveDetailed(YtmTrackRequest("vsignin2"))

        val typed = runCatching { AudioRoute.streamOrYtmSignIn(outcome) }
            .exceptionOrNull() as? YtmSignInRequiredException
        assertTrue("Expected a YtmSignInRequiredException", typed != null)
        assertTrue(AudioRoute.isNoAudio(typed))
        assertTrue(AudioRoute.isYtmSignInRequired(typed))

        // The player (Media3) reports it inside its own playback error and a data-source error.
        val playback = java.io.IOException("playback", java.io.IOException("open", typed))
        assertTrue(AudioRoute.isNoAudio(playback))
        assertTrue(AudioRoute.isYtmSignInRequired(playback))
    }

    @Test
    fun unknownAndNormalOutcomesKeepTheirOldBehaviourAndMessageAloneDoesNotCount() {
        val unknown = failingEngine(
            Exception("Sign in to confirm you're not a bot"),
        ).resolveDetailed(YtmTrackRequest("vunknown"))
        assertEquals(ResolveFailureKind.UNKNOWN, unknown.failureKind)
        assertNull(AudioRoute.streamOrYtmSignIn(unknown))

        // Only the typed cause counts: the message alone classifies nothing.
        val byMessage = IllegalStateException("Sign in to confirm you're not a bot")
        assertFalse(AudioRoute.isNoAudio(byMessage))
        assertFalse(AudioRoute.isYtmSignInRequired(byMessage))

        val normal = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> stream() },
        ).resolveDetailed(YtmTrackRequest("vnormal"))
        assertEquals(ResolveFailureKind.NONE, normal.failureKind)
        assertEquals(stream().url, AudioRoute.streamOrYtmSignIn(normal)?.url)
        assertFalse(AudioRoute.isNoAudio(java.io.IOException("normal")))
        assertFalse(AudioRoute.isYtmSignInRequired(java.io.IOException("normal")))
    }
}
