package com.music.spotui.data.offline

/**
 * Whether a song picked in a list plays from the phone (the downloaded file) or from the Web Player.
 *
 * Offline, or with the data saver on mobile data, the Web Player cannot stream: the list's
 * downloaded songs play. Online, a downloaded song also plays from its file (the one
 * the user chose to keep) as long as the whole list is on the phone: the local queue holds only
 * downloaded songs, so a list that is only partly downloaded would lose the others, and it keeps
 * streaming from Spotify's own queue.
 */
object LocalPlayPlan {
    fun <T> ytmQueue(ordered: List<T>, networkBlocked: Boolean, downloaded: (T) -> Boolean): List<T> =
        if (networkBlocked) ordered.filter(downloaded) else ordered


    /**
     * The ids to play locally, in play order, or null when the Web Player plays.
     * [ordered]: the list's track ids in the order to play them; [complete]: the whole list is loaded.
     */
    fun localIds(
        ordered: List<String>,
        picked: String,
        complete: Boolean,
        offline: Boolean,
        dataSaver: Boolean,
        isDownloaded: (String) -> Boolean,
    ): List<String>? {
        if (!isDownloaded(picked)) return null
        val ids = ordered.filter { it.isNotBlank() }.distinct()
        val downloaded = (ids.filter(isDownloaded) + listOf(picked).filter(isDownloaded)).distinct()
        if (downloaded.isEmpty()) return null
        if (offline || dataSaver) return downloaded
        return if (complete && ids.isNotEmpty() && downloaded.size == ids.size && picked in ids) downloaded else null
    }

    /** Outcome of resolving how a tapped track in a playlist should start. */
    sealed interface ToggleOutcome {
        /** Play only [downloadedIds] locally (network lost or Data Saver active). */
        data class OfflineOnly(val downloadedIds: List<String>) : ToggleOutcome

        /** Requested track is not downloaded and device has no connectivity. */
        data object UnavailableOffline : ToggleOutcome

        /**
         * Playlist is set to Offline while online: downloaded tracks play locally via hybrid
         * ordering, and non-downloaded tracks play online seamlessly.
         */
        data object HybridOfflinePreferred : ToggleOutcome

        /** Playlist is set to Online while online: play via standard online path. */
        data object OnlineStream : ToggleOutcome
    }

    fun planForToggle(
        ordered: List<String>,
        picked: String,
        offline: Boolean,
        dataSaver: Boolean,
        preferOffline: Boolean,
        isDownloaded: (String) -> Boolean,
    ): ToggleOutcome {
        if (offline || dataSaver) {
            if (!isDownloaded(picked)) return ToggleOutcome.UnavailableOffline
            val downloaded = (ordered.filter { it.isNotBlank() }.distinct().filter(isDownloaded) + listOf(picked)).distinct()
            return if (downloaded.isEmpty()) ToggleOutcome.UnavailableOffline else ToggleOutcome.OfflineOnly(downloaded)
        }
        return if (preferOffline) ToggleOutcome.HybridOfflinePreferred else ToggleOutcome.OnlineStream
    }
}
