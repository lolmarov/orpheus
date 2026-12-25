package com.music.spotui.di

import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import org.junit.Assert.assertFalse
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
}
