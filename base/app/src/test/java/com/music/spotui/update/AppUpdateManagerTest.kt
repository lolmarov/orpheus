package com.music.spotui.update

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class AppUpdateManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class FakePrefs : UpdatePrefsStore {
        override var lastCheckAtMs: Long = 0L
        override var etag: String = ""
        override var cachedReleaseJson: String = ""
        override var snoozedUntilMs: Long = 0L
        override var skippedVersionCode: Int = 0
        override var sheetShownForCode: Int = 0
        override var lastInstalledVersionCode: Int = 0
        override var installedReleaseJson: String = ""
        override var whatsNewDismissedForCode: Int = 0
    }

    private class FakeTransport : UpdateTransport {
        var manifestHandler: (String, String) -> ManifestFetchResult = { _, _ ->
            ManifestFetchResult(200, """{"update_available":false,"latest":null}""", "\"empty\"")
        }
        var apkHandler: (String, Long, String) -> ApkDownloadResponse = { _, _, _ ->
            ApkDownloadResponse(404, null, 0L, {})
        }
        val manifestCalls = mutableListOf<Pair<String, String>>()
        val apkCalls = mutableListOf<Triple<String, Long, String>>()

        override fun fetchManifest(url: String, ifNoneMatch: String): ManifestFetchResult {
            manifestCalls.add(url to ifNoneMatch)
            return manifestHandler(url, ifNoneMatch)
        }

        override fun openApkStream(url: String, rangeStart: Long, ifRangeEtag: String): ApkDownloadResponse {
            apkCalls.add(Triple(url, rangeStart, ifRangeEtag))
            return apkHandler(url, rangeStart, ifRangeEtag)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun makeRelease(
        versionCode: Int = 700,
        versionName: String = "0.7.0",
        sizeBytes: Long = 100L,
        sha: String = "a".repeat(64),
        mandatory: Boolean = false,
        url: String = "/v1/app/releases/$versionCode/arm64-v8a.apk",
    ) = UpdateRelease(
        versionCode = versionCode,
        versionName = versionName,
        publishedAt = "2026-12-24T12:00:00Z",
        summary = "Update $versionName",
        highlights = listOf("One", "Two"),
        changelogMd = "### Новое\n- Обновление в приложении\n### Улучшено\n- Скорость\n### Исправлено\n- Баг",
        mandatory = mandatory,
        apk = UpdateApkInfo(abi = "arm64-v8a", sizeBytes = sizeBytes, sha256 = sha, url = url),
    )

    private fun makeController(
        prefs: FakePrefs = FakePrefs(),
        transport: FakeTransport = FakeTransport(),
        verifier: ApkVerifier = object : ApkVerifier {
            override fun verify(apkFile: File, expectedVersionCode: Int, currentVersionCode: Int, expectedSha256: String): Boolean {
                val actual = sha256Hex(apkFile) ?: return false
                return expectedSha256.isBlank() || actual.equals(expectedSha256, ignoreCase = true)
            }
        },
        freeBytes: Long = 500L * 1024L * 1024L,
        baseUrl: String? = "https://updates.example.com",
        currentVersionCode: Int = 601,
        clockRef: () -> Long = { 1_000_000L },
    ): AppUpdateController = AppUpdateController(
        prefs = prefs,
        transport = transport,
        verifier = verifier,
        freeSpace = object : FreeSpaceProvider {
            override fun availableBytes(dir: File): Long = freeBytes
        },
        updatesDir = tmp.newFolder("updates-${System.nanoTime()}"),
        baseUrlProvider = { baseUrl },
        currentVersionCode = currentVersionCode,
        abiProvider = { "arm64-v8a" },
        clock = clockRef,
    )

    private val json = Json { encodeDefaults = true }

    @Test
    fun parseChangelogGroupsSplitsTagsCorrectly() {
        val groups = parseChangelogGroups("### Новое\n- Фича 1\n### Улучшено\n* Улучшение\n### Исправлено\n• Фикс")
        assertEquals(3, groups.size)
        assertEquals(ChangelogTag.NEW, groups[0].tag)
        assertEquals(listOf("Фича 1"), groups[0].items)
        assertEquals(ChangelogTag.IMPROVED, groups[1].tag)
        assertEquals(listOf("Улучшение"), groups[1].items)
        assertEquals(ChangelogTag.FIXED, groups[2].tag)
        assertEquals(listOf("Фикс"), groups[2].items)
    }

    @Test
    fun formatHelpersProduceReadableOutput() {
        assertEquals("43,1 МБ", formatMb((43.1 * 1024 * 1024).toLong(), ruLocale = true))
        assertEquals("24 дек 2026", formatReleaseDate("2026-12-24T18:35:00Z", ruLocale = true))
        assertEquals("2026-12-24", formatReleaseDate("2026-12-24T18:35:00Z", ruLocale = false))
    }

    @Test
    fun autoCheckThrottlesAndHandles304() {
        var now = TimeUnit.HOURS.toMillis(10)
        val prefs = FakePrefs()
        val transport = FakeTransport()
        val rel = makeRelease(700, "0.7.0")
        transport.manifestHandler = { _, inm ->
            if (inm == "\"etag-1\"") ManifestFetchResult(304, "", "\"etag-1\"")
            else ManifestFetchResult(200, json.encodeToString(UpdateManifestResponse(true, rel)), "\"etag-1\"")
        }
        val ctrl = makeController(prefs = prefs, transport = transport, clockRef = { now })

        ctrl.checkForUpdatesBlocking(manual = false)
        assertEquals(1, transport.manifestCalls.size)
        assertTrue(ctrl.state.value is UpdateState.Available)
        assertTrue(ctrl.sheetVisible.value)

        // Immediately again -> throttled.
        ctrl.checkForUpdatesBlocking(manual = false)
        assertEquals(1, transport.manifestCalls.size)

        // After 7 hours -> sends If-None-Match and handles 304 without wiping state.
        now += TimeUnit.HOURS.toMillis(7)
        ctrl.checkForUpdatesBlocking(manual = false)
        assertEquals(2, transport.manifestCalls.size)
        assertEquals("\"etag-1\"", transport.manifestCalls[1].second)
        assertTrue(ctrl.state.value is UpdateState.Available)
    }

    @Test
    fun coldStartChecksImmediatelyAfterRecentCheck() {
        var now = TimeUnit.HOURS.toMillis(10)
        val prefs = FakePrefs()
        val transport = FakeTransport()
        val rel = makeRelease(704, "0.7.4")
        transport.manifestHandler = { _, _ ->
            ManifestFetchResult(200, json.encodeToString(UpdateManifestResponse(true, rel)), "\"e-cs\"")
        }
        val firstCtrl = makeController(prefs = prefs, transport = transport, clockRef = { now })
        firstCtrl.checkForUpdatesBlocking(manual = false)
        assertEquals(1, transport.manifestCalls.size)

        // Fresh process/controller 1 minute later -> cold start checks immediately.
        now += TimeUnit.MINUTES.toMillis(1)
        val secondCtrl = makeController(prefs = prefs, transport = transport, clockRef = { now })
        secondCtrl.checkForUpdatesBlocking(manual = false)
        assertEquals(2, transport.manifestCalls.size)

        // Immediate in-process auto-check -> throttled until 30 minutes elapse.
        secondCtrl.checkForUpdatesBlocking(manual = false)
        assertEquals(2, transport.manifestCalls.size)

        now += TimeUnit.MINUTES.toMillis(31)
        secondCtrl.checkForUpdatesBlocking(manual = false)
        assertEquals(3, transport.manifestCalls.size)
    }

    @Test
    fun snoozeSkipAndMandatoryBehavior() {
        val now = 10_000_000L
        val prefs = FakePrefs()
        val transport = FakeTransport()
        val rel = makeRelease(700, "0.7.0", mandatory = false)
        transport.manifestHandler = { _, _ ->
            ManifestFetchResult(200, json.encodeToString(UpdateManifestResponse(true, rel)), "\"e1\"")
        }
        val ctrl = makeController(prefs = prefs, transport = transport, clockRef = { now })

        ctrl.checkForUpdatesBlocking(manual = false)
        assertTrue(ctrl.sheetVisible.value)

        ctrl.snooze(24L)
        assertFalse(ctrl.sheetVisible.value)
        assertFalse(ctrl.shouldShowReminderBanner(now + 1000L))
        assertTrue(ctrl.shouldShowReminderBanner(now + TimeUnit.HOURS.toMillis(25)))

        ctrl.skipCurrentVersion()
        assertFalse(ctrl.shouldShowReminderBanner(now + TimeUnit.HOURS.toMillis(48)))

        // Mandatory ignores skip and snooze.
        val mandatoryRel = makeRelease(701, "0.7.1", mandatory = true)
        transport.manifestHandler = { _, _ ->
            ManifestFetchResult(200, json.encodeToString(UpdateManifestResponse(true, mandatoryRel)), "\"e2\"")
        }
        ctrl.checkForUpdatesBlocking(manual = false)
        assertTrue(ctrl.state.value is UpdateState.Available)
        ctrl.skipCurrentVersion()
        assertEquals(700, prefs.skippedVersionCode)
    }

    @Test
    fun offlineAutoCheckIsSilentAndManualShowsError() {
        val transport = FakeTransport()
        transport.manifestHandler = { _, _ -> throw IOException("no network") }
        val ctrl = makeController(transport = transport)

        ctrl.checkForUpdatesBlocking(manual = false)
        assertTrue(ctrl.state.value is UpdateState.Idle)

        ctrl.checkForUpdatesBlocking(manual = true)
        assertTrue(ctrl.state.value is UpdateState.Error)
    }

    @Test
    fun unsafeAbsoluteApkUrlIsRejected() {
        assertFalse(AppUpdateController.isSafeRelativeApkUrl("https://evil.example.com/a.apk"))
        assertFalse(AppUpdateController.isSafeRelativeApkUrl("/v1/app/releases/../a.apk"))
        assertTrue(AppUpdateController.isSafeRelativeApkUrl("/v1/app/releases/700/arm64-v8a.apk"))
        assertTrue(AppUpdateController.isSafeRelativeApkUrl("/v1/app/releases/700/universal.apk"))
    }

    @Test
    fun resumableRangeDownloadAndShaVerification() {
        val payload = ByteArray(4096) { (it % 251).toByte() }
        val expectedSha = sha256(payload)
        val rel = makeRelease(700, "0.7.0", sizeBytes = payload.size.toLong(), sha = expectedSha)
        val transport = FakeTransport()
        val ctrl = makeController(transport = transport)

        // Seed partial file with first 1024 bytes.
        val part = ctrl.partApkFile(rel)
        part.parentFile?.mkdirs()
        part.writeBytes(payload.copyOfRange(0, 1024))

        transport.apkHandler = { _, rangeStart, ifRange ->
            assertEquals(1024L, rangeStart)
            assertEquals("\"$expectedSha\"", ifRange)
            val rest = payload.copyOfRange(1024, payload.size)
            ApkDownloadResponse(206, ByteArrayInputStream(rest), rest.size.toLong(), {})
        }

        val result = ctrl.downloadReleaseBlocking(rel, canRequestInstalls = { true })
        assertNotNull(result)
        assertTrue(ctrl.state.value is UpdateState.ReadyToInstall)
        assertEquals(expectedSha, sha256Hex(result!!))
    }

    @Test
    fun corruptShaOrSignatureDeletesFileAndReportsError() {
        val payload = ByteArray(1024) { 1 }
        val rel = makeRelease(700, "0.7.0", sizeBytes = payload.size.toLong(), sha = "f".repeat(64))
        val transport = FakeTransport()
        transport.apkHandler = { _, _, _ ->
            ApkDownloadResponse(200, ByteArrayInputStream(payload), payload.size.toLong(), {})
        }
        val ctrl = makeController(transport = transport)

        val result = ctrl.downloadReleaseBlocking(rel, canRequestInstalls = { true })
        assertNull(result)
        assertFalse(ctrl.partApkFile(rel).exists())
        assertTrue(ctrl.state.value is UpdateState.Error)
    }

    @Test
    fun noFreeSpaceFailsBeforeDownload() {
        val rel = makeRelease(700, "0.7.0", sizeBytes = 40L * 1024L * 1024L)
        val transport = FakeTransport()
        val ctrl = makeController(transport = transport, freeBytes = 10L * 1024L * 1024L)

        val result = ctrl.downloadReleaseBlocking(rel, canRequestInstalls = { true })
        assertNull(result)
        assertTrue(transport.apkCalls.isEmpty())
        assertTrue(ctrl.state.value is UpdateState.Error)
    }

    @Test
    fun startupCleansOldApksAndTriggersJustUpdatedBanner() {
        val prefs = FakePrefs()
        val rel700 = makeRelease(700, "0.7.0")
        prefs.lastInstalledVersionCode = 601
        prefs.cachedReleaseJson = json.encodeToString(rel700)
        val ctrl = makeController(prefs = prefs, currentVersionCode = 700)

        val oldApk = ctrl.finalApkFile(makeRelease(601, "0.6.1"))
        val curApk = ctrl.finalApkFile(rel700)
        val newerApk = ctrl.finalApkFile(makeRelease(710, "0.7.1"))
        oldApk.parentFile?.mkdirs()
        oldApk.writeText("old")
        curApk.writeText("cur")
        newerApk.writeText("newer")

        ctrl.onStartup()

        assertFalse(oldApk.exists())
        assertFalse(curApk.exists())
        assertTrue(newerApk.exists())
        assertEquals(700, ctrl.justUpdatedRelease.value?.versionCode)

        ctrl.dismissJustUpdatedBanner()
        assertNull(ctrl.justUpdatedRelease.value)
        assertEquals(700, prefs.whatsNewDismissedForCode)
    }

    @Test
    fun missingInstallPermissionMovesToNeedsInstallPermission() {
        val payload = ByteArray(1024) { 7 }
        val sha = sha256(payload)
        val rel = makeRelease(700, "0.7.0", sizeBytes = payload.size.toLong(), sha = sha)
        val transport = FakeTransport()
        transport.apkHandler = { _, _, _ ->
            ApkDownloadResponse(200, ByteArrayInputStream(payload), payload.size.toLong(), {})
        }
        val ctrl = makeController(transport = transport)
        val result = ctrl.downloadReleaseBlocking(rel, canRequestInstalls = { false })
        assertNotNull(result)
        assertTrue(ctrl.state.value is UpdateState.NeedsInstallPermission)
    }

    @Test
    fun dismissBannerForSessionHidesReminderBannerReactively() {
        val prefs = FakePrefs()
        val rel = makeRelease(800, "0.8.0")
        val transport = FakeTransport()
        transport.manifestHandler = { _, _ ->
            ManifestFetchResult(
                200,
                """{"update_available":true,"latest":${json.encodeToString(rel)}}""",
                "\"v800\"",
            )
        }
        val ctrl = makeController(prefs = prefs, transport = transport, currentVersionCode = 705)
        ctrl.checkForUpdatesBlocking(manual = false)
        assertTrue(ctrl.state.value is UpdateState.Available)
        assertFalse(ctrl.reminderVisible.value)

        // Closing the update sheet reveals the reminder banner.
        ctrl.closeSheet()
        assertTrue(ctrl.shouldShowReminderBanner())
        assertTrue(ctrl.reminderVisible.value)

        // Dismissing hides it reactively for the session (without mutating persisted snooze state).
        ctrl.dismissBannerForSession()
        assertFalse(ctrl.reminderVisible.value)
        assertTrue(ctrl.shouldShowReminderBanner())
    }
}
