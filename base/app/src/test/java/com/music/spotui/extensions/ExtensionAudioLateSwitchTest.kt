package com.music.spotui.extensions

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import app.myspoti.extensions.Action
import app.myspoti.extensions.ActionRequest
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Host
import app.myspoti.extensions.Manifest
import app.myspoti.extensions.MemoryStorage
import app.myspoti.extensions.Storage
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Audit 1.01 regression tests:
 * - Verifies extension delays 2.4 s / 2.5 s / 3.0 s with `MyspotiRuntime.api.ready == true` vs `false`.
 * - Verifies that once Spotify has started after a pick timeout, a late extension answer is cached
 *   for the next play/resume without triggering an unsolicited mid-song source switch or position jump.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ExtensionAudioLateSwitchTest {

    private companion object {
        const val EXT_ID = "test.slow.audio"
        const val EXT_SCRIPT = """
            myspoti.provide('audio-source', function (track) {
                myspoti.util.sleep(100);
                return {
                    url: 'https://cdn.example.com/' + track.id + '.flac',
                    mimeType: 'audio/flac',
                    codec: 'FLAC'
                };
            });
        """
    }

    private lateinit var tempDir: File
    private lateinit var testSpotifyApi: SpotifyApi
    private lateinit var readyFlow: MutableStateFlow<Boolean>
    private lateinit var runtime: ExtensionRuntime
    private var previousSpotify: Any? = null
    private var previousGraphApp: Any? = null
    private val responseDelayMs = AtomicLong(0L)

    @Suppress("UNCHECKED_CAST")
    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        tempDir = Files.createTempDirectory("ext-audio-late-switch-test").toFile()

        // Initialize Graph.app safely for SharedPreferences / Logbook callers without Graph.init().
        val graphAppField = Graph::class.java.getDeclaredField("app").apply { isAccessible = true }
        previousGraphApp = graphAppField.get(null)
        graphAppField.set(null, app)
        app.getSharedPreferences("extension_answers", 0).edit().clear().commit()

        // Install a lightweight SpotifyApi with controllable ready.value and cancelled background scope.
        val cancelledScope = CoroutineScope(Job().apply { cancel() })
        val noOpHost = object : BridgeHost {
            override suspend fun evaluate(script: String) {
                throw IllegalStateException("test bridge disabled")
            }
            override val messages: Flow<String> = emptyFlow()
        }
        testSpotifyApi = SpotifyApi(noOpHost, cancelledScope)
        readyFlow = Bridge::class.java.getDeclaredField("_ready")
            .apply { isAccessible = true }
            .get(testSpotifyApi.bridge) as MutableStateFlow<Boolean>

        val spotifyField = MyspotiRuntime::class.java.getDeclaredField("spotify").apply { isAccessible = true }
        previousSpotify = spotifyField.get(null)
        spotifyField.set(null, testSpotifyApi)

        // Prepare Extensions with a real Rhino ExtensionRuntime whose delay is controlled via Host.sleep.
        Extensions.dir = File(tempDir, "extensions").apply { mkdirs() }
        Extensions.packages.clear()
        val audioStarted = Extensions::class.java.getDeclaredField("audioStarted")
            .apply { isAccessible = true }
            .get(null) as CompletableDeferred<Unit>
        audioStarted.complete(Unit)

        val manifest = Manifest(
            id = EXT_ID,
            name = "Slow Test Audio",
            version = "1.0.0",
            versionCode = 1,
            author = "Test",
            actions = listOf(
                ActionRequest(
                    name = Action.AUDIO_SOURCE.key,
                    why = "Provides test audio stream with controllable delay",
                ),
            ),
        )
        val storage = MemoryStorage()
        val fakeHost = object : Host {
            override fun log(extensionId: String, message: String) = Unit
            override fun storage(extensionId: String): Storage = storage
            override fun setting(extensionId: String, key: String): String? = null
            override fun sleep(millis: Long) {
                val targetMs = responseDelayMs.get()
                if (targetMs <= 0L) return
                val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(targetMs)
                while (true) {
                    val remainingNs = deadlineNs - System.nanoTime()
                    if (remainingNs <= 0L) break
                    Thread.sleep((remainingNs / 1_000_000L).coerceAtLeast(1L))
                }
            }
        }
        runtime = ExtensionRuntime(
            manifest = manifest,
            script = EXT_SCRIPT,
            host = fakeHost,
            grantedKeys = setOf(Action.AUDIO_SOURCE.key),
        )
        runtime.start()
        // Warm up Rhino dispatch with 0 ms delay so timing tests are not skewed by first-call JIT.
        responseDelayMs.set(0L)
        runtime.call(
            Hook.AUDIO_SOURCE,
            """{"id":"warmup","uri":"spotify:track:warmup","title":"Warmup","artist":"A","artists":["A"],"album":"B","durationMs":1000,"ahead":false}""",
            5_000L,
        )

        Extensions.packages[EXT_ID] = ExtensionPackage(manifest, EXT_SCRIPT, null, "00")
        val runtimesMap = Extensions::class.java.getDeclaredField("runtimes")
            .apply { isAccessible = true }
            .get(null) as ConcurrentHashMap<String, ExtensionRuntime>
        runtimesMap[EXT_ID] = runtime

        Extensions.update {
            Registry(
                extensions = listOf(
                    InstalledExtension(
                        id = EXT_ID,
                        name = manifest.name,
                        version = manifest.version,
                        versionCode = manifest.versionCode,
                        author = manifest.author,
                        sha256 = "00",
                        granted = setOf(Action.AUDIO_SOURCE.key),
                        enabled = true,
                    ),
                ),
            )
        }

        clearExtensionAudioState()
        resetSongPlayerState()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        runCatching { Extensions.stop(EXT_ID) }
        runCatching { runtime.close() }
        Extensions.packages.clear()
        runCatching { Extensions.update { Registry() } }
        clearExtensionAudioState()
        resetSongPlayerState()

        runCatching {
            val app = RuntimeEnvironment.getApplication()
            app.getSharedPreferences("extension_answers", 0).edit().clear().commit()
        }
        MyspotiRuntime::class.java.getDeclaredField("spotify").apply { isAccessible = true }.set(null, previousSpotify)
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, previousGraphApp)
        tempDir.deleteRecursively()
    }

    @Test(timeout = 20_000)
    fun delay2400msWithinBudgetUsesExtensionWhenSpotifyReadyAndNotReady() {
        for (ready in listOf(true, false)) {
            readyFlow.value = ready
            val trackId = "track2400_$ready"
            val song = testSong(trackId)
            seedIsrc(trackId)
            clearExtensionAudioState()
            responseDelayMs.set(2_400L)

            val handledByExtension = runOnIoPumpingMain {
                ExtensionAudio.playList(
                    songs = listOf(song),
                    picked = song,
                    context = "Test",
                    shuffle = false,
                    isLatest = { false },
                )
            }

            assertTrue("2.4 s delay must be handled by extension (api.ready=$ready)", handledByExtension)
            assertEquals("https://cdn.example.com/$trackId.flac", ExtensionAudio.streamOf(trackId)?.url)
            assertFalse("No late-await entry expected when extension answered in time", ExtensionAudio.awaiting(trackId))
        }
    }

    @Test(timeout = 25_000)
    fun delay2500msAnd3000msWithSpotifyReadyDoNotFallBackToSpotify() {
        // Control: api.ready == false already uses PICK_AUDIO_MS + 1_000 (6 s).
        readyFlow.value = false
        run {
            val trackId = "track3000_notReady"
            val song = testSong(trackId)
            seedIsrc(trackId)
            clearExtensionAudioState()
            responseDelayMs.set(3_000L)

            val handled = runOnIoPumpingMain {
                ExtensionAudio.playList(
                    songs = listOf(song),
                    picked = song,
                    context = "Test",
                    shuffle = false,
                    isLatest = { false },
                )
            }
            assertTrue("3.0 s delay must use extension when api.ready=false", handled)
            assertEquals("https://cdn.example.com/$trackId.flac", ExtensionAudio.streamOf(trackId)?.url)
        }

        // Bug 1.01: when api.ready == true, delays 2.5 s and 3.0 s are well within PICK_AUDIO_MS (5 s)
        // and must NOT time out into Spotify fallback followed by a mid-song switch.
        readyFlow.value = true
        for (delayMs in listOf(2_500L, 3_000L)) {
            val trackId = "track${delayMs}_ready"
            val song = testSong(trackId)
            seedIsrc(trackId)
            clearExtensionAudioState()
            responseDelayMs.set(delayMs)

            val handledByExtension = runOnIoPumpingMain {
                ExtensionAudio.playList(
                    songs = listOf(song),
                    picked = song,
                    context = "Test",
                    shuffle = false,
                    isLatest = { false },
                )
            }

            assertTrue(
                "Extension answering in $delayMs ms (< PICK_AUDIO_MS=${Extensions.PICK_AUDIO_MS} ms) must not fall back to Spotify when api.ready=true",
                handledByExtension,
            )
            assertEquals("https://cdn.example.com/$trackId.flac", ExtensionAudio.streamOf(trackId)?.url)
            assertFalse("Extension answered within budget and must not remain awaited", ExtensionAudio.awaiting(trackId))
        }
    }

    @Test(timeout = 10_000)
    fun lateAnswerAfterSpotifyStartedDoesNotTriggerUnsolicitedMidSongSwitch() {
        readyFlow.value = true
        val trackId = "trackLateDirect"
        val stream = AudioStream(
            url = "https://cdn.example.com/$trackId.flac",
            headers = emptyMap(),
            mimeType = "audio/flac",
            durationMs = 200_000L,
            providerId = EXT_ID,
        )
        ExtensionAudio.use(trackId, stream)
        configureActiveSpotifyPlayback(trackId = trackId, positionMs = 42_000L)
        val spotifyPlayed = readSpotifyPlayed()
        spotifyPlayed.add(trackId)

        val routeAskBefore = readRouteAsk()
        SongPlayer.extensionAnsweredLate(trackId)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            "Late extension answer after Spotify started must not trigger unsolicited playSong/source switch",
            routeAskBefore,
            readRouteAsk(),
        )
        assertFalse("Late extension answer must not put SongPlayer into routing state mid-song", SongPlayer.routing)
        assertTrue("Active Spotify playback must remain playing", SongPlayer.isPlaying())
        assertFalse("Active Spotify playback must not reset into buffering", SongPlayer.isBuffering)
        assertTrue("Playback position must not jump back to 0", SongPlayer.getCurrentPosition() >= 42_000L)
        assertFalse(
            "Late extension answer must clear spotifyPlayed so pause-resume / next play uses cached extension stream",
            trackId in spotifyPlayed,
        )
        assertNotNull("Cached extension stream must stay available for next play/resume", ExtensionAudio.streamOf(trackId))
    }

    @Test(timeout = 20_000)
    fun lateAnswerBeyondPickBudgetCachesStreamForNextPlayWithoutInterruptingSpotify() {
        readyFlow.value = true
        val trackId = "trackBeyondBudget"
        val song = testSong(trackId)
        seedIsrc(trackId)
        clearExtensionAudioState()
        // Exceeds PICK_AUDIO_MS + 1_000 (6_000 ms), forcing Spotify fallback while ask continues in background.
        responseDelayMs.set(6_300L)

        val handledWithinBudget = runOnIoPumpingMain(timeoutMs = 15_000L) {
            ExtensionAudio.playList(
                songs = listOf(song),
                picked = song,
                context = "Test",
                shuffle = false,
                isLatest = { false },
            )
        }
        assertFalse("Extension exceeding pickBudget must fall back to Spotify", handledWithinBudget)

        // Simulate Spotify having started the song while the extension ask finishes in background.
        configureActiveSpotifyPlayback(trackId = trackId, positionMs = 15_000L)
        val spotifyPlayed = readSpotifyPlayed()
        spotifyPlayed.add(trackId)
        val routeAskBefore = readRouteAsk()

        val mainShadow = Shadows.shadowOf(Looper.getMainLooper())
        val waitDeadline = System.currentTimeMillis() + 8_000L
        while ((ExtensionAudio.awaiting(trackId) || ExtensionAudio.streamOf(trackId) == null || trackId in spotifyPlayed) &&
            System.currentTimeMillis() < waitDeadline
        ) {
            mainShadow.idle()
            Thread.sleep(20)
        }
        mainShadow.idle()

        assertEquals("https://cdn.example.com/$trackId.flac", ExtensionAudio.streamOf(trackId)?.url)
        assertFalse(
            "Late extension answer must clear spotifyPlayed once extensionAnsweredLate runs",
            trackId in spotifyPlayed,
        )
        assertEquals(
            "Late answer arriving after Spotify started must not trigger mid-song switch",
            routeAskBefore,
            readRouteAsk(),
        )
        assertFalse("SongPlayer must not enter routing mid-song", SongPlayer.routing)
        assertTrue("Spotify playback must keep playing undisturbed", SongPlayer.isPlaying())
        assertTrue("Playback position must stay >= 15_000 ms without jumping", SongPlayer.getCurrentPosition() >= 15_000L)

        // Pause-resume / next play hits the cached stream immediately without waiting on the slow extension.
        responseDelayMs.set(10_000L)
        val started = System.currentTimeMillis()
        val cachedHit = runOnIoPumpingMain(timeoutMs = 3_000L) {
            ExtensionAudio.playList(
                songs = listOf(song),
                picked = song,
                context = "Test",
                shuffle = false,
                isLatest = { false },
            )
        }
        val elapsedMs = System.currentTimeMillis() - started
        assertTrue("Next play / resume must immediately use the cached late extension stream", cachedHit)
        assertTrue("Cached stream replay should not wait for extension (elapsed=${elapsedMs}ms)", elapsedMs < 1_000L)
    }

    private fun testSong(trackId: String) = SongsModel(
        id = trackId.hashCode(),
        title = "Song $trackId",
        album = "Test Album",
        singer = "Test Artist",
        coverUri = "https://img.example.com/$trackId.jpg",
        url = "spotify:track:$trackId",
        spotifyTrackId = trackId,
        durationMs = 200_000,
    )

    @Suppress("UNCHECKED_CAST")
    private fun seedIsrc(trackId: String) {
        val isrcs = Extensions::class.java.getDeclaredField("isrcs")
            .apply { isAccessible = true }
            .get(null) as ConcurrentHashMap<String, String>
        isrcs[trackId] = "USRC12345678"
    }

    @Suppress("UNCHECKED_CAST")
    private fun clearExtensionAudioState() {
        (ExtensionAudio::class.java.getDeclaredField("known").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
        (ExtensionAudio::class.java.getDeclaredField("awaited").apply { isAccessible = true }.get(null) as MutableSet<*>).clear()
        val misses = Extensions::class.java.getDeclaredField("misses").apply { isAccessible = true }.get(null) as AudioMisses
        misses.clear()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureActiveSpotifyPlayback(trackId: String, positionMs: Long) {
        val npState = SongPlayer::class.java.getDeclaredField("_nowPlaying")
            .apply { isAccessible = true }
            .get(null) as MutableState<SongPlayer.NowPlaying>
        npState.value = SongPlayer.NowPlaying(
            uri = "spotify:track:$trackId",
            contextUri = "spotify:playlist:test",
        )
        val queueState = SongPlayer::class.java.getDeclaredField("_queue")
            .apply { isAccessible = true }
            .get(null) as MutableState<SongPlayer.EngineQueue>
        queueState.value = SongPlayer.EngineQueue()
        val deviceState = SongPlayer::class.java.getDeclaredField("_activeDevice")
            .apply { isAccessible = true }
            .get(null) as MutableState<Any?>
        deviceState.value = null
        val routingState = SongPlayer::class.java.getDeclaredField("routingState")
            .apply { isAccessible = true }
            .get(null) as MutableState<String?>
        routingState.value = null
        SongPlayer::class.java.getDeclaredField("routingUntil").apply { isAccessible = true }.setLong(null, 0L)
        val bufferingState = SongPlayer::class.java.getDeclaredField("bufferingState")
            .apply { isAccessible = true }
            .get(null) as MutableState<Boolean>
        bufferingState.value = false
        SongPlayer::class.java.getDeclaredField("playing").apply { isAccessible = true }.setBoolean(null, true)
        SongPlayer::class.java.getDeclaredField("positionMs").apply { isAccessible = true }.setLong(null, positionMs)
        SongPlayer::class.java.getDeclaredField("positionAt").apply { isAccessible = true }.setLong(null, SystemClock.elapsedRealtime())
        SongPlayer::class.java.getDeclaredField("durationMs").apply { isAccessible = true }.setLong(null, 200_000L)
    }

    @Suppress("UNCHECKED_CAST")
    private fun resetSongPlayerState() {
        (SongPlayer::class.java.getDeclaredField("routeAsk").apply { isAccessible = true }.get(null) as AtomicInteger).incrementAndGet()
        (SongPlayer::class.java.getDeclaredField("transportGen").apply { isAccessible = true }.get(null) as AtomicInteger).incrementAndGet()
        (SongPlayer::class.java.getDeclaredField("_nowPlaying").apply { isAccessible = true }.get(null) as MutableState<SongPlayer.NowPlaying>).value = SongPlayer.NowPlaying()
        (SongPlayer::class.java.getDeclaredField("_queue").apply { isAccessible = true }.get(null) as MutableState<SongPlayer.EngineQueue>).value = SongPlayer.EngineQueue()
        (SongPlayer::class.java.getDeclaredField("_activeDevice").apply { isAccessible = true }.get(null) as MutableState<Any?>).value = null
        (SongPlayer::class.java.getDeclaredField("routingState").apply { isAccessible = true }.get(null) as MutableState<String?>).value = null
        SongPlayer::class.java.getDeclaredField("routingUntil").apply { isAccessible = true }.setLong(null, 0L)
        (SongPlayer::class.java.getDeclaredField("bufferingState").apply { isAccessible = true }.get(null) as MutableState<Boolean>).value = false
        SongPlayer::class.java.getDeclaredField("playing").apply { isAccessible = true }.setBoolean(null, false)
        SongPlayer::class.java.getDeclaredField("positionMs").apply { isAccessible = true }.setLong(null, 0L)
        SongPlayer::class.java.getDeclaredField("positionAt").apply { isAccessible = true }.setLong(null, 0L)
        SongPlayer::class.java.getDeclaredField("durationMs").apply { isAccessible = true }.setLong(null, 0L)
        readSpotifyPlayed().clear()
    }

    private fun readRouteAsk(): Int =
        (SongPlayer::class.java.getDeclaredField("routeAsk").apply { isAccessible = true }.get(null) as AtomicInteger).get()

    @Suppress("UNCHECKED_CAST")
    private fun readSpotifyPlayed(): MutableSet<String> =
        SongPlayer::class.java.getDeclaredField("spotifyPlayed").apply { isAccessible = true }.get(null) as MutableSet<String>

    private fun <T> runOnIoPumpingMain(timeoutMs: Long = 15_000L, block: suspend () -> T): T {
        val result = CompletableFuture<T>()
        val scope = CoroutineScope(Dispatchers.IO)
        val job = scope.launch {
            try {
                result.complete(block())
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        val mainShadow = Shadows.shadowOf(Looper.getMainLooper())
        while (!result.isDone) {
            mainShadow.idle()
            if (System.currentTimeMillis() > deadline) {
                job.cancel()
                throw AssertionError("Timed out after $timeoutMs ms waiting for coroutine")
            }
            Thread.sleep(10)
        }
        mainShadow.idle()
        return result.get()
    }
}
