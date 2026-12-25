package app.myspoti.ytmusic

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class ColdStartAndLibraryProgressiveTest {

    @Test
    fun `playlistsProgressive emits page 1 immediately and preserves it if page 2 fails`() = runBlocking {
        var call = 0
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                call++
                if (call == 2) throw IOException("simulated page 2 failure")
                val body = """
                    {
                      "contents": {
                        "singleColumnBrowseResultsRenderer": {
                          "tabs": [{
                            "tabRenderer": {
                              "content": {
                                "sectionListRenderer": {
                                  "contents": [{
                                    "gridRenderer": {
                                      "items": [{
                                        "musicTwoRowItemRenderer": {
                                          "title": {"runs": [{"text": "Mix One"}]},
                                          "navigationEndpoint": {"browseEndpoint": {"browseId": "VLPL1", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_PLAYLIST"}}}}
                                        }
                                      }],
                                      "continuations": [{"nextContinuationData": {"continuation": "tok2"}}]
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
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(null))
                    .build()
            }
            .build()
        val api = InnerTube(http = http, cookies = { "SAPISID=abc" })
        val lib = YtmLibrary(api)
        val emitted = mutableListOf<Pair<Int, Boolean>>()
        val failed = runCatching {
            lib.playlistsProgressive { items, complete ->
                emitted += items.size to complete
            }
        }.isFailure
        assertTrue(failed, "page 2 IO failure should propagate")
        assertEquals(1, emitted.size)
        assertEquals(1, emitted[0].first)
        assertFalse(emitted[0].second, "page 1 must not be marked complete while continuation remains")
    }
}
