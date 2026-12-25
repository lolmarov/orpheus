package app.myspoti.ytmusic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class YtmDualSearchStreamingTest {
    private val authCookie = "PREF=x; SAPISID=sapisid-test; SID=sid-test"

    private fun songShelfJson(videoId: String, title: String, artist: String = "Artist"): String = """
        {
          "contents": {
            "tabbedSearchResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicShelfRenderer": {
                          "title": { "runs": [{ "text": "Songs" }] },
                          "contents": [{
                            "musicResponsiveListItemRenderer": {
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$title", "navigationEndpoint": { "watchEndpoint": { "videoId": "$videoId" } } }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "$artist" }, { "text": " • " }, { "text": "3:30" }] } } }
                              ],
                              "playlistItemData": { "videoId": "$videoId" }
                            }
                          }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
    """.trimIndent()

    private fun emptySearchJson(): String = """{"contents":{}}"""

    private fun okJson(chain: Interceptor.Chain, json: String): Response =
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun `fast anon emits immediately and late auth appends without reordering`() = runBlocking {
        val anonEmitted = CountDownLatch(1)
        val allowAuth = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val isAuth = chain.request().header("Authorization") != null
                if (isAuth) {
                    allowAuth.await(5, TimeUnit.SECONDS)
                    okJson(chain, songShelfJson("vidAUTH0001", "Late Auth Song"))
                } else {
                    okJson(chain, songShelfJson("vidANON0001", "Fast Anon Song"))
                }
            }
            .build()
        val api = InnerTube(client, cookies = { authCookie }, clientVersion = { "1.20260401.01.00" })
        val emissions = ArrayList<YtmLibrary.Companion.YtmSearchProgress>()
        withContext(Dispatchers.IO) {
            YtmLibrary.dualSearchPagesFlow(api, "nightwish", YtmSearchFilter.ALL).collect { prog ->
                emissions += prog
                if (!prog.isComplete) {
                    anonEmitted.countDown()
                    allowAuth.countDown()
                }
            }
        }
        assertTrue(anonEmitted.count == 0L, "anon branch must emit before auth completes")
        assertEquals(2, emissions.size)
        assertFalse(emissions[0].isComplete)
        assertEquals("anon", emissions[0].branch)
        assertEquals(listOf("ytmusic:track:vidANON0001"), emissions[0].page.items.map { (it as YtmParse.Item.Song).track.uri })
        assertTrue(emissions[1].isComplete)
        assertEquals(
            listOf("ytmusic:track:vidANON0001", "ytmusic:track:vidAUTH0001"),
            emissions[1].page.items.map { (it as YtmParse.Item.Song).track.uri },
        )
    }

    @Test
    fun `empty first branch waits for sibling before emitting`() = runBlocking {
        val allowAuth = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().header("Authorization") != null) {
                    allowAuth.await(2, TimeUnit.SECONDS)
                    okJson(chain, songShelfJson("vidAUTH0002", "Only Auth Song"))
                } else {
                    Thread {
                        Thread.sleep(60)
                        allowAuth.countDown()
                    }.start()
                    okJson(chain, emptySearchJson())
                }
            }
            .build()
        val api = InnerTube(client, cookies = { authCookie }, clientVersion = { "1.20260401.01.00" })
        val emissions = withContext(Dispatchers.IO) {
            YtmLibrary.dualSearchPagesFlow(api, "rare", YtmSearchFilter.ALL).toList()
        }
        assertEquals(1, emissions.size)
        assertTrue(emissions[0].isComplete)
        assertEquals(1, emissions[0].page.items.size)
    }

    @Test
    fun `failed first branch waits for sibling success`() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().header("Authorization") != null) {
                    Thread.sleep(50)
                    okJson(chain, songShelfJson("vidAUTH0003", "Recovered Song"))
                } else {
                    throw IOException("anon timeout")
                }
            }
            .build()
        val api = InnerTube(client, cookies = { authCookie }, clientVersion = { "1.20260401.01.00" })
        val emissions = withContext(Dispatchers.IO) {
            YtmLibrary.dualSearchPagesFlow(api, "fallback", YtmSearchFilter.ALL).toList()
        }
        assertEquals(1, emissions.size)
        assertTrue(emissions[0].isComplete)
        assertTrue(emissions[0].anonFailed)
        assertFalse(emissions[0].authFailed)
        assertEquals(1, emissions[0].page.items.size)
    }

    @Test
    fun `unauthenticated runs only anon branch and completes immediately`() = runBlocking {
        val calls = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls.incrementAndGet()
                assertEquals(null, chain.request().header("Authorization"))
                okJson(chain, songShelfJson("vidANON0009", "Anon Only"))
            }
            .build()
        val api = InnerTube(client, cookies = { null }, clientVersion = { "1.20260401.01.00" })
        val emissions = withContext(Dispatchers.IO) {
            YtmLibrary.dualSearchPagesFlow(api, "solo", YtmSearchFilter.ALL).toList()
        }
        assertEquals(1, calls.get())
        assertEquals(1, emissions.size)
        assertTrue(emissions[0].isComplete)
    }
}
