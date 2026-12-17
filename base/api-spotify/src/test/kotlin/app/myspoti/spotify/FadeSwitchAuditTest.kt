package app.myspoti.spotify

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class FadeSwitchAuditTest {
    private val json = Json { ignoreUnknownKeys = true }

    private class FakeHost : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 128)
        val calls = CopyOnWriteArrayList<Pair<String, String>>()
        @Volatile var failMethod: String? = null
        @Volatile var delayMethod: Pair<String, Long>? = null

        override suspend fun evaluate(script: String) {
            val m = Regex("""Orpheus\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val id = m.groupValues[1]
            val method = m.groupValues[2]
            val args = m.groupValues[3]
            calls += method to args
            delayMethod?.let { (dm, ms) -> if (dm == method) delay(ms) }
            if (failMethod == method) {
                messages.emit("""{"type":"result","id":$id,"ok":false,"error":"command refused"}""")
                return
            }
            val valueJson = when (method) {
                "media.state" -> """{"paused":false,"muted":false,"level":1.0,"own":1.0,"time":0.4,"readyState":4,"networkState":1,"active":true,"playerVolume":1.0}"""
                else -> "true"
            }
            messages.emit("""{"type":"result","id":$id,"ok":true,"value":$valueJson}""")
        }

        suspend fun post(payload: String) = messages.emit(payload)
    }

    private lateinit var scope: CoroutineScope
    private lateinit var host: FakeHost
    private lateinit var bridge: Bridge
    private lateinit var player: SpotifyPlayer

    @BeforeEach fun up() {
        AdBlock.ahead.value = null
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        host = FakeHost()
        bridge = Bridge(host, scope)
        player = SpotifyPlayer(bridge, scope)
        waitFor("bridge listening") { host.messages.subscriptionCount.value > 0 }
    }

    @AfterEach fun down() {
        AdBlock.ahead.value = null
        scope.cancel()
    }

    private fun waitFor(what: String, ms: Long = 10_000, cond: () -> Boolean) = runBlocking {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out: $what" }
            delay(20)
        }
    }

    private fun parseArgs(raw: String): JsonObject = json.parseToJsonElement(raw) as JsonObject
    private fun JsonObject.longField(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.boolField(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull

    private fun stateJson(
        uri: String,
        name: String,
        positionMs: Long,
        playbackId: String,
        buffering: Boolean = false,
        paused: Boolean = false,
        nextUri: String? = null,
    ): String {
        val now = System.currentTimeMillis()
        val nextJson = nextUri?.let { """{"kind":"track","uri":"$it","uid":"uNext","name":"Next","durationMs":200000}""" } ?: "null"
        return """{"type":"state","state":{"track":{"kind":"track","uri":"$uri","uid":"u1","name":"$name","durationMs":200000},"contextUri":"spotify:playlist:test","next":$nextJson,"isPaused":$paused,"isBuffering":$buffering,"positionMs":$positionMs,"timestamp":$now,"restrictions":{},"playbackId":"$playbackId"}}"""
    }

    private fun sampleState(
        uri: String,
        positionMs: Long,
        paused: Boolean = false,
        buffering: Boolean = false,
    ): PlayerState = PlayerState(
        item = NowPlaying(
            kind = ItemKind.TRACK,
            uri = uri,
            uid = "u1",
            name = "Track",
            durationMs = 200_000L,
            artists = emptyList(),
            album = null,
            imageUrl = null,
            explicit = false,
        ),
        contextUri = "spotify:playlist:test",
        isPaused = paused,
        isBuffering = buffering,
        positionMs = positionMs,
        timestampMs = System.currentTimeMillis(),
        speed = 1.0,
        shuffle = false,
        repeat = Repeat.OFF,
        restrictions = PlayerRestrictions(),
    )

    @Test fun `isTrackMovedForFade rejects positionMs under 1500ms on same URI`() {
        val sameAt400ms = sampleState("spotify:track:A", positionMs = 400L)
        assertFalse(
            SpotifyPlayer.isTrackMovedForFade(
                state = sameAt400ms,
                from = "spotify:track:A",
                fromPlaybackId = "pb-1",
                currentPlaybackId = "pb-1",
                startPositionMs = 400L,
                stateAdvanced = false,
                allowSameUriRestart = false,
            ),
            "Same URI at 0.4s must NEVER count as track moved",
        )
        assertFalse(
            SpotifyPlayer.isTrackMovedForFade(
                state = sameAt400ms,
                from = "spotify:track:A",
                fromPlaybackId = "pb-1",
                currentPlaybackId = "pb-1",
                startPositionMs = 400L,
                stateAdvanced = true,
                allowSameUriRestart = true,
            ),
            "Even when same-URI restart is allowed, starting at 0.4s without >=2s prior playback must not match immediately",
        )
        assertTrue(
            SpotifyPlayer.isTrackMovedForFade(
                state = sampleState("spotify:track:B", positionMs = 0L),
                from = "spotify:track:A",
                fromPlaybackId = "pb-1",
                currentPlaybackId = "pb-1",
                startPositionMs = 400L,
                stateAdvanced = true,
                allowSameUriRestart = false,
            ),
            "Different URI must count as track moved",
        )
        assertTrue(
            SpotifyPlayer.isTrackMovedForFade(
                state = sampleState("spotify:track:A", positionMs = 0L),
                from = "spotify:track:A",
                fromPlaybackId = "pb-1",
                currentPlaybackId = "pb-2",
                startPositionMs = 400L,
                stateAdvanced = true,
                allowSameUriRestart = false,
            ),
            "New playbackId on same URI must count as track moved",
        )
        assertTrue(
            SpotifyPlayer.isTrackMovedForFade(
                state = sampleState("spotify:track:A", positionMs = 150L),
                from = "spotify:track:A",
                fromPlaybackId = null,
                currentPlaybackId = null,
                startPositionMs = 15_000L,
                stateAdvanced = true,
                allowSameUriRestart = true,
            ),
            "Previous restart from 15s to <1s after new state event must count when same-URI restart is allowed",
        )
    }

    @Test fun `next at 0_4s does not fire premature media rise before track B state and binds matching opId`() = runBlocking {
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }
        host.post(stateJson("spotify:track:A", "Track A", positionMs = 400L, playbackId = "pb-A", nextUri = "spotify:track:B"))
        waitFor("track A state") { player.state.value?.item?.uri == "spotify:track:A" }

        player.next()

        val fadeCall = host.calls.lastOrNull { it.first == "media.fade" }
        assertNotNull(fadeCall, "next() must issue media.fade")
        val fadeArgs = parseArgs(fadeCall!!.second)
        val opId = fadeArgs.longField("opId")
        assertNotNull(opId, "media.fade must carry monotonic opId")
        assertTrue(opId!! > 0L)

        // Stay on Track A at 0.6s for 500ms: old heuristic (positionMs < 1500) would have fired media.rise here!
        host.post(stateJson("spotify:track:A", "Track A", positionMs = 600L, playbackId = "pb-A", nextUri = "spotify:track:B"))
        delay(500)
        assertTrue(
            host.calls.none { it.first == "media.rise" },
            "Must NOT send media.rise while still on Track A at 0.4s-0.6s",
        )

        // Now Track B arrives buffering -> still wait until buffering completes
        host.post(stateJson("spotify:track:B", "Track B", positionMs = 0L, playbackId = "pb-B", buffering = true))
        delay(250)
        assertTrue(
            host.calls.none { it.first == "media.rise" },
            "Must wait while Track B is still buffering",
        )

        // Track B finishes buffering -> sends media.rise bound to the EXACT same opId with confirmed=true
        host.post(stateJson("spotify:track:B", "Track B", positionMs = 50L, playbackId = "pb-B", buffering = false))
        waitFor("media.rise sent") { host.calls.any { it.first == "media.rise" } }
        val riseArgs = parseArgs(host.calls.last { it.first == "media.rise" }.second)
        assertEquals(opId, riseArgs.longField("opId"), "media.rise must carry the exact same opId as media.fade")
        assertEquals(true, riseArgs.boolField("confirmed"), "media.rise must pass confirmed=true")
        assertEquals(false, riseArgs.boolField("sameUri"), "media.rise must pass sameUri=false for track switch")
    }

    @Test fun `failed skip command cancels exact opId via media volume restore`() = runBlocking {
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }
        host.post(stateJson("spotify:track:A", "Track A", positionMs = 15_000L, playbackId = "pb-A"))
        waitFor("track A state") { player.state.value?.item?.uri == "spotify:track:A" }

        host.failMethod = "player.next"
        val res = runCatching { player.next() }
        assertTrue(res.isFailure, "failed player.next should propagate failure")

        val fadeOpId = parseArgs(host.calls.last { it.first == "media.fade" }.second).longField("opId")
        waitFor("cancel restore sent") { host.calls.any { it.first == "media.volume" } }
        val volArgs = parseArgs(host.calls.last { it.first == "media.volume" }.second)
        assertEquals(fadeOpId, volArgs.longField("opId"), "cancel restore must target the failed fade opId")
        assertEquals(true, volArgs.boolField("restore"))
        assertEquals(true, volArgs.boolField("cancel"))
    }

    @Test fun `rapid next then previous increments opId monotonically and supersedes earlier fade`() = runBlocking {
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }
        host.post(stateJson("spotify:track:A", "Track A", positionMs = 15_000L, playbackId = "pb-A", nextUri = "spotify:track:B"))
        waitFor("track A state") { player.state.value?.item?.uri == "spotify:track:A" }

        player.next()
        val op1 = parseArgs(host.calls.last { it.first == "media.fade" }.second).longField("opId")!!

        // Immediately press previous before Track B even arrives
        player.previous()
        val rampCall = host.calls.lastOrNull { it.first == "media.ramp" }
        assertNotNull(rampCall, "superseded skip should use monotonic media.ramp with rise")
        val op2 = parseArgs(rampCall!!.second).longField("opId")!!
        assertTrue(op2 > op1, "superseding opId ($op2) must be strictly greater than op1 ($op1)")

        // Track C arrives -> confirmation must carry op2, never stale op1
        host.post(stateJson("spotify:track:C", "Track C", positionMs = 0L, playbackId = "pb-C", buffering = false))
        waitFor("media.rise for op2") { host.calls.any { it.first == "media.rise" } }
        val riseOpIds = host.calls.filter { it.first == "media.rise" }.mapNotNull { parseArgs(it.second).longField("opId") }
        assertEquals(listOf(op2), riseOpIds, "only the superseding opId must emit media.rise")
    }

    @Test fun `crossfade on binds armCrossfade and onState riseWhenSongPlays to matching opId`() = runBlocking {
        player.crossfadeSeconds = 10
        player.hasExternalNext = { true }
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }

        host.post(stateJson("spotify:track:A", "Track A", positionMs = 192_000L, playbackId = "pb-A", nextUri = "spotify:track:B"))
        waitFor("crossfade media.fade armed") { host.calls.any { it.first == "media.fade" } }
        val fadeArgs = parseArgs(host.calls.last { it.first == "media.fade" }.second)
        val cfOpId = fadeArgs.longField("opId")
        assertNotNull(cfOpId, "crossfade media.fade must carry opId")
        assertEquals(SpotifyPlayer.CROSSFADE_IN_MS, (fadeArgs["rise"] as? JsonObject)?.longField("ms"))

        host.post(stateJson("spotify:track:B", "Track B", positionMs = 100L, playbackId = "pb-B", buffering = false))
        waitFor("crossfade media.rise confirmed") { host.calls.any { it.first == "media.rise" } }
        val riseArgs = parseArgs(host.calls.last { it.first == "media.rise" }.second)
        assertEquals(cfOpId, riseArgs.longField("opId"), "crossfade rise confirmation must carry the same opId")
        assertEquals(SpotifyPlayer.CROSSFADE_IN_MS, riseArgs.longField("ms"))
    }

    @Test fun `previous at 15s same-URI restart sends media rise with matching opId confirmed=true sameUri=true`() = runBlocking {
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }
        host.post(stateJson("spotify:track:A", "Track A", positionMs = 15_000L, playbackId = "pb-A"))
        waitFor("track A state") { player.state.value?.item?.uri == "spotify:track:A" }

        player.previous()

        val fadeCall = host.calls.lastOrNull { it.first == "media.fade" }
        assertNotNull(fadeCall, "previous() must issue media.fade")
        val opId = parseArgs(fadeCall!!.second).longField("opId")!!

        host.post(stateJson("spotify:track:A", "Track A", positionMs = 120L, playbackId = "pb-A", buffering = false))
        waitFor("media.rise sent for same-URI restart") { host.calls.any { it.first == "media.rise" } }
        val riseArgs = parseArgs(host.calls.last { it.first == "media.rise" }.second)
        assertEquals(opId, riseArgs.longField("opId"))
        assertEquals(true, riseArgs.boolField("confirmed"))
        assertEquals(true, riseArgs.boolField("sameUri"))
    }

    @Test fun `slow track switch and buffering over 4s keeps waiting and sends confirmed media rise with matching opId`() = runBlocking {
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }
        host.post(stateJson("spotify:track:A", "Track A", positionMs = 15_000L, playbackId = "pb-A", nextUri = "spotify:track:B"))
        waitFor("track A state") { player.state.value?.item?.uri == "spotify:track:A" }

        player.next()
        val initialOpId = parseArgs(host.calls.last { it.first == "media.fade" }.second).longField("opId")!!

        delay(2_650)
        assertTrue(host.calls.none { it.first == "media.rise" }, "Must not send media.rise before Track B arrives")
        assertTrue(host.calls.none { it.first == "media.volume" }, "Must not restore prematurely past 2.5s")
        val latestOpId = host.calls.last { it.first == "media.fade" || it.first == "media.ramp" }
            .let { parseArgs(it.second).longField("opId")!! }
        assertTrue(latestOpId >= initialOpId, "Any retry fade/ramp must preserve or increment opId monotonically")

        host.post(stateJson("spotify:track:B", "Track B", positionMs = 0L, playbackId = "pb-B", buffering = true))
        delay(1_600)
        assertTrue(host.calls.none { it.first == "media.rise" }, "Must keep waiting while Track B buffers")

        host.post(stateJson("spotify:track:B", "Track B", positionMs = 80L, playbackId = "pb-B", buffering = false))
        waitFor("media.rise sent after >4s buffering") { host.calls.any { it.first == "media.rise" } }
        val riseArgs = parseArgs(host.calls.last { it.first == "media.rise" }.second)
        assertEquals(latestOpId, riseArgs.longField("opId"))
        assertEquals(true, riseArgs.boolField("confirmed"))
        assertEquals(false, riseArgs.boolField("sameUri"))
    }

    @Test fun `shouldRestartOnPreviousRefused uses 3000ms threshold matching Plan`() {
        assertFalse(SpotifyPlayer.shouldRestartOnPreviousRefused(2_999L, hasBefore = true, hasContext = true))
        assertTrue(SpotifyPlayer.shouldRestartOnPreviousRefused(3_000L, hasBefore = true, hasContext = true))
        assertTrue(SpotifyPlayer.shouldRestartOnPreviousRefused(3_001L, hasBefore = true, hasContext = true))
        assertTrue(SpotifyPlayer.shouldRestartOnPreviousRefused(500L, hasBefore = false, hasContext = true))
        assertTrue(SpotifyPlayer.shouldRestartOnPreviousRefused(500L, hasBefore = true, hasContext = false))
    }
}
