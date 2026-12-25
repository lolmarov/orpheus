package com.music.spotui.video

import app.myspoti.extensions.SafeNet
import app.myspoti.extensions.SharedHttp
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.ProxyGate
import com.music.spotui.extensions.OkHttpSourcesAuthTransport
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedHttpAndLadderTest {

    @After
    fun tearDown() {
        YouTubeSource.visionOsFetcher = null
        YouTubeSource.androidVrFetcher = null
        YouTubeSource.authenticatedPlayerFetcher = null
        YouTubeSource.authenticatedDirectFetcher = null
        YouTubeSource.accountPlaybackEnabledProvider = { false }
        YouTubeSource.isMainThreadCheck = { false }
        YouTubeSource.elapsedClockMs = { System.currentTimeMillis() }
        YouTubeSource.clearAccountCaches()
    }

    @Test
    fun allCoreHttpClientsShareRootPoolAndDispatcher() {
        val gatewayClient = OkHttpSourcesAuthTransport.defaultHttpClient()
        assertSame(SharedHttp.connectionPool, SafeNet.client.connectionPool)
        assertSame(SharedHttp.dispatcher, SafeNet.client.dispatcher)
        assertSame(SharedHttp.connectionPool, MyspotiRuntime.apiHttp.connectionPool)
        assertSame(SharedHttp.dispatcher, MyspotiRuntime.apiHttp.dispatcher)
        assertSame(SharedHttp.connectionPool, YouTubeSource.http.connectionPool)
        assertSame(SharedHttp.dispatcher, YouTubeSource.http.dispatcher)
        assertSame(SharedHttp.connectionPool, gatewayClient.connectionPool)
        assertSame(SharedHttp.dispatcher, gatewayClient.dispatcher)
        // Shared ProxySelector identity is required for OkHttp Address equality / TLS reuse.
        assertSame(ProxyGate.selector(), MyspotiRuntime.apiHttp.proxySelector)
        assertSame(ProxyGate.selector(), YouTubeSource.http.proxySelector)
    }

    @Test
    fun fastClientLadderOrdersVisionOsBeforeAndroidVrBeforeAuth() {
        val order = mutableListOf<String>()
        val fakeInfo = StreamInfo(
            ServiceList.YouTube.serviceId,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            StreamType.VIDEO_STREAM,
            "dQw4w9WgXcQ",
            "Test",
            0,
        )
        val result = YouTubeSource.runFastClientLadder(
            listOf(
                YouTubeSource.FastClientProbe("visionos") { order += "visionos"; throw YtmPlaybackInfo.FastUnavailable("playability") },
                YouTubeSource.FastClientProbe("android_vr") { order += "android_vr"; null },
                YouTubeSource.FastClientProbe("auth") { order += "auth"; fakeInfo },
            ),
        )
        assertSame(fakeInfo, result)
        assertEquals(listOf("visionos", "android_vr", "auth"), order)
    }

    @Test
    fun sigCipherCircuitBreakerSkipsCipherAndRetriesDirectTv() {
        var nowMs = 10_000L
        val calls = mutableListOf<Pair<String?, Boolean>>()
        YouTubeSource.elapsedClockMs = { nowMs }
        YouTubeSource.isMainThreadCheck = { false }
        YouTubeSource.accountPlaybackEnabledProvider = { true }
        YouTubeSource.authenticatedDirectFetcher = { _, _, po, requireDirect ->
            calls += po to requireDirect
            if (requireDirect) {
                buildJsonObject {
                    put("client", "TVHTML5")
                    putJsonObject("playabilityStatus") { put("status", "OK") }
                    putJsonObject("videoDetails") {
                        put("videoId", "dQw4w9WgXcQ")
                        put("title", "Test")
                        put("lengthSeconds", "200")
                    }
                    putJsonObject("streamingData") {
                        putJsonArray("adaptiveFormats") {
                            add(
                                buildJsonObject {
                                    put("itag", 251)
                                    put("mimeType", "audio/webm; codecs=\"opus\"")
                                    put("url", "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=251")
                                },
                            )
                        }
                    }
                }
            } else {
                // Force cipher-only response; NewPipe deobfuscateSignature throws ParsingException or fails off-device.
                buildJsonObject {
                    put("client", "WEB_REMIX")
                    putJsonObject("playabilityStatus") { put("status", "OK") }
                    putJsonObject("videoDetails") {
                        put("videoId", "dQw4w9WgXcQ")
                        put("title", "Test")
                        put("lengthSeconds", "200")
                    }
                    putJsonObject("streamingData") {
                        putJsonArray("adaptiveFormats") {
                            add(
                                buildJsonObject {
                                    put("itag", 251)
                                    put("mimeType", "audio/webm; codecs=\"opus\"")
                                    put("signatureCipher", "s=ABCDEF&url=https%3A%2F%2Frr1---sn-abc.googlevideo.com%2Fvideoplayback")
                                },
                            )
                        }
                    }
                }
            }
        }

        assertTrue(YouTubeSource.shouldAllowSignatureCipher(nowMs, YouTubeSource.sigCipherBrokenUntilMs))
        // Simulate cooldown already tripped by ParsingException.
        YouTubeSource.sigCipherBrokenUntilMs = nowMs + 600_000L
        assertFalse(YouTubeSource.shouldAllowSignatureCipher(nowMs, YouTubeSource.sigCipherBrokenUntilMs))

        val rescued = YouTubeSource.fetchAuthenticatedViaAccount("dQw4w9WgXcQ")
        assertNotNull(rescued)
        assertEquals(1, calls.size)
        assertEquals(null to true, calls[0])

        // After cooldown expires, cipher path is allowed again.
        nowMs += 600_001L
        assertTrue(YouTubeSource.shouldAllowSignatureCipher(nowMs, YouTubeSource.sigCipherBrokenUntilMs))
    }
}
