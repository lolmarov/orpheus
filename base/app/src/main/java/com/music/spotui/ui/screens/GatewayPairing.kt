package com.music.spotui.ui.screens

import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal enum class PairingError { EMPTY, URL, CODE }

internal sealed interface PairingInput {
    data class Valid(val target: PairingTarget) : PairingInput
    data class Invalid(val reason: PairingError) : PairingInput
}

internal class PairingTarget(
    val baseUrl: String,
    val claimUrl: String,
    val code: String,
) {
    override fun toString(): String = "PairingTarget"
}

/** Secure simple pairing for the bundled `dev.mark.lossless` extension only. */
internal object GatewayPairing {
    const val URL_KEY = "gateway_url"
    const val TOKEN_KEY = "gateway_token"

    private const val MAX_URL_LENGTH = 2048
    private const val MAX_RESPONSE_BYTES = 4096
    private const val CLAIM_PATH = "/v1/pair/claim"
    private val CODE_RE = Regex("^[A-Za-z0-9_-]{12,64}$")
    private val TOKEN_RE = Regex("^[A-Za-z0-9_-]{43}$")
    private val SEGMENT_RE = Regex("^[A-Za-z0-9._~-]+$")
    private val LABEL_RE = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
    private val WHITESPACE_RE = Regex("\\s+")
    private val JSON = Json { isLenient = false }
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /** Dedicated transport: no redirects, retries, cookies or added interceptors; bounded time. */
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** Accepts a combined `https://host.ts.net[/prefix]#code` or two whitespace-separated fields. */
    fun parse(raw: String): PairingInput {
        val input = raw.trim()
        if (input.isEmpty()) return PairingInput.Invalid(PairingError.EMPTY)

        val hash = input.indexOf('#')
        if (hash >= 0) {
            if (input.indexOf('#', hash + 1) >= 0) return PairingInput.Invalid(PairingError.URL)
            return validate(input.substring(0, hash), input.substring(hash + 1))
        }

        val parts = input.split(WHITESPACE_RE)
        if (parts.size != 2) {
            return PairingInput.Invalid(
                if (parts.size == 1 && validateBaseUrl(parts[0]) == null) PairingError.URL else PairingError.CODE,
            )
        }
        return validate(parts[0], parts[1])
    }

    /** Parses a bounded server response; only a 43-character base64url device token is accepted. */
    fun parseClaimResponse(body: String): String? {
        if (body.toByteArray(Charsets.UTF_8).size > MAX_RESPONSE_BYTES) return null
        val root = runCatching { JSON.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val primitive = root["device_token"] as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.content.takeIf(TOKEN_RE::matches)
    }

    /**
     * Claims [PairingTarget] with its pair code. Cancellation cancels the active OkHttp call;
     * failures and cancellation are represented without echoing any input or response text.
     */
    suspend fun claim(target: PairingTarget, factory: Call.Factory = http): String? {
        if (validateBaseUrl(target.baseUrl) != target.baseUrl || target.claimUrl != target.baseUrl + CLAIM_PATH) return null
        if (!CODE_RE.matches(target.code)) return null
        val url = target.claimUrl.toHttpUrlOrNull() ?: return null
        val payload = buildJsonObject { put("pair_code", JsonPrimitive(target.code)) }.toString()
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .build()
        val call = factory.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val token = runCatching {
                        response.use { r -> if (r.code == 200) readBounded(r)?.let(::parseClaimResponse) else null }
                    }.getOrNull()
                    if (cont.isActive) cont.resume(token)
                }
            })
        }
    }

    fun isConnected(id: String): Boolean = storedString(id, TOKEN_KEY)?.isNotBlank() == true

    fun clearToken(id: String) {
        if (!isOriginalBundled(id)) return
        Extensions.setSetting(id, TOKEN_KEY, null)
        runCatching { com.music.spotui.extensions.GatewayAuthManager.onManualDisconnect() }
    }

    /** Saves the paired URL and token as JSON strings; an old token is dropped before a URL change. */
    fun savePairing(id: String, target: PairingTarget, token: String): Boolean {
        if (!isOriginalBundled(id) || !TOKEN_RE.matches(token)) return false
        if (validateBaseUrl(target.baseUrl) != target.baseUrl || target.claimUrl != target.baseUrl + CLAIM_PATH) return false
        if (storedString(id, URL_KEY) != target.baseUrl) Extensions.setSetting(id, TOKEN_KEY, null)
        Extensions.setSetting(id, URL_KEY, JsonPrimitive(target.baseUrl).toString())
        Extensions.setSetting(id, TOKEN_KEY, JsonPrimitive(token).toString())
        runCatching { com.music.spotui.extensions.GatewayAuthManager.recordManualPairing(target.baseUrl, token) }
        return true
    }

    private fun isOriginalBundled(id: String): Boolean =
        id == Extensions.BUNDLED_LOSSLESS_ID && Extensions.registry.value.find(id)?.source == "bundled"

    private fun validate(urlPart: String, codePart: String): PairingInput {
        val base = validateBaseUrl(urlPart) ?: return PairingInput.Invalid(PairingError.URL)
        if (!CODE_RE.matches(codePart)) return PairingInput.Invalid(PairingError.CODE)
        return PairingInput.Valid(PairingTarget(base, base + CLAIM_PATH, codePart))
    }

    private fun validateBaseUrl(raw: String): String? {
        if (raw.length !in 1..MAX_URL_LENGTH || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.isAbsolute || uri.scheme?.lowercase(Locale.US) != "https") return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val port = uri.port
        if (port != -1 && port != 443 && port != 10000) return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (!validHost(host)) return null
        val authority = uri.rawAuthority?.lowercase(Locale.US) ?: return null
        val explicitPort = if (port == 10000) "$host:10000" else null
        if (authority != host && authority != "$host:443" && authority != explicitPort) return null

        var path = uri.rawPath ?: ""
        if (path == "/") path = ""
        else if (path.endsWith("/")) path = path.dropLast(1)
        if (path.isNotEmpty()) {
            if (!path.startsWith("/")) return null
            val segments = path.substring(1).split('/')
            if (segments.any { it == "." || it == ".." || !SEGMENT_RE.matches(it) }) return null
        }
        return "https://$host${if (port == 10000) ":10000" else ""}$path"
    }

    private fun validHost(host: String): Boolean {
        if (host.length !in 1..253 || host.length <= ".ts.net".length || !host.endsWith(".ts.net")) return false
        return host.split('.').all(LABEL_RE::matches)
    }

    private fun readBounded(response: Response): String? {
        val body = response.body
        if (body.contentLength() > MAX_RESPONSE_BYTES) return null
        val source = body.source()
        val buffer = Buffer()
        val limit = MAX_RESPONSE_BYTES + 1L
        while (buffer.size < limit) {
            val read = source.read(buffer, limit - buffer.size)
            if (read == -1L) break
        }
        if (buffer.size > MAX_RESPONSE_BYTES) return null
        return buffer.readUtf8()
    }

    private fun storedString(id: String, key: String): String? =
        Extensions.settingValues(id)[key]?.let { raw ->
            runCatching { JSON.parseToJsonElement(raw).jsonPrimitive.contentOrNull }.getOrNull()
        }
}
