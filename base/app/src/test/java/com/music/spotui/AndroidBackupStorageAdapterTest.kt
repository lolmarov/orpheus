package com.music.spotui

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.music.spotui.ai.TasteMemory
import com.music.spotui.ai.TasteMemoryStore
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.AndroidBackupStorageAdapter
import com.music.spotui.data.preferences.HiddenSong
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.data.preferences.HubFeedPrefs
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidBackupStorageAdapterTest {
    @Test
    fun restoredSignalsReloadAnAlreadyOpenedMemory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.claim("reload-test-profile")
        val temporary = File(context.filesDir, "taste-restore-test.json")
        val profile = File(context.filesDir, "taste_memory_reload-test-profile.json")
        profile.delete()
        try {
            val incoming = TasteMemory(storageFile = temporary)
            incoming.dismissIdeaTopic("restored-topic")
            val opened = TasteMemoryStore.forProfile("reload-test-profile", context)
            AndroidBackupStorageAdapter(context).writeDjSignalsJson(temporary.readText())
            assertEquals(true, opened.isTopicDismissed("restored-topic"))
        } finally {
            temporary.delete()
            profile.delete()
        }
    }
    @Test
    fun djSignalsUseCurrentProfileFileWithoutTouchingDefault() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ListenHistory.init(context)
        ListenHistory.claim("transfer-test-profile")
        val defaultFile = File(context.filesDir, "taste_memory.json")
        val profileFile = File(context.filesDir, "taste_memory_transfer-test-profile.json")
        defaultFile.writeText("default")
        profileFile.writeText("profile")
        try {
            val storage = AndroidBackupStorageAdapter(context)
            assertEquals("profile", storage.readDjSignalsJson())
            storage.writeDjSignalsJson("restored")
            assertEquals("restored", profileFile.readText())
            assertEquals("default", defaultFile.readText())
        } finally {
            defaultFile.delete()
            profileFile.delete()
        }
    }

    @Test
    fun writePinnedShelvesUpdatesInMemoryHubFeedPrefsImmediately() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = AndroidBackupStorageAdapter(context)
        val initial = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "focus", "Focus"))
        val restored = listOf(
            PinnedShelfRef(ServiceSource.YTM, "chill", "Chill"),
            PinnedShelfRef(ServiceSource.SPOTIFY, "workout", "Workout"),
        )
        HubFeedPrefs.add(context, initial.first())
        assertEquals(initial, HubFeedPrefs.pinned.value)

        storage.writePinnedShelves(restored)

        assertEquals(restored, HubFeedPrefs.pinned.value)
        assertEquals(restored, storage.readPinnedShelves())

        // External write + reload refreshes in-memory flow.
        HubFeedPrefs.replaceAll(context, initial)
        assertEquals(initial, HubFeedPrefs.pinned.value)
        context.getSharedPreferences("hub_feed_prefs", Context.MODE_PRIVATE)
            .edit().putString("pinned_shelves_v1", "[]").commit()
        HubFeedPrefs.reload(context)
        assertEquals(emptyList<PinnedShelfRef>(), HubFeedPrefs.pinned.value)
    }

    @Test
    fun writeHiddenSongsUpdatesInMemoryHiddenSongsImmediately() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = AndroidBackupStorageAdapter(context)
        val initial = listOf(HiddenSong("trk-initial", "Initial", "Artist 0", ""))
        val restored = listOf(
            HiddenSong("trk-restored-1", "Track One", "Artist A", "https://img/1"),
            HiddenSong("trk-restored-2", "Track Two", "Artist B", "https://img/2"),
        )
        // Ensure HiddenSongs singleton is already loaded with initial state before backup restore.
        HiddenSongs.replaceAll(context, initial)
        assertEquals(initial, HiddenSongs.songs)
        assertTrue(HiddenSongs.isHidden("trk-initial"))

        storage.writeHiddenSongs(restored)

        assertEquals(restored, HiddenSongs.songs)
        assertFalse(HiddenSongs.isHidden("trk-initial"))
        assertTrue(HiddenSongs.isHidden("trk-restored-1"))
        assertTrue(HiddenSongs.isHidden("trk-restored-2"))
        assertFalse(HiddenSongs.isHidden("trk-other"))
        assertEquals(restored, storage.readHiddenSongs())

        // External write + reload refreshes in-memory state.
        context.getSharedPreferences("HiddenSongs", Context.MODE_PRIVATE)
            .edit().putString("songs", "[]").commit()
        HiddenSongs.reload(context)
        assertEquals(emptyList<HiddenSong>(), HiddenSongs.songs)
        assertFalse(HiddenSongs.isHidden("trk-restored-1"))
    }
}
