package com.music.spotui

import app.myspoti.engine.BuildConfig
import com.music.spotui.data.local.EntryContext
import com.music.spotui.data.local.GenreSource
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.PlaybackDelivery
import com.music.spotui.data.preferences.BackupResult
import com.music.spotui.data.preferences.BackupStorageAdapter
import com.music.spotui.data.preferences.HiddenSong
import com.music.spotui.data.preferences.OrpheusBackupArchive
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.data.preferences.SettingsBackup
import com.music.spotui.data.preferences.SettingsBackupSnapshot
import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SettingsBackupTest {

    private inner class InMemoryBackupStorage(
        var profileId: String = "profile-1",
        var settings: SettingsBackupSnapshot = sampleSettings(),
        var pinnedShelves: List<PinnedShelfRef> = emptyList(),
        var hiddenThemes: List<String> = emptyList(),
        var hiddenSongs: List<HiddenSong> = emptyList(),
        var events: List<ListeningEvent> = emptyList(),
        var djSignalsJson: String? = null,
        var failOnStep: String? = null,
    ) : BackupStorageAdapter {
        override fun currentProfileId(): String = profileId
        override fun readSettings(): SettingsBackupSnapshot = settings
        override fun writeSettings(snapshot: SettingsBackupSnapshot) {
            if (failOnStep == "settings") throw IllegalStateException("disk full on settings")
            settings = snapshot
        }

        override fun readPinnedShelves(): List<PinnedShelfRef> = pinnedShelves
        override fun writePinnedShelves(shelves: List<PinnedShelfRef>) {
            if (failOnStep == "shelves") throw IllegalStateException("disk full on shelves")
            pinnedShelves = shelves
        }

        override fun readHiddenThemes(): List<String> = hiddenThemes
        override fun writeHiddenThemes(themes: List<String>) {
            if (failOnStep == "themes") throw IllegalStateException("disk full on themes")
            hiddenThemes = themes
        }

        override fun readHiddenSongs(): List<HiddenSong> = hiddenSongs
        override fun writeHiddenSongs(songs: List<HiddenSong>) {
            if (failOnStep == "hiddenSongs") throw IllegalStateException("disk full on hiddenSongs")
            hiddenSongs = songs
        }

        override fun readListeningEvents(): List<ListeningEvent> = events
        override fun writeListeningEvents(events: List<ListeningEvent>) {
            if (failOnStep == "events") throw IllegalStateException("disk full on events")
            this.events = events
        }

        override fun readDjSignalsJson(): String? = djSignalsJson
        override fun writeDjSignalsJson(raw: String?) {
            if (failOnStep == "djSignals") throw IllegalStateException("disk full on djSignals")
            djSignalsJson = raw
        }
    }

    private fun sampleSettings(aiBaseUrl: String = "https://api.openai.com/v1") = SettingsBackupSnapshot(
        version = BuildConfig.VERSION_NAME,
        schemaVersion = SettingsBackup.CURRENT_SCHEMA_VERSION,
        doubleLike = true,
        canvasAndClips = true,
        downloadQuality = "FLAC",
        downloadSource = "AUTO",
        lyricTranslateLang = "ru",
        lyricsLargeFont = true,
        lyricsWordSync = true,
        lyricsExtraSources = true,
        scrubberStyle = "WAVE_96",
        collageStyle = "MOSAIC_5",
        appLanguage = "ru",
        aiProvider = "openai",
        aiBaseUrl = aiBaseUrl,
        aiModelId = "gpt-4o-mini",
    )

    private fun event(id: String, day: String, mins: Long, profileId: String = "profile-1"): ListeningEvent {
        val startMs = LocalDate.parse(day).atTime(12, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        return ListeningEvent(
            eventId = id,
            profileId = profileId,
            trackKey = "spotify:track:$id",
            title = "Song $id",
            artist = "Artist $id",
            artists = listOf("Artist $id"),
            album = "Album $id",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE,
            offline = false,
            startedAtMs = startMs,
            endedAtMs = startMs + mins * 60_000L,
            localDate = day,
            startHour = 12,
            zoneId = "UTC",
            durationMs = mins * 60_000L,
            playedMs = mins * 60_000L,
            completed90 = true,
            entryContext = EntryContext.AI_DJ,
            genre = "Electronic",
            genreSource = GenreSource.TRACK_METADATA,
        )
    }

    @Test
    fun restoringAnotherProfileMakesEventsVisibleToTargetAndStaysIdempotent() {
        val source = InMemoryBackupStorage(profileId = "source", events = listOf(event("portable", "2025-05-10", 4, "source")))
        val target = InMemoryBackupStorage(profileId = "target", events = listOf(event("other", "2025-05-11", 4, "other")))
        val raw = SettingsBackup.exportToString(source, password = null, nowMs = 1_770_000_000_000L)
        fun restore(): Int {
            val inspected = SettingsBackup.inspectBackup(raw, null, target.events.map { it.eventId }.toSet(), target.profileId)
            val preview = (inspected as BackupResult.Success).value
            return (SettingsBackup.restoreFromPreview(preview, target) as BackupResult.Success).value
        }
        assertEquals(1, restore())
        assertEquals("target", target.events.single { it.eventId == "portable" }.profileId)
        assertEquals("other", target.events.single { it.eventId == "other" }.profileId)
        assertEquals(0, restore())
    }

    @Test
    fun backupUsesBuildConfigVersionAndSchemaVersionAndExcludesSecretsAndPrivateUrls() {
        val storage = InMemoryBackupStorage(
            settings = sampleSettings(aiBaseUrl = "http://user:secret@192.168.1.50:8080/v1?api_key=sk-123"),
            pinnedShelves = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "focus", "Focus")),
            hiddenThemes = listOf("theme_country", "theme_kids"),
            events = listOf(event("e1", "2025-05-10", 4), event("e2", "2026-01-12", 5)),
            djSignalsJson = """{"artists":{"daft punk":{"displayName":"Daft Punk","passiveScore":4.5}},"apiKey":"sk-LEAK","token":"tok-LEAK"}""",
        )

        val archive = SettingsBackup.createArchive(storage, nowMs = 1_770_000_000_000L)
        assertEquals(BuildConfig.VERSION_NAME, archive.appVersion)
        assertEquals(SettingsBackup.CURRENT_SCHEMA_VERSION, archive.schemaVersion)
        assertFalse(archive.appVersion == "0.3.6-alpha")

        val json = SettingsBackup.archiveToJson(archive)
        assertFalse("Private URL must be stripped", json.contains("192.168.1.50"))
        assertFalse("Credentials must never appear", json.contains("secret"))
        assertFalse("API key must never appear", json.contains("sk-123"))
        assertFalse("Leaked secret key in DJ JSON must be stripped", json.contains("sk-LEAK"))
        assertFalse("Leaked token in DJ JSON must be stripped", json.contains("tok-LEAK"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://my-box.tail123.ts.net/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("http://100.64.1.2:9000/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("http://localhost:11434/v1"))
        assertEquals("https://api.openai.com/v1", SettingsBackup.sanitizeExportUrl("https://api.openai.com/v1"))
    }

    @Test
    fun sanitizeExportUrlRejectsIpv6AndNonStandardIpv4AndPrivateLiterals() {
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://[fd00::1]/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://[::ffff:127.0.0.1]/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://[fe80::1]/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://2130706433/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://0x7f000001/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://127.1/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://0177.0.0.1/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://ollama.local/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("https://my-box.tail123.ts.net/v1"))
        assertEquals("", SettingsBackup.sanitizeExportUrl("http://192.168.1.50:11434/v1"))
        assertEquals("https://api.openai.com/v1", SettingsBackup.sanitizeExportUrl("https://api.openai.com/v1"))
    }

    @Test
    fun encryptedArchiveRoundTripWrongPasswordAndCorruptArchiveHandling() {
        val source = InMemoryBackupStorage(
            settings = sampleSettings(),
            pinnedShelves = listOf(PinnedShelfRef(ServiceSource.YTM, "chill", "Chill")),
            hiddenThemes = listOf("theme_sleep"),
            events = listOf(event("e1", "2024-06-01", 3), event("e2", "2025-11-20", 6)),
            djSignalsJson = """{"artists":{"gorillaz":{"displayName":"Gorillaz","passiveScore":5.0}}}""",
        )
        val rawEncrypted = SettingsBackup.exportToString(source, password = "correct-horse-battery".toCharArray(), nowMs = 1_770_000_000_000L)
        assertTrue(SettingsBackup.isEncryptedArchive(rawEncrypted))
        assertFalse("Ciphertext must not leak plaintext track titles", rawEncrypted.contains("Song e1"))
        assertFalse("Ciphertext must not leak plaintext artist names", rawEncrypted.contains("Gorillaz"))

        // Wrong password fails cleanly without touching target storage
        val target = InMemoryBackupStorage(profileId = "profile-1", events = listOf(event("keep", "2026-02-01", 2)))
        val wrongPw = SettingsBackup.inspectBackup(
            raw = rawEncrypted,
            password = "wrong-password".toCharArray(),
            existingEventIds = setOf("keep"),
            currentProfileId = "profile-1",
        )
        assertTrue(wrongPw is BackupResult.WrongPassword)

        // Corrupt / tampered ciphertext fails cleanly (GCM tag mismatch or corrupt Base64)
        val envObj = org.json.JSONObject(rawEncrypted)
        val origCt = envObj.getString("ciphertext")
        val flipped = (if (origCt.first() == 'A') "B" else "A") + origCt.drop(1)
        envObj.put("ciphertext", flipped)
        val tampered = envObj.toString()
        val corrupt = SettingsBackup.inspectBackup(
            raw = tampered,
            password = "correct-horse-battery".toCharArray(),
            existingEventIds = emptySet(),
            currentProfileId = "profile-1",
        )
        assertTrue("Expected WrongPassword or CorruptArchive, got $corrupt", corrupt is BackupResult.WrongPassword || corrupt is BackupResult.CorruptArchive)

        // Password required when encrypted archive inspected without password
        val pwReq = SettingsBackup.inspectBackup(rawEncrypted, null, emptySet(), "profile-1")
        assertTrue(pwReq is BackupResult.PasswordRequired)

        val garbage = SettingsBackup.inspectBackup("{not valid json", null, emptySet(), "profile-1")
        assertTrue(garbage is BackupResult.CorruptArchive)

        // Correct password -> accurate ImportPreview + clean restore
        val previewRes = SettingsBackup.inspectBackup(
            raw = rawEncrypted,
            password = "correct-horse-battery".toCharArray(),
            existingEventIds = setOf("keep"),
            currentProfileId = "profile-1",
        )
        assertTrue(previewRes is BackupResult.Success)
        val preview = (previewRes as BackupResult.Success).value
        assertEquals(listOf(2025, 2024), preview.yearsCovered)
        assertEquals(2, preview.newEventsCount)
        assertEquals(0, preview.duplicateEventsCount)
        assertFalse(preview.isLegacySettingsOnly)
        assertNull(preview.partialWarning)

        val restored = SettingsBackup.restoreFromPreview(preview, target)
        assertTrue(restored is BackupResult.Success)
        assertEquals(3, target.events.size) // keep + e1 + e2
        assertEquals(listOf("theme_sleep"), target.hiddenThemes)
        assertEquals(1, target.pinnedShelves.size)
        assertNotNull(target.djSignalsJson)
        val emptyTaste = preview.copy(archive = preview.archive.copy(djSignalsJson = null))
        assertTrue(SettingsBackup.restoreFromPreview(emptyTaste, target) is BackupResult.Success)
        assertNull(target.djSignalsJson)
    }

    @Test
    fun reImportingSameArchiveIsIdempotentAndDoesNotDuplicateTotalsOrYears() {
        val source = InMemoryBackupStorage(
            events = listOf(
                event("id-2024", "2024-07-04", 10),
                event("id-2025", "2025-08-15", 20),
            ),
        )
        val raw = SettingsBackup.exportToString(source, password = null, nowMs = 1_770_000_000_000L)
        val target = InMemoryBackupStorage()

        val firstPreview = (SettingsBackup.inspectBackup(raw, null, emptySet(), "profile-1") as BackupResult.Success).value
        assertEquals(2, firstPreview.newEventsCount)
        assertTrue(SettingsBackup.restoreFromPreview(firstPreview, target) is BackupResult.Success)
        assertEquals(2, target.events.size)
        assertEquals(30L, target.events.sumOf { it.playedMs } / 60_000L)

        // Second import of exact same archive
        val existingIds = target.events.map { it.eventId }.toSet()
        val secondPreview = (SettingsBackup.inspectBackup(raw, null, existingIds, "profile-1") as BackupResult.Success).value
        assertEquals(0, secondPreview.newEventsCount)
        assertEquals(2, secondPreview.duplicateEventsCount)
        assertTrue(SettingsBackup.restoreFromPreview(secondPreview, target) is BackupResult.Success)
        assertEquals(2, target.events.size)
        assertEquals(30L, target.events.sumOf { it.playedMs } / 60_000L)
    }

    @Test
    fun legacySettingsOnlyBackupParsesWithPartialWarning() {
        val legacyJson = """
            {
              "app": "Orpheus",
              "version": "0.3.6-alpha",
              "doubleLike": false,
              "canvasAndClips": false,
              "downloadQuality": "LOSSY",
              "downloadSource": "QOBUZ",
              "appLanguage": "en"
            }
        """.trimIndent()

        // Existing fromJson remains source-compatible
        val snap = SettingsBackup.fromJson(legacyJson)
        assertNotNull(snap)
        assertEquals("0.3.6-alpha", snap!!.version)
        assertEquals(1, snap.schemaVersion)
        assertFalse(snap.doubleLike)

        val previewRes = SettingsBackup.inspectBackup(legacyJson, null, emptySet(), "profile-1")
        assertTrue(previewRes is BackupResult.Success)
        val preview = (previewRes as BackupResult.Success).value
        assertTrue(preview.isLegacySettingsOnly)
        assertNotNull(preview.partialWarning)
        assertEquals(0, preview.totalEventsInArchive)
    }

    @Test
    fun atomicRestoreRollsBackCompletelyOnMidRestoreFailure() {
        val originalSettings = sampleSettings().copy(doubleLike = false, appLanguage = "en")
        val originalShelves = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "orig", "Orig"))
        val originalThemes = listOf("orig_theme")
        val originalEvents = listOf(event("orig-1", "2026-01-01", 5))
        val target = InMemoryBackupStorage(
            settings = originalSettings,
            pinnedShelves = originalShelves,
            hiddenThemes = originalThemes,
            events = originalEvents,
            djSignalsJson = """{"orig":true}""",
            failOnStep = "events", // fails AFTER settings, shelves, themes were already written!
        )

        val incoming = InMemoryBackupStorage(
            settings = sampleSettings().copy(doubleLike = true, appLanguage = "ru"),
            pinnedShelves = listOf(PinnedShelfRef(ServiceSource.YTM, "new", "New")),
            hiddenThemes = listOf("new_theme"),
            events = listOf(event("new-1", "2026-02-02", 8)),
            djSignalsJson = """{"new":true}""",
        )
        val raw = SettingsBackup.exportToString(incoming, password = null, nowMs = 1_770_000_000_000L)
        val preview = (SettingsBackup.inspectBackup(raw, null, setOf("orig-1"), "profile-1") as BackupResult.Success).value

        val result = SettingsBackup.restoreFromPreview(preview, target)
        assertTrue(result is BackupResult.Error)

        // Everything must be rolled back to exact original state!
        assertEquals(originalSettings, target.settings)
        assertEquals(originalShelves, target.pinnedShelves)
        assertEquals(originalThemes, target.hiddenThemes)
        assertEquals(originalEvents, target.events)
        assertEquals("""{"orig":true}""", target.djSignalsJson)
    }

    @Test
    fun profileMismatchIsFlaggedAndEventsScopedToActiveProfile() {
        val profileA = InMemoryBackupStorage(
            profileId = "profile-A",
            events = listOf(
                event("a1", "2026-01-10", 4, profileId = "profile-A"),
                event("b-foreign", "2026-01-11", 5, profileId = "profile-B"),
            ),
        )
        val archive = SettingsBackup.createArchive(profileA, nowMs = 1_770_000_000_000L)
        // Export must only include current profile's events
        assertEquals(listOf("a1"), archive.listeningEvents.map { it.eventId })

        val raw = SettingsBackup.archiveToJson(archive)
        val preview = (SettingsBackup.inspectBackup(raw, null, emptySet(), currentProfileId = "profile-B") as BackupResult.Success).value
        assertTrue(preview.profileMismatch)
        assertEquals("profile-A", preview.sourceProfileId)
    }

    private fun modernArchiveJson(): String = SettingsBackup.archiveToJson(
        SettingsBackup.createArchive(InMemoryBackupStorage(
            pinnedShelves = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "focus", "Focus")),
            hiddenThemes = listOf("theme_sleep"),
            events = listOf(event("modern-1", "2026-03-01", 5)),
        ), nowMs = 1L),
    )

    @Test
    fun modernArchiveRequiresCompleteArraysBeforePreview() {
        val raw = modernArchiveJson()
        for (key in listOf("pinnedShelves", "hiddenThemes", "hiddenSongs", "listeningEvents")) {
            for (invalid in listOf(null, "wrong type", org.json.JSONObject())) {
                val json = org.json.JSONObject(raw).apply {
                    if (invalid == null) remove(key) else put(key, invalid)
                }
                val result = SettingsBackup.inspectBackup(json.toString(), null, emptySet(), "profile-1")
                assertFalse("Accepted invalid $key = $invalid", result is BackupResult.Success)
            }
        }
    }

    @Test
    fun unsupportedFutureSchemaVersionFailsPreview() {
        val raw = org.json.JSONObject(modernArchiveJson())
            .put("schemaVersion", SettingsBackup.CURRENT_SCHEMA_VERSION + 1)
        val res = SettingsBackup.inspectBackup(raw.toString(), null, emptySet(), "profile-1")
        assertFalse("Future schema must fail preview", res is BackupResult.Success)
    }

    @Test
    fun restoreFailingBothApplyAndRollbackReportsRollbackIncompleteInRussian() {
        val storage = InMemoryBackupStorage(failOnStep = "settings")
        val raw = modernArchiveJson()
        val preview = (SettingsBackup.inspectBackup(raw, null, emptySet(), "profile-1") as BackupResult.Success).value
        val result = SettingsBackup.restoreFromPreview(preview, storage)
        assertTrue("Expected Error, got $result", result is BackupResult.Error)
        val message = (result as BackupResult.Error).message
        val lower = message.lowercase()
        assertTrue("Message should mention rollback incomplete in Russian: $message", lower.contains("откат"))
        assertTrue("Message should state rollback is incomplete in Russian: $message", lower.contains("неполн") || lower.contains("не удалось"))
    }

    @Test
    fun hiddenSongsAndPinnedShelvesRoundTripAndRollbackAtomically() {
        val origHidden = listOf(HiddenSong("orig-song", "Orig Title", "Orig Artist", "https://img/orig"))
        val newHidden = listOf(HiddenSong("new-song", "New Title", "New Artist", "https://img/new"))
        val origShelves = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "orig", "Orig"))
        val newShelves = listOf(PinnedShelfRef(ServiceSource.YTM, "restored", "Restored"))

        val incoming = InMemoryBackupStorage(
            pinnedShelves = newShelves,
            hiddenSongs = newHidden,
        )
        val raw = SettingsBackup.exportToString(incoming, password = null, nowMs = 1_770_000_000_000L)
        val preview = (SettingsBackup.inspectBackup(raw, null, emptySet(), "profile-1") as BackupResult.Success).value

        // Happy path restores both pinned shelves and hidden songs.
        val target = InMemoryBackupStorage(pinnedShelves = origShelves, hiddenSongs = origHidden)
        assertTrue(SettingsBackup.restoreFromPreview(preview, target) is BackupResult.Success)
        assertEquals(newShelves, target.pinnedShelves)
        assertEquals(newHidden, target.hiddenSongs)

        // Failure after hiddenSongs rolls back both pinned shelves and hidden songs.
        val failingTarget = InMemoryBackupStorage(
            pinnedShelves = origShelves,
            hiddenSongs = origHidden,
            failOnStep = "events",
        )
        assertTrue(SettingsBackup.restoreFromPreview(preview, failingTarget) is BackupResult.Error)
        assertEquals(origShelves, failingTarget.pinnedShelves)
        assertEquals(origHidden, failingTarget.hiddenSongs)
    }

    @Test
    fun legacyScrubberStyleValuesAndMissingKeyImportCleanly() {
        for (legacy in listOf("WAVE_64", "WAVE_96", "CLEAN_RAIL", null)) {
            val raw = if (legacy == null) {
                """{"app":"Orpheus","schemaVersion":1,"doubleLike":true,"canvasAndClips":true,"downloadQuality":"FLAC","downloadSource":"AUTO"}"""
            } else {
                """{"app":"Orpheus","schemaVersion":1,"doubleLike":true,"canvasAndClips":true,"downloadQuality":"FLAC","downloadSource":"AUTO","scrubberStyle":"$legacy"}"""
            }
            val parsed = SettingsBackup.fromJson(raw)
            assertTrue("Legacy scrubberStyle=$legacy must parse without error", parsed != null)
            assertEquals("FLAC", parsed!!.downloadQuality)
        }
    }
}
