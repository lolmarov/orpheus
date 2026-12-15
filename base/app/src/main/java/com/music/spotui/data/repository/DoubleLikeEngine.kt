package com.music.spotui.data.repository

import java.util.concurrent.ConcurrentHashMap

/**
 * Phases published by the hold-to-double-like gesture and displayed by the root overlay.
 */
sealed interface DoubleLikePhase {
    /** 150..550 ms hold charge (progress 0f..1f) or waiting for partner TrackMatcher resolution. */
    data class Charging(
        val progress: Float,
        val isUnlike: Boolean = false,
        val resolving: Boolean = false,
    ) : DoubleLikePhase

    /** Track was liked in both Spotify and YouTube Music. */
    data object DualLiked : DoubleLikePhase

    /** Native service succeeded, but no verified match was found in the partner service. */
    data class PartialNotFound(
        val nativeService: ServiceSource,
        val partnerService: ServiceSource,
        val writeFailed: Boolean = false,
    ) : DoubleLikePhase

    /** Already-liked track was unliked in both connected services. */
    data object DualUnliked : DoubleLikePhase
}

data class DoubleLikeRequest(
    val service: ServiceSource,
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val currentlyLiked: Boolean = false,
)

/**
 * Pure policy constants and eligibility rules for hold-to-double-like vs short-tap single-like.
 */
object DoubleLikePolicy {
    const val HOLD_ACTIVATION_MS = 150L
    const val HOLD_COMPLETE_MS = 550L
    const val HOLD_CHARGE_DURATION_MS = HOLD_COMPLETE_MS - HOLD_ACTIVATION_MS

    fun canTriggerDoubleLike(
        doubleLikeEnabled: Boolean,
        spotifyConnected: Boolean,
        ytmConnected: Boolean,
    ): Boolean = doubleLikeEnabled && spotifyConnected && ytmConnected

    fun partnerOf(service: ServiceSource): ServiceSource = when (service) {
        ServiceSource.SPOTIFY -> ServiceSource.YTM
        ServiceSource.YTM -> ServiceSource.SPOTIFY
    }

    fun cleanTrackId(service: ServiceSource, rawId: String): String = when (service) {
        ServiceSource.SPOTIFY -> rawId.trim().removePrefix("spotify:track:").takeUnless { it.contains(':') || it.contains('|') }.orEmpty()
        ServiceSource.YTM -> rawId.trim().removePrefix("ytmusic:track:").substringBefore('|').trim().takeUnless { it.contains(':') }.orEmpty()
    }
}

/**
 * Pure, dependency-injected coordinator separating single-tap native likes from explicit
 * hold-to-double-like / dual-unlike operations across Spotify and YouTube Music.
 */
