package app.myspoti.extensions

import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExtensionMediaHttpRedirectTest {

    @Test
    fun googlevideoRedirectPreservesPlaybackHeadersAndStripsCredentials() {
        val seen = mutableListOf<okhttp3.Request>()
        val http = ExtensionMediaHttp(
            transport = { req, _ ->
                seen += req
                val code = if (seen.size == 1) 302 else 206
                val builder = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 302) "Found" else "Partial Content")
                    .body("".toResponseBody(null))
                if (code == 302) {
                    builder.header("Location", "https://rr3---sn-test.googlevideo.com/videoplayback?itag=251")
                }
                builder.build()
            },
        )
        val opened = http.open(
            url = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=251",
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 Chrome/131.0.0.0",
                "Origin" to "https://music.youtube.com",
                "Referer" to "https://music.youtube.com/",
                "Authorization" to "Bearer SECRET",
                "Cookie" to "SAPISID=SECRET",
            ),
            fixed = mapOf("Range" to "bytes=524288-"),
        )
        opened.response.close()
        assertEquals(2, seen.size)
        val hopped = seen[1]
        assertEquals("Mozilla/5.0 Chrome/131.0.0.0", hopped.header("User-Agent"))
        assertEquals("https://music.youtube.com", hopped.header("Origin"))
        assertEquals("https://music.youtube.com/", hopped.header("Referer"))
        assertEquals("bytes=524288-", hopped.header("Range"))
        assertNull(hopped.header("Authorization"))
        assertNull(hopped.header("Cookie"))
    }
}
