package com.music.spotui

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import android.os.Looper
import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.ai.AiProvider
import com.music.spotui.ai.TasteMemory
import com.music.spotui.ai.TasteMemoryStore
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.AndroidBackupStorageAdapter
import com.music.spotui.data.preferences.BackupResult
import com.music.spotui.data.preferences.DoubleLikePref
import com.music.spotui.data.preferences.HiddenSong
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.data.preferences.HubFeedPrefs
import com.music.spotui.data.preferences.OrpheusBackupArchive
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.data.preferences.ScrubberStyle
import com.music.spotui.data.preferences.ScrubberStylePref
import com.music.spotui.data.preferences.SettingsBackup
import com.music.spotui.data.preferences.SettingsBackupSnapshot
import com.music.spotui.data.repository.ServiceSource
import org.robolectric.Shadows
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
// Storage tests only need a Context. Starting MyspotiApplication here also starts
// NetworkMonitor, whose process-wide reachability state leaks into downloader tests.
@Config(sdk = [35], application = android.app.Application::class)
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

    @Test
    fun failedRestorePreservesLocalOllamaAiBaseUrlOnRollback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graphApp = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        graphApp.isAccessible = true
        graphApp.set(com.music.spotui.di.Graph, context as android.app.Application)
        ListenHistory.init(context)
        ListenHistory.claim("rollback-url-profile")

        val localUrl = "http://192.168.1.50:11434/v1"
        val originalAi = AiConfig(
            provider = AiProvider.CUSTOM,
            baseUrl = localUrl,
            apiKey = "sk-local-keep",
            modelId = "llama3",
        )
        AiConfigStore.save(context, originalAi)

        val djFile = File(context.filesDir, TasteMemoryStore.fileNameForProfile("rollback-url-profile"))
        val blockingTmpDir = File(djFile.parentFile, "${djFile.name}.tmp")
        blockingTmpDir.deleteRecursively()
        blockingTmpDir.mkdirs()

        try {
            val incoming = OrpheusBackupArchive(
                exportedAtMs = 1_770_000_000_000L,
                profileId = "rollback-url-profile",
                settings = SettingsBackupSnapshot(
                    version = "0.4.0-alpha",
                    doubleLike = false,
                    canvasAndClips = false,
                    downloadQuality = "FLAC",
                    downloadSource = "AUTO",
                    lyricTranslateLang = "ru",
                    lyricsLargeFont = false,
                    lyricsWordSync = true,
                    lyricsExtraSources = true,
                    scrubberStyle = "WAVE_96",
                    collageStyle = "MOSAIC_5",
                    appLanguage = "ru",
                    aiProvider = "openai",
                    aiBaseUrl = "https://api.openai.com/v1",
                    aiModelId = "gpt-4o-mini",
                ),
                djSignalsJson = """{"artists":{}}""",
            )
            val raw = SettingsBackup.archiveToJson(incoming)
            val preview = (SettingsBackup.inspectBackup(raw, null, emptySet(), "rollback-url-profile") as BackupResult.Success).value

            val result = SettingsBackup.restoreFromPreview(preview, AndroidBackupStorageAdapter(context))
            assertTrue("Expected failure when tmp path is a directory, got $result", result is BackupResult.Error)

            val afterRollback = AiConfigStore.current(context)
            assertEquals("Local AI URL must survive failed restore rollback", localUrl, afterRollback.baseUrl)
            assertEquals(AiProvider.CUSTOM, afterRollback.provider)
            assertEquals("sk-local-keep", afterRollback.apiKey)
            assertEquals("llama3", afterRollback.modelId)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        } finally {
            blockingTmpDir.deleteRecursively()
            djFile.delete()
        }
    }

    @Test
    fun writeSettingsAndHiddenSongsOnBackgroundThreadDeferUiStateToMainAndSkipAppLanguage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graphApp = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        graphApp.isAccessible = true
        graphApp.set(com.music.spotui.di.Graph, context as android.app.Application)

        DoubleLikePref.set(context, true)
        ScrubberStylePref.set(context, ScrubberStyle.WAVE_96)
        HiddenSongs.replaceAll(context, emptyList())

        val storage = AndroidBackupStorageAdapter(context)
        val snapshot = SettingsBackupSnapshot(
            version = "0.4.0-alpha",
            doubleLike = false,
            canvasAndClips = true,
            downloadQuality = "FLAC",
            downloadSource = "AUTO",
            lyricTranslateLang = "ru",
            lyricsLargeFont = true,
            lyricsWordSync = true,
            lyricsExtraSources = true,
            scrubberStyle = "CLEAN_RAIL",
            collageStyle = "GALLERY_6",
            appLanguage = "ru",
            aiProvider = "openai",
            aiBaseUrl = "https://api.openai.com/v1",
            aiModelId = "gpt-4o-mini",
        )
        val restoredSongs = listOf(HiddenSong("bg-1", "BG Track", "BG Artist", ""))

        val exec = Executors.newSingleThreadExecutor()
        try {
            val future = exec.submit {
                storage.writeSettings(snapshot)
                storage.writeHiddenSongs(restoredSongs)
            }
            future.get(5, TimeUnit.SECONDS)
        } finally {
            exec.shutdownNow()
        }

        // Before Main drains queued runnables, Compose state holders were NOT mutated off-Main.
        assertTrue("DoubleLikePref must not be mutated off-Main", DoubleLikePref.on)
        assertEquals("ScrubberStylePref must not be mutated off-Main", ScrubberStyle.WAVE_96, ScrubberStylePref.style)
        assertTrue("HiddenSongs Compose state must not be mutated off-Main", HiddenSongs.songs.isEmpty())
        // Underlying SharedPreferences are already persisted synchronously on IO.
        assertEquals(restoredSongs, storage.readHiddenSongs())

        // Once Main looper runs, Compose state holders update cleanly on Main.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(DoubleLikePref.on)
        assertEquals(ScrubberStyle.CLEAN_RAIL, ScrubberStylePref.style)
        assertEquals(restoredSongs, HiddenSongs.songs)

        // applyRestoredLanguageIfChanged applies only when tag differs.
        val applied = mutableListOf<String>()
        assertFalse(
            SettingsBackup.applyRestoredLanguageIfChanged(
                context = context,
                desiredTag = "ru",
                currentTagProvider = { "ru" },
                applier = { _, tag -> applied += tag },
            ),
        )
        assertTrue(applied.isEmpty())
        assertTrue(
            SettingsBackup.applyRestoredLanguageIfChanged(
                context = context,
                desiredTag = "ru",
                currentTagProvider = { "en" },
                applier = { _, tag -> applied += tag },
            ),
        )
        assertEquals(listOf("ru"), applied)
    }
}
