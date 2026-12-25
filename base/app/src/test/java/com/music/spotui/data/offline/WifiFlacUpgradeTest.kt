package com.music.spotui.data.offline

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.preferences.DownloadNetworkMode
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.setDownloadNetworkMode
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.data.preferences.setWifiFlacUpgradeEnabled
import com.music.spotui.di.Graph
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WifiFlacUpgradeTest {
    private lateinit var app: Application
    private lateinit var root: File
    private lateinit var emptyRoot: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val graphApp = Graph::class.java.getDeclaredField("app")
        graphApp.isAccessible = true
        graphApp.set(Graph, app)
        setOnline(true)

        root = Files.createTempDirectory("wifi-flac-upgrade").toFile()
        emptyRoot = Files.createTempDirectory("wifi-flac-upgrade-empty").toFile()
        File(root, "audio").mkdirs()
        File(root, "covers").mkdirs()
        OfflineStore.load(root)

        OfflineDownloader.downloadForTests = null
        OfflineDownloader.beforeCommitForTests = null
        OfflineDownloader.stopAll()
        OfflineDownloader.clearQueueStateForTests()
        OfflineStore.tracks.clear()
        OfflineStore.status.clear()
        OfflineStore.missReasons.clear()
        OfflineDownloader.requests.clear()

        setDownloadQuality(app, DownloadQuality.FLAC)
        setDownloadNetworkMode(app, DownloadNetworkMode.ANY)
        setWifiFlacUpgradeEnabled(app, false)
        OfflineDownloader.wifiUpgradeMeteredOverrideForTests = false
    }

    @After
    fun tearDown() {
        OfflineDownloader.downloadForTests = null
        OfflineDownloader.beforeCommitForTests = null
        OfflineDownloader.stopAll()
        OfflineDownloader.clearQueueStateForTests()
        OfflineStore.tracks.clear()
        OfflineStore.status.clear()
        OfflineStore.missReasons.clear()
        OfflineDownloader.requests.clear()
        setDownloadQuality(app, DownloadQuality.FLAC)
        setDownloadNetworkMode(app, DownloadNetworkMode.ANY)
        setWifiFlacUpgradeEnabled(app, false)
        setOnline(true)
        OfflineStore.load(emptyRoot)
        root.deleteRecursively()
        emptyRoot.deleteRecursively()
    }

    private fun setOnline(online: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        if (cm.activeNetwork == null) {
            Shadows.shadowOf(cm).setActiveNetworkInfo(
                org.robolectric.shadows.ShadowNetworkInfo.newInstance(
                    android.net.NetworkInfo.DetailedState.CONNECTED,
                    ConnectivityManager.TYPE_WIFI, 0, true, true,
                ),
            )
        }
        val network = checkNotNull(cm.activeNetwork)
        val caps = ShadowNetworkCapabilities.newInstance()
        if (online) Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        Shadows.shadowOf(cm).setNetworkCapabilities(network, caps)
    }

    private fun addTrack(id: String, file: String, format: String, kind: String = OfflineTrack.KIND_MUSIC) {
        File(OfflineStore.audioDir, file).writeText("audio-$id")
        OfflineStore.add(
            OfflineTrack(
                trackId = id,
                title = "Track $id",
                artist = "Artist",
                album = "Album",
                albumId = "alb",
                durationMs = 180_000L,
                coverUrl = "",
                file = file,
                cover = "",
                source = "Test",
                verified = true,
                bytes = 1024L,
                addedAt = 1_000L,
                kind = kind,
                formatLabel = format,
            ),
        )
    }

    private fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun blockedWhenQualityIsMediumLossyOrOff() {
        addTrack("aac_1", "aac_1.m4a", "AAC")
        setWifiFlacUpgradeEnabled(app, true)

        for (q in listOf(DownloadQuality.MEDIUM, DownloadQuality.LOSSY, DownloadQuality.OFF)) {
            setDownloadQuality(app, q)
            assertEquals("Should not sweep for $q", 0, OfflineDownloader.maybeSweepWifiFlacUpgrades("test"))
        }
        assertTrue(OfflineDownloader.pendingKeysForTests().isEmpty())
    }

    @Test
    fun respectsGeneralDownloadNetworkModePolicy() {
        addTrack("aac_1", "aac_1.m4a", "AAC")
        setDownloadQuality(app, DownloadQuality.FLAC)

        // Toggle off always blocks upgrade sweep.
        setWifiFlacUpgradeEnabled(app, false)
        assertEquals(0, OfflineDownloader.maybeSweepWifiFlacUpgrades("toggle-off"))

        // With ANY network mode, metered mobile data is allowed.
        setWifiFlacUpgradeEnabled(app, true)
        setDownloadNetworkMode(app, DownloadNetworkMode.ANY)
        OfflineDownloader.wifiUpgradeMeteredOverrideForTests = true
        assertEquals(false, OfflineDownloader.isDownloadBlockedByNetworkPolicy())

        // With WIFI_ONLY mode, metered mobile data blocks both downloads and upgrades.
        setDownloadNetworkMode(app, DownloadNetworkMode.WIFI_ONLY)
        assertEquals(true, OfflineDownloader.isDownloadBlockedByNetworkPolicy())
        assertEquals(0, OfflineDownloader.maybeSweepWifiFlacUpgrades("metered-wifi-only"))
        assertTrue(OfflineDownloader.pendingKeysForTests().isEmpty())

        // Switching to unmetered Wi-Fi unblocks it.
        OfflineDownloader.wifiUpgradeMeteredOverrideForTests = false
        assertEquals(false, OfflineDownloader.isDownloadBlockedByNetworkPolicy())
        OfflineDownloader.downloadForTests = { throw IllegalStateException("test stop") }
        assertEquals(1, OfflineDownloader.maybeSweepWifiFlacUpgrades("wifi-restored"))
        awaitUntil { isIdle() }
    }

    private fun isIdle(): Boolean {
        fun mapEmpty(name: String): Boolean {
            val f = OfflineDownloader::class.java.getDeclaredField(name).apply { isAccessible = true }
            return (f.get(OfflineDownloader) as java.util.Map<*, *>).isEmpty
        }
        return !OfflineDownloader.hasActiveDownloads() && mapEmpty("running") && mapEmpty("queuedIds") && mapEmpty("activeIds")
    }

    @Test
    fun sweepsOnlyNonFlacMusicOncePerSessionAndResetsOnRecovery() {
        addTrack("aac_1", "aac_1.m4a", "AAC")
        addTrack("flac_1", "flac_1.flac", "FLAC")
        addTrack("episode:ep_1", "episode_ep_1.mp3", "MP3", kind = OfflineTrack.KIND_PODCAST)

        setDownloadQuality(app, DownloadQuality.FLAC)
        setWifiFlacUpgradeEnabled(app, true)
        OfflineDownloader.wifiUpgradeMeteredOverrideForTests = false

        val seen = CopyOnWriteArrayList<OfflineDownloader.Request>()
        var latch = CountDownLatch(1)
        OfflineDownloader.downloadForTests = { req ->
            seen.add(req)
            latch.countDown()
            throw IllegalStateException("FLAC not available for test")
        }

        val first = OfflineDownloader.maybeSweepWifiFlacUpgrades("download")
        assertEquals(1, first)
        awaitUntil(timeoutMs = 5_000L) { latch.count == 0L }
        awaitUntil { isIdle() }

        assertEquals(1, seen.size)
        assertEquals("aac_1", seen[0].trackId)
        assertTrue("Upgrade request must set flacUpgrade=true", seen[0].flacUpgrade)
        assertEquals(DownloadQuality.FLAC.name, seen[0].quality)

        // Second sweep in same session must not re-attempt the same AAC track.
        assertEquals(0, OfflineDownloader.maybeSweepWifiFlacUpgrades("download"))

        // Recovery clears dedupe set and sweeps eligible compressed tracks again.
        latch = CountDownLatch(1)
        val recovered = OfflineDownloader.onFlacSourcesRecovered()
        assertEquals(1, recovered)
        awaitUntil(timeoutMs = 5_000L) { latch.count == 0L }
        awaitUntil { isIdle() }
        assertEquals(2, seen.size)
        assertEquals("aac_1", seen[1].trackId)
    }
}
