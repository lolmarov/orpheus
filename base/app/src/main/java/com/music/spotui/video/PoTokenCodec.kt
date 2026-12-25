/* SPDX-License-Identifier: GPL-3.0-only
 * Adapted from TeamNewPipe/NewPipe JavaScriptUtil.kt.
 */
package com.music.spotui.video

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.net.URLEncoder

class PoTokenException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Pure JVM helpers for YouTube Web Anti-Abuse (BotGuard) challenge/token coding
 * and attaching `pot=` query parameters to `googlevideo.com` URLs.
 */
object PoTokenCodec {
    /**
     * Parses the raw response body from `/api/jnn/v1/Create` into a JSON object
     * suitable for passing directly to `runBotGuard(...)` inside `po_token.html`.
     */
    fun parseChallengeData(rawChallengeData: String): String {
        val scrambled = JsonParser.array().from(rawChallengeData)
        val challengeData = if (scrambled.size > 1 && scrambled.isString(1)) {
            val descrambled = descramble(scrambled.getString(1))
            JsonParser.array().from(descrambled)
        } else {
            scrambled.getArray(0)
        }

        val messageId = challengeData.getString(0)
        val interpreterHash = challengeData.getString(3)
        val program = challengeData.getString(4)
        val globalName = challengeData.getString(5)
        val clientExperimentsStateBlob = challengeData.getString(7)

        val safeScript = challengeData.getArray(1, null)?.firstOrNull { it is String } as? String
        val trustedUrl = challengeData.getArray(2, null)?.firstOrNull { it is String } as? String

        return JsonWriter.string(
            JsonObject.builder()
                .value("messageId", messageId)
                .`object`("interpreterJavascript")
                .value("privateDoNotAccessOrElseSafeScriptWrappedValue", safeScript)
                .value("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", trustedUrl)
                .end()
                .value("interpreterHash", interpreterHash)
                .value("program", program)
                .value("globalName", globalName)
                .value("clientExperimentsStateBlob", clientExperimentsStateBlob)
                .done(),
        )
    }

    /**
     * Parses the raw response body from `/api/jnn/v1/GenerateIT` into
     * `(jsUint8ArrayLiteral, expirationSeconds)`.
     */
    fun parseIntegrityTokenData(rawIntegrityTokenData: String): Pair<String, Long> {
        val arr = JsonParser.array().from(rawIntegrityTokenData)
        return base64ToU8(arr.getString(0)) to arr.getLong(1)
    }

    /** Encodes a UTF-8 identifier as a JavaScript `new Uint8Array([...])` literal. */
    fun stringToU8(identifier: String): String =
        newUint8Array(identifier.toByteArray(Charsets.UTF_8))

    /** Converts comma-separated JS `Uint8Array.toString()` bytes into URL-safe Base64. */
    fun u8ToBase64(poToken: String): String {
        val trimmed = poToken.trim()
        if (trimmed.isEmpty()) throw PoTokenException("Empty poToken byte array")
        return trimmed.split(',')
            .map { it.trim().toUByte().toByte() }
            .toByteArray()
            .toByteString()
            .base64()
            .replace('+', '-')
            .replace('/', '_')
    }

    /** Appends `&pot=<encoded>` to a `googlevideo.com` URL when missing and [poToken] is non-blank. */
    fun appendPotParam(url: String, poToken: String?): String {
        val pot = poToken?.trim().orEmpty()
        if (pot.isEmpty() || url.isBlank()) return url
        val queryStart = url.indexOf('?')
        if (queryStart >= 0) {
            val fragmentStart = url.indexOf('#', startIndex = queryStart)
            val query = if (fragmentStart >= 0) url.substring(queryStart + 1, fragmentStart) else url.substring(queryStart + 1)
            val hasPot = query.split('&').any { it == "pot" || it.startsWith("pot=") }
            if (hasPot) return url
        }
        val encoded = URLEncoder.encode(pot, "UTF-8")
        val sep = if (queryStart >= 0) '&' else '?'
        return "$url${sep}pot=$encoded"
    }

    private fun descramble(scrambledChallenge: String): String =
        base64ToBytes(scrambledChallenge)
            .map { (it + 97).toByte() }
            .toByteArray()
            .decodeToString()

    private fun base64ToU8(base64: String): String =
        newUint8Array(base64ToBytes(base64))

    private fun newUint8Array(bytes: ByteArray): String =
        "new Uint8Array([" + bytes.joinToString(separator = ",") { it.toUByte().toString() } + "])"

    private fun base64ToBytes(base64: String): ByteArray {
        val normalized = base64
            .replace('-', '+')
            .replace('_', '/')
            .replace('.', '=')
        return (normalized.decodeBase64() ?: throw PoTokenException("Cannot base64 decode")).toByteArray()
    }
}
