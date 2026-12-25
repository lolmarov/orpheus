/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.web.PageBridge
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The official web app in the hidden page, as its page script (`ytm-page.js`) describes it: signed
 * in or not, its client version, language and country (for the API's requests). Nothing plays there.
 */
class YtmPage(val bridge: PageBridge) {
    /** The page says the account is signed in (its own configuration), null before the page is up. */
    val signedIn: Boolean? get() = bridge.info.value?.let { (it["signedIn"] as? JsonPrimitive)?.booleanOrNull }

    /** The web app's version and language as the page says them (for the API's requests). */
    fun pageInfo(key: String): String? = (bridge.info.value?.get(key) as? JsonPrimitive)?.contentOrNull

    /** The page's Google account index (`SESSION_INDEX`), sanitized, or null if not reported yet. */
    val authUser: String? get() = pageInfo("authUser")?.let(InnerTube::sanitizeAuthUser)

    /** The page's Brand Account / delegated session id (`DELEGATED_SESSION_ID`), or null. */
    val delegatedSessionId: String? get() = pageInfo("delegatedSessionId")?.trim()?.takeIf { it.isNotEmpty() }

    /** The page's Google account data sync id (`DATASYNC_ID`), or null. */
    val dataSyncId: String? get() = pageInfo("dataSyncId")?.trim()?.takeIf { it.isNotEmpty() }

    /** Session identifier bound to BotGuard GVS `poToken` for the active account/visitor. */
    val poTokenSessionIdentifier: String?
        get() = delegatedSessionId
            ?: dataSyncId?.substringBefore("||")?.trim()?.takeIf { it.isNotEmpty() }
            ?: visitorData

    /** The page's `VISITOR_DATA` header/context value, or null. */
    val visitorData: String? get() = pageInfo("visitorData")?.trim()?.takeIf { it.isNotEmpty() }

    /** The page's player `STS` (signatureTimestamp), or null if absent/invalid. */
    val signatureTimestamp: Long? get() = pageInfo("sts")?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    /**
     * Requests `/youtubei/v1/player` from inside the already-authenticated hidden
     * `music.youtube.com` WebView context (zero cookies leave the WebView).
     */
    suspend fun fetchAuthenticatedPlayer(
        videoId: String,
        cpn: String,
        sts: Long? = null,
        waitReadyMs: Long = 0L,
        timeoutMs: Long = 10_000L,
        poToken: String? = null,
    ): JsonObject? {
        if (!Ytm.isVideoId(videoId)) return null
        if (!bridge.ready.value) {
            if (waitReadyMs <= 0L) return null
            val ready = withTimeoutOrNull(waitReadyMs) { bridge.ready.first { it } } ?: false
            if (!ready) return null
        }
        if (signedIn != true) return null
        val args = buildJsonObject {
            put("videoId", videoId)
            put("cpn", cpn)
            if (sts != null && sts > 0L) put("sts", sts)
            if (!poToken.isNullOrBlank()) put("poToken", poToken.trim())
        }
        return bridge.call("fetchPlayer", args, timeoutMs = timeoutMs) as? JsonObject
    }

    companion object {
        /** The page script, bundled as a resource of this module. */
        val SCRIPT: String by lazy {
            YtmPage::class.java.getResourceAsStream("/ytmusic/ytm-page.js")!!.bufferedReader().use { it.readText() }
        }
    }
}
