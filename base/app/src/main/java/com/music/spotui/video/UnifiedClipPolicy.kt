package com.music.spotui.video

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException

/**
 * Pure policy helpers for unified single-ExoPlayer (`MergingMediaSource`) YTM clip playback.
 */
object UnifiedClipPolicy {

    /**
     * Returns the constant non-negative video offset in milliseconds when a track can be played
     * through a single `ExoPlayer` via `MergingMediaSource(audioSource, [ClippingMediaSource(]videoSource[)])`.
     *
     * Returns `null` for Spotify WebView tracks, non-matching video IDs, negative offsets, or
     * multi-segment non-linear [AudioAlign.TimeMap]s (those stay on the compact follower player).
     */
    fun constantOffsetMsOrNull(
        localAudioActive: Boolean,
        localTrackYtmVideoId: String?,
        ready: ClipState.Ready,
    ): Long? {
        if (!localAudioActive || localTrackYtmVideoId.isNullOrBlank()) return null
        if (ready.trackId != "ytm:$localTrackYtmVideoId") return null
        val segments = ready.map.segments
        if (segments.size != 1) return null
        val seg = segments[0]
        if (seg.songStartMs != 0L || seg.offsetMs < 0L) return null
        return seg.offsetMs
    }

    /**
     * Pure classification of whether an error raised on a unified audio+video `ExoPlayer`
     * belongs to the merged video source so the player can detach video and keep audio playing.
     */
    fun isUnifiedVideoError(
        error: Throwable?,
        videoStreamUrl: String?,
        audioIsLocalFile: Boolean,
    ): Boolean {
        if (error == null) return false
        if (error is ExoPlaybackException) {
            if (error.type == ExoPlaybackException.TYPE_RENDERER &&
                error.rendererFormat?.sampleMimeType?.startsWith("video/") == true
            ) {
                return true
            }
            if (error.type == ExoPlaybackException.TYPE_SOURCE) {
                val httpMatch = matchesVideoHttpSource(error.sourceException, videoStreamUrl)
                if (httpMatch) return true
                if (audioIsLocalFile) return true
            }
        }
        if (error is PlaybackException) {
            when (error.errorCode) {
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> {
                    val mime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
                    if (mime == null || mime.startsWith("video/")) return true
                }
            }
        }
        if (matchesVideoHttpSource(error, videoStreamUrl)) return true
        return false
    }

    private fun matchesVideoHttpSource(error: Throwable, videoStreamUrl: String?): Boolean {
        val cleanVideoUrl = videoStreamUrl?.takeIf { it.isNotBlank() }
        return generateSequence(error) { it.cause }
            .take(8)
            .filterIsInstance<HttpDataSource.HttpDataSourceException>()
            .any { ex ->
                val spec = ex.dataSpec
                val key = spec.key.orEmpty()
                if (key.startsWith("clip_v:")) return@any true
                if (cleanVideoUrl != null && spec.uri.toString() == cleanVideoUrl) return@any true
                false
            }
    }

    /** Convenience helper matching Media3 renderer track type constants. */
    fun isVideoRendererTrackType(trackType: Int): Boolean = trackType == C.TRACK_TYPE_VIDEO
}