class DoubleLikeEngine(
    private val likeSpotify: suspend (trackId: String, liked: Boolean) -> Boolean,
    private val likeYtm: suspend (videoId: String, title: String, artist: String, durationMs: Long, liked: Boolean) -> Boolean,
    private val fetchSpotifyTrack: suspend (trackId: String) -> MatchableTrack?,
    private val fetchYtmTrack: suspend (videoId: String) -> MatchableTrack?,
    private val searchSpotify: suspend (query: String) -> List<MatchableTrack>,
    private val searchYtm: suspend (query: String) -> List<MatchableTrack>,
) {
    private val matchedPartnerCache = ConcurrentHashMap<String, String>()

    /**
     * Short-tap contract: always likes or unlikes ONLY in [service], regardless of DoubleLikePref.
     */
    suspend fun toggleSingleLike(
        service: ServiceSource,
        trackId: String,
        title: String = "",
        artist: String = "",
        durationMs: Long = 0L,
        liked: Boolean,
    ): Boolean {
        val cleanId = DoubleLikePolicy.cleanTrackId(service, trackId)
        if (cleanId.isBlank()) return false
        return when (service) {
            ServiceSource.SPOTIFY -> likeSpotify(cleanId, liked)
            ServiceSource.YTM -> likeYtm(cleanId, title, artist, durationMs, liked)
        }
    }

    /**
     * Explicit hold gesture contract:
     * - If ![DoubleLikeRequest.currentlyLiked]: likes native track, searches partner via [TrackMatcher],
     *   and likes match too -> [DoubleLikePhase.DualLiked] or [DoubleLikePhase.PartialNotFound].
     * - If [DoubleLikeRequest.currentlyLiked]: unlikes native track and matched partner track ->
     *   [DoubleLikePhase.DualUnliked].
     */
    suspend fun performDoubleLike(request: DoubleLikeRequest): DoubleLikePhase {
        val cleanId = DoubleLikePolicy.cleanTrackId(request.service, request.trackId)
        val partner = DoubleLikePolicy.partnerOf(request.service)
        if (cleanId.isBlank()) {
            return DoubleLikePhase.PartialNotFound(request.service, partner, writeFailed = true)
        }

        val targetLiked = !request.currentlyLiked
        val nativeSaved = when (request.service) {
            ServiceSource.SPOTIFY -> likeSpotify(cleanId, targetLiked)
            ServiceSource.YTM -> likeYtm(cleanId, request.title, request.artist, request.durationMs, targetLiked)
        }

        if (!nativeSaved) return DoubleLikePhase.PartialNotFound(request.service, partner, writeFailed = true)

        val cacheKey = "${request.service.name}:$cleanId"
        val partnerId = if (!targetLiked) {
            matchedPartnerCache[cacheKey] ?: findPartnerMatchId(request, cleanId, partner)
        } else {
            findPartnerMatchId(request, cleanId, partner)
        }

        if (!targetLiked) {
            if (!partnerId.isNullOrBlank()) {
                val removed = when (partner) {
                    ServiceSource.SPOTIFY -> likeSpotify(partnerId, false)
                    ServiceSource.YTM -> likeYtm(partnerId, request.title, request.artist, request.durationMs, false)
                }
                if (!removed) return DoubleLikePhase.PartialNotFound(request.service, partner, writeFailed = true)
                matchedPartnerCache.remove(cacheKey)
                matchedPartnerCache.remove("${partner.name}:$partnerId")
            }
            return DoubleLikePhase.DualUnliked
        }

        if (partnerId.isNullOrBlank()) {
            return DoubleLikePhase.PartialNotFound(request.service, partner)
        }

        val partnerLiked = when (partner) {
            ServiceSource.SPOTIFY -> likeSpotify(partnerId, true)
            ServiceSource.YTM -> likeYtm(partnerId, request.title, request.artist, request.durationMs, true)
        }
        return if (partnerLiked) {
            matchedPartnerCache[cacheKey] = partnerId
            matchedPartnerCache["${partner.name}:$partnerId"] = cleanId
            DoubleLikePhase.DualLiked
        } else {
            DoubleLikePhase.PartialNotFound(request.service, partner, writeFailed = true)
        }
    }

    private suspend fun findPartnerMatchId(
        request: DoubleLikeRequest,
        cleanId: String,
        partner: ServiceSource,
    ): String? {
        val resolved = if (request.title.isNotBlank() && request.artist.isNotBlank()) {
            MatchableTrack(
                id = cleanId,
                title = request.title,
                artist = request.artist,
                album = request.album,
                durationMs = request.durationMs,
            )
        } else {
            when (request.service) {
                ServiceSource.SPOTIFY -> fetchSpotifyTrack(cleanId)
                ServiceSource.YTM -> fetchYtmTrack(cleanId)
            } ?: return null
        }

        val primaryArtist = resolved.artist.substringBefore(",").trim()
        val query = "${resolved.title} $primaryArtist".trim()
        if (query.isBlank()) return null

        val candidates = when (partner) {
            ServiceSource.SPOTIFY -> searchSpotify(query)
            ServiceSource.YTM -> searchYtm(query)
        }
        val best = TrackMatcher.findBestMatch(resolved, candidates) ?: return null
        return DoubleLikePolicy.cleanTrackId(partner, best.id).takeIf { it.isNotBlank() }
    }
}
