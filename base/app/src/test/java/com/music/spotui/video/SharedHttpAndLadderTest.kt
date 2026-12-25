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
import org.junit.Assert.assertNull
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

    @Test
    fun signedInPlaybackSharesOnePlayerResponseBetweenAudioAndVideo() {
        val calls = mutableListOf<String>()
        YouTubeSource.clearAccountCaches()
        YouTubeSource.isMainThreadCheck = { false }
        YouTubeSource.accountPlaybackEnabledProvider = { true }
        YouTubeSource.sigCipherBrokenUntilMs = Long.MAX_VALUE
        YouTubeSource.authenticatedDirectFetcher = { id, _, _, _ ->
            calls += "account"
            buildJsonObject {
                put("client", "WEB_REMIX")
                putJsonObject("playabilityStatus") { put("status", "OK") }
                putJsonObject("videoDetails") { put("videoId", id) }
                putJsonObject("streamingData") {
                    putJsonArray("adaptiveFormats") {
                        for ((tag, mime) in listOf(251 to "audio/webm", 136 to "video/mp4")) {
                            add(buildJsonObject {
                                put("itag", tag)
                                put("mimeType", mime)
                                put("url", "https://rr1.googlevideo.com/videoplayback?itag=$tag")
                                if (tag == 136) { put("width", 1280); put("height", 720) }
                            })
                        }
                    }
                }
            }
        }
        YouTubeSource.visionOsFetcher = { _, _, _ -> calls += "guest"; error("guest") }
        YouTubeSource.androidVrFetcher = { _, _, _ -> calls += "guest"; error("guest") }
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        val audio = YouTubeSource.playbackInfo(url)
        val video = YouTubeSource.playbackInfo(url, requireVideo = true)
        assertEquals(listOf("account"), calls)
        assertSame(audio, video)
        assertTrue(video.videoOnlyStreams.isNotEmpty())
        YouTubeSource.playbackInfo(url, fresh = true, requireVideo = true)
        assertEquals(listOf("account", "account"), calls)
    }

    @Test
    fun explicitAccountChallengeDoesNotLaunchGuestRequests() {
        val calls = mutableListOf<String>()
        YouTubeSource.clearAccountCaches()
        YouTubeSource.isMainThreadCheck = { false }
        YouTubeSource.accountPlaybackEnabledProvider = { true }
        YouTubeSource.sigCipherBrokenUntilMs = Long.MAX_VALUE
        YouTubeSource.authenticatedDirectFetcher = { _, _, _, _ ->
            calls += "account"
            buildJsonObject {
                put("client", "WEB_REMIX")
                putJsonObject("playabilityStatus") {
                    put("status", "LOGIN_REQUIRED")
                    put("reason", "Sign in to confirm you're not a bot")
                }
            }
        }
        YouTubeSource.visionOsFetcher = { _, _, _ -> calls += "guest"; error("guest") }
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        for (fresh in listOf(false, true)) {
            val cause = runCatching { YouTubeSource.playbackInfo(url, fresh, true) }.exceptionOrNull()
            assertTrue(cause is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException)
        }
        assertEquals(listOf("account", "account"), calls)
    }

    @Test
    fun videoOnlyFallbackStillUsesSignedInAccountHandler() {
        val calls = mutableListOf<String>()
        YouTubeSource.clearAccountCaches()
        YouTubeSource.isMainThreadCheck = { false }
        YouTubeSource.accountPlaybackEnabledProvider = { true }
        YouTubeSource.sigCipherBrokenUntilMs = Long.MAX_VALUE
        var callNum = 0
        YouTubeSource.authenticatedDirectFetcher = { id, _, _, _ ->
            callNum++
            calls += "account_$callNum"
            buildJsonObject {
                put("client", if (callNum == 1) "WEB_REMIX" else "TVHTML5")
                putJsonObject("playabilityStatus") { put("status", "OK") }
                putJsonObject("videoDetails") { put("videoId", id) }
                putJsonObject("streamingData") {
                    putJsonArray("adaptiveFormats") {
                        add(buildJsonObject {
                            put("itag", 251)
                            put("mimeType", "audio/webm")
                            put("url", "https://rr1.googlevideo.com/videoplayback?itag=251")
                        })
                        if (callNum >= 2) {
                            add(buildJsonObject {
                                put("itag", 136)
                                put("mimeType", "video/mp4")
                                put("width", 1280)
                                put("height", 720)
                                put("url", "https://rr1.googlevideo.com/videoplayback?itag=136")
                            })
                        }
                    }
                }
            }
        }
        YouTubeSource.visionOsFetcher = { _, _, _ -> calls += "guest"; error("guest") }
        YouTubeSource.androidVrFetcher = { _, _, _ -> calls += "guest"; error("guest") }
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        val video = YouTubeSource.playbackInfo(url, fresh = false, requireVideo = true)
        assertTrue(video.videoOnlyStreams.isNotEmpty())
        assertEquals(listOf("account_1", "account_2"), calls)
    }

    @Test
    fun singleFlightCacheClearPreventsStaleInFlightRepopulation() {
        val cache = SingleFlightCache<String, String>(capacity = 8, ttlMs = 60_000L)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val exec = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val future = exec.submit<String> {
                cache.get("k") {
                    entered.countDown()
                    release.await()
                    "stale"
                }
            }
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            cache.clear()
            release.countDown()
            assertEquals("stale", future.get(2, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, cache.cachedSize)
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun throttleDeobfuscationFailureOnNParamDoesNotReturnThrottledUrl() {
        val fmt = buildJsonObject {
            put("itag", 251)
            put("mimeType", "audio/webm")
            put("url", "https://rr1.googlevideo.com/videoplayback?itag=251&n=OBFUSCATED")
        }
        val resolved = YtmPlaybackInfo.resolveAuthenticatedFormatUrl(
            videoId = "dQw4w9WgXcQ",
            format = fmt,
            deobfuscateThrottle = { _, _ -> throw org.schabi.newpipe.extractor.exceptions.ParsingException("n failed") },
        )
        assertNull(resolved)
    }
}
