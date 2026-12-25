package app.myspoti.ytmusic

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class YtmLibrarySubscribedArtistsTest {
    private val cookie = "PREF=x; SAPISID=sapisid-test; SID=sid-test"

    private class RecordingInterceptor(private val answer: (String) -> String) : Interceptor {
        val bodies = java.util.Collections.synchronizedList(ArrayList<String>())

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            bodies += body
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(answer(body).toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun artistItemJson(id: String, name: String): String = """
        {
          "musicResponsiveListItemRenderer": {
            "flexColumns": [
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$name" }] } } },
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
            ],
            "navigationEndpoint": {
              "browseEndpoint": {
                "browseId": "MPLA$id",
                "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" }
                }
              }
            },
            "thumbnail": {
              "musicThumbnailRenderer": {
                "thumbnail": { "thumbnails": [{ "url": "https://img/$id.jpg", "width": 120, "height": 120 }] }
              }
            }
          }
        }
    """.trimIndent()

    private fun page(items: List<String>, continuation: String? = null): String {
        val contItem = if (continuation == null) "" else """
            ,{
              "continuationItemRenderer": {
                "continuationEndpoint": { "continuationCommand": { "token": "$continuation" } }
              }
            }
        """.trimIndent()
        val conts = if (continuation == null) "" else """
            ,"continuations": [{ "nextContinuationData": { "continuation": "$continuation" } }]
        """.trimIndent()
        return """
            {
              "contents": {
                "musicShelfRenderer": {
                  "contents": [${items.joinToString(",")}$contItem]$conts
                }
              }
            }
        """.trimIndent()
    }

    @Test
    fun subscribedArtistsLoadsOnlyExplicitSubscriptionsAndPaginates() = runBlocking {
        val firstPage = page(listOf(artistItemJson("UCsub1", "Sub Artist 1")), continuation = "TOKEN_2")
        val secondPage = page(listOf(artistItemJson("UCsub2", "Sub Artist 2")))
        val interceptor = RecordingInterceptor { body ->
            when {
                body.contains("FEmusic_library_corpus_artists") -> firstPage
                body.contains("TOKEN_2") -> secondPage
                else -> error("Unexpected request body: $body")
            }
        }
        val api = InnerTube(
            OkHttpClient.Builder().addInterceptor(interceptor).build(),
            cookies = { cookie },
            clientVersion = { "1.2.3" },
            nowSeconds = { 1_700_000_000 },
        )

        val artists = YtmLibrary(api).subscribedArtists()

        assertEquals(listOf("ytmusic:artist:UCsub1", "ytmusic:artist:UCsub2"), artists.map { it.uri })
        assertTrue(interceptor.bodies.any { it.contains("FEmusic_library_corpus_artists") })
        assertFalse(interceptor.bodies.any { it.contains("FEmusic_library_corpus_track_artists") })
    }
}
