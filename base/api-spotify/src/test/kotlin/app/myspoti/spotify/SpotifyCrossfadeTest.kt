package app.myspoti.spotify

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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class SpotifyCrossfadeTest {
    private class FakeHost : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        val calls = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun evaluate(script: String) {
            val m = Regex("""Orpheus\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val id = m.groupValues[1]
            val method = m.groupValues[2]
            calls += method to m.groupValues[3]
            val valueJson = when (method) {
                "media.state" -> """{"paused":false,"muted":false,"level":1.0,"own":1.0,"time":195.0,"readyState":4,"networkState":1,"active":true,"playerVolume":1.0}"""
                else -> "null"
            }
            messages.emit("""{"type":"result","id":$id,"ok":true,"value":$valueJson}""")
        }

        suspend fun post(json: String) = messages.emit(json)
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

    @Test fun `arms crossfade fade-out when external Hub queue has a next track even if s next is null`() = runBlocking {
        player.crossfadeSeconds = 6
        player.hasExternalNext = { true }
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }

        val now = System.currentTimeMillis()
        host.post(
            """{"type":"state","state":{"track":{"kind":"track","uri":"spotify:track:A","uid":"uA","name":"A","durationMs":200000},"contextUri":"spotify:track:A","next":null,"isPaused":false,"isBuffering":false,"positionMs":196000,"timestamp":$now,"restrictions":{}}}""",
        )
        waitFor("media.fade armed") { host.calls.any { it.first == "media.fade" } }
        assertTrue(host.calls.any { it.first == "media.fade" && "\"steps\"" in it.second })
    }

    @Test fun `fadeIn sends media rise on bridge`() = runBlocking {
        host.post("""{"type":"ready"}""")
        waitFor("bridge ready") { bridge.ready.value }
        player.fadeIn(600L)
        waitFor("media.rise sent") { host.calls.any { it.first == "media.rise" } }
        assertTrue(host.calls.any { it.first == "media.rise" && "\"ms\":600" in it.second })
    }
}
