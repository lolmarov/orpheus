package com.music.spotui.data.offline

/**
 * What plays when a song is picked in a list: the phone's own file, Spotify's stream, or nothing.
 *
 * Offline, or with the data saver on mobile data, the Web Player cannot stream at all: the songs
 * of the list that are on the phone play, from the list itself (no need to open Downloaded). A
 * song that is not on the phone cannot play there; rather than a silent attempt the app moves on
 * to the nearest downloaded song of the same list and says that it did.
 *
 * Online everything streams, so the list is never cut down to its downloaded part; files play
 * only when the whole list is on the phone, where nothing is lost by it.
 */
object LocalPlayPlan {

    sealed interface Choice {
        /**
         * The songs of the list that are on the phone, in the order the list plays them.
         * [startId]: the song to start with — the picked one, or the nearest downloaded one when
         * it was not on the phone; [skipped]: the picked song was not on the phone.
         */
        data class FromPhone(val ids: List<String>, val startId: String, val skipped: Boolean) : Choice

        /** Nothing to play at all: the picked song is not on the phone and the list has none. */
        data object NotDownloaded : Choice

        /** Spotify's own queue plays the whole list. */
        data object FromSpotify : Choice
    }

    /**
     * [ordered]: the list's track ids in the order to play them; [complete]: the whole list is
     * loaded; [picked]: the id that was tapped.
     */
    fun choose(
        ordered: List<String>,
        picked: String,
        complete: Boolean,
        offline: Boolean,
        dataSaver: Boolean,
        isDownloaded: (String) -> Boolean,
    ): Choice {
        val ids = ordered.filter { it.isNotBlank() }.distinct()
        val onPhone = ids.filter(isDownloaded)
        val pickedOnPhone = isDownloaded(picked)
        // Data saver on mobile data counts as no connection: the stream is not allowed there.
        if (offline || dataSaver) {
            if (onPhone.isEmpty()) return Choice.NotDownloaded
            if (pickedOnPhone) return Choice.FromPhone(onPhone, picked, skipped = false)
            return Choice.FromPhone(onPhone, nearest(onPhone, picked, ids), skipped = true)
        }
        if (!pickedOnPhone || onPhone.isEmpty()) return Choice.FromSpotify
        // Online the local queue holds only downloaded songs, so a list that is only partly
        // downloaded would lose the rest: stream it instead, and play files only when it is whole.
        return if (complete && onPhone.size == ids.size) {
            Choice.FromPhone(onPhone, picked, skipped = false)
        } else {
            Choice.FromSpotify
        }
    }

    /**
     * The downloaded song to start with when [picked] is not one: the first one after it in the
     * list, else the last one before it — so a tap in the middle of a list never jumps to the top.
     */
    private fun nearest(onPhone: List<String>, picked: String, ids: List<String>): String {
        val at = ids.indexOf(picked)
        if (at >= 0) {
            val after = ids.drop(at + 1).firstOrNull { it in onPhone }
            if (after != null) return after
            val before = ids.take(at).lastOrNull { it in onPhone }
            if (before != null) return before
        }
        return onPhone.first()
    }
}
