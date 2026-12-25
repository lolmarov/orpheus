package com.music.spotui.di

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import com.music.spotui.data.local.LocalTrack
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class UnifiedMediaSourceFactoryTest {
    @Test fun changingVideoRequiresARealSourceReplacementEvenAtTheSameAudioUri() {
        val delegate = DefaultMediaSourceFactory(DefaultDataSource.Factory(RuntimeEnvironment.getApplication()))
        val audio = MediaItem.fromUri("https://media.example/song.m4a")
        fun withVideo(quality: Int): MediaItem {
            val video = "https://media.example/video-$quality.mp4"
            val spec = LocalPlayer.UnifiedClipSpec("ytm:track", video, video, 0, Any()) {
                delegate.createMediaSource(MediaItem.fromUri(video))
            }
            return audio.buildUpon().setTag(spec).build()
        }
        val clip = withVideo(480)
        // Reproduces the original optimisation on the actual Media3 implementation.
        assertTrue(delegate.createMediaSource(audio).canUpdateMediaItem(clip))
        val factory = LocalPlayer.UnifiedMediaSourceFactory(delegate)
        val plain = factory.createMediaSource(audio)
        assertTrue(plain.canUpdateMediaItem(audio.buildUpon().setMediaId("metadata").build()))
        assertFalse(plain.canUpdateMediaItem(clip))
        val merged = factory.createMediaSource(clip)
        assertTrue(merged is MergingMediaSource)
        assertTrue(merged.canUpdateMediaItem(clip))
        assertFalse(merged.canUpdateMediaItem(audio))
        assertFalse(merged.canUpdateMediaItem(withVideo(720)))
    }

    @Test fun coldUnifiedAttachReturnsPlayerBeforeActiveUnifiedClipIsSetAndChecksTrackKey() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        val exoField = LocalPlayer::class.java.getDeclaredField("exo").apply { isAccessible = true }
        val activeClipField = LocalPlayer::class.java.getDeclaredField("activeUnifiedClip").apply { isAccessible = true }
        val tracksField = LocalPlayer::class.java.getDeclaredField("tracks").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val tracks = tracksField.get(LocalPlayer) as MutableList<LocalTrack>
        val prevExo = exoField.get(LocalPlayer)
        val prevClip = activeClipField.get(LocalPlayer)
        val prevActive = LocalPlayer.active.value
        val prevTracks = tracks.toList()
        try {
            val track = LocalTrack(
                id = 1L,
                uri = Uri.parse("ytmusic://track/OWDcn7hl16A"),
                title = "Track",
                artist = "Artist",
                album = "",
                durationMs = 180_000L,
                artUri = Uri.EMPTY,
                catalogKey = "ytm:OWDcn7hl16A",
            )
            tracks.clear()
            tracks.add(track)
            exoField.set(LocalPlayer, player)
            activeClipField.set(LocalPlayer, null)
            LocalPlayer.active.value = true

            // Existing helper remains null before attach (prevents callers from assuming active clip).
            assertNull(LocalPlayer.exoPlayerForUnifiedVideo())
            // Cold-attach helper MUST succeed for the matching track so attachUnifiedClip can run.
            assertSame(player, LocalPlayer.exoPlayerForUnifiedAttach("ytm:OWDcn7hl16A"))
            // Mismatched trackKey and inactive state are rejected.
            assertNull(LocalPlayer.exoPlayerForUnifiedAttach("ytm:OTHERID1234"))
            LocalPlayer.active.value = false
            assertNull(LocalPlayer.exoPlayerForUnifiedAttach("ytm:OWDcn7hl16A"))
        } finally {
            LocalPlayer.active.value = prevActive
            activeClipField.set(LocalPlayer, prevClip)
            exoField.set(LocalPlayer, prevExo)
            tracks.clear()
            tracks.addAll(prevTracks)
            player.release()
        }
    }
}
