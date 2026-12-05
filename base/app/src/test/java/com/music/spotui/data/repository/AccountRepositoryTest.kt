package com.music.spotui.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountRepositoryTest {

    @Test
    fun `hasAnyAccount is true only when at least one service is connected`() {
        assertFalse(AccountStatus().hasAnyAccount)
        assertTrue(AccountStatus(spotifyConnected = true).hasAnyAccount)
        assertTrue(AccountStatus(ytmConnected = true).hasAnyAccount)
        assertTrue(AccountStatus(spotifyConnected = true, ytmConnected = true).hasAnyAccount)
    }

    @Test
    fun `state store tracks independent connect and disconnect for Spotify and YouTube Music`() {
        val store = AccountStateStore()
        assertFalse(store.status.value.hasAnyAccount)

        store.setSpotify(connected = true, user = "Mark")
        assertTrue(store.status.value.spotifyConnected)
        assertFalse(store.status.value.ytmConnected)
        assertEquals("Mark", store.status.value.spotifyUser)
        assertTrue(store.status.value.hasAnyAccount)

        store.setYtm(connected = true, user = "@mark_ytm")
        assertTrue(store.status.value.spotifyConnected)
        assertTrue(store.status.value.ytmConnected)
        assertEquals("Mark", store.status.value.spotifyUser)
        assertEquals("@mark_ytm", store.status.value.ytmUser)
        assertTrue(store.status.value.hasAnyAccount)

        // Disconnecting Spotify leaves YTM intact and keeps hasAnyAccount = true.
        store.setSpotify(connected = false)
        assertFalse(store.status.value.spotifyConnected)
        assertNull(store.status.value.spotifyUser)
        assertTrue(store.status.value.ytmConnected)
        assertEquals("@mark_ytm", store.status.value.ytmUser)
        assertTrue(store.status.value.hasAnyAccount)

        // Disconnecting YTM locks the mandatory gate again.
        store.setYtm(connected = false)
        assertFalse(store.status.value.ytmConnected)
        assertNull(store.status.value.ytmUser)
        assertFalse(store.status.value.hasAnyAccount)
    }

    @Test
    fun `resolving user name updates only when service is connected and preserves existing on blank`() {
        val store = AccountStateStore()

        // Ignored when Spotify is disconnected.
        store.setSpotifyUser("Ghost")
        assertNull(store.status.value.spotifyUser)

        store.setSpotify(connected = true, user = "Alex")
        store.setSpotifyUser("   ")
        assertEquals("Alex", store.status.value.spotifyUser)

        store.setSpotifyUser("AlexUpdated")
        assertEquals("AlexUpdated", store.status.value.spotifyUser)
    }

    @Test
    fun `reset restores persisted startup state cleanly`() {
        val store = AccountStateStore()
        store.reset(
            AccountStatus(
                spotifyConnected = false,
                ytmConnected = true,
                spotifyUser = null,
                ytmUser = "@orpheus",
            ),
        )
        assertFalse(store.status.value.spotifyConnected)
        assertTrue(store.status.value.ytmConnected)
        assertEquals("@orpheus", store.status.value.ytmUser)
        assertTrue(store.status.value.hasAnyAccount)
    }
}
