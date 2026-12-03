package app.myspoti.host.android

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginTransportTest {
    @Test fun onlyLoginPostEndpointsOnExactAccountsHostAreRelayed() {
        assertTrue(LoginTransport.allowed("POST", "https://accounts.spotify.com/login/code/send?flow=x"))
        assertTrue(LoginTransport.allowed("post", "https://accounts.spotify.com/login/code/verify"))
        assertTrue(LoginTransport.allowed("POST", "https://accounts.spotify.com/login/password"))
        assertTrue(LoginTransport.allowed("POST", "https://accounts.spotify.com/api/login"))

        assertFalse(LoginTransport.allowed("GET", "https://accounts.spotify.com/login/code/send"))
        assertFalse(LoginTransport.allowed("POST", "http://accounts.spotify.com/login/code/send"))
        assertFalse(LoginTransport.allowed("POST", "https://accounts.spotify.com.evil.test/login/code/send"))
        assertFalse(LoginTransport.allowed("POST", "https://accounts.spotify.com:8443/login/code/send"))
        assertFalse(LoginTransport.allowed("POST", "https://user@accounts.spotify.com/login/code/send"))
        assertFalse(LoginTransport.allowed("POST", "https://accounts.spotify.com/authorize"))
        assertFalse(LoginTransport.allowed("POST", "https://accounts.spotify.com/login/enterprise/discover"))
    }

    @Test fun buildHeadersStripsWebViewMarkersAndKeepsPageHeaders() {
        val given = JSONObject()
            .put("X-Requested-With", "app.myspoti.dev")
            .put("x-requested-with", "app.myspoti.dev")
            .put("Host", "evil.example")
            .put("Content-Length", "999")
            .put("Accept-Encoding", "identity")
            .put("X-CSRF-Token", "csrf-123")
            .put("Content-Type", "application/json;charset=UTF-8")

        val headers = LoginTransport.buildHeaders(
            given = given,
            userAgent = "Mozilla/5.0 (Linux; Android 10; K) Chrome/157.0.0.0 Mobile Safari/537.36",
            referer = "https://accounts.spotify.com/ru/login",
            acceptLanguage = "ru-RU,en-US;q=0.9",
            brands = "\"Not-A.Brand\";v=\"99\", \"Google Chrome\";v=\"157\", \"Chromium\";v=\"157\"",
            cookie = "sp_t=abc; __Host-sp_csrf=xyz",
        )

        assertNull(headers["X-Requested-With"])
        assertNull(headers["Host"])
        assertNull(headers["Content-Length"])
        assertNull(headers["Accept-Encoding"])

        assertEquals("csrf-123", headers["X-CSRF-Token"])
        assertEquals("application/json;charset=UTF-8", headers["Content-Type"])
        assertEquals("application/json, text/plain, */*", headers["Accept"])
        assertEquals("https://accounts.spotify.com", headers["Origin"])
        assertEquals("https://accounts.spotify.com/ru/login", headers["Referer"])
        assertEquals("ru-RU,en-US;q=0.9", headers["Accept-Language"])
        assertEquals("\"Not-A.Brand\";v=\"99\", \"Google Chrome\";v=\"157\", \"Chromium\";v=\"157\"", headers["sec-ch-ua"])
        assertEquals("?1", headers["sec-ch-ua-mobile"])
        assertEquals("\"Android\"", headers["sec-ch-ua-platform"])
        assertEquals("same-origin", headers["Sec-Fetch-Site"])
        assertEquals("cors", headers["Sec-Fetch-Mode"])
        assertEquals("empty", headers["Sec-Fetch-Dest"])
        assertEquals("sp_t=abc; __Host-sp_csrf=xyz", headers["Cookie"])

        val noCookieHeaders = LoginTransport.buildHeaders(
            given = JSONObject(),
            userAgent = "UA",
            referer = "https://accounts.spotify.com/",
            acceptLanguage = "",
            brands = "",
            cookie = "   ",
        )
        assertNull(noCookieHeaders["Cookie"])
        assertEquals("application/json", noCookieHeaders["Content-Type"])
    }
}
