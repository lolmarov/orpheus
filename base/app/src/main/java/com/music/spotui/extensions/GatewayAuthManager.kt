package com.music.spotui.extensions

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.myspoti.engine.BuildConfig
import app.myspoti.host.android.Logbook
import com.music.spotui.ui.screens.GatewayPairing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Hardware-backed (or JVM test) EC P-256 signing key abstraction for automatic installation registration.
 * Private keys are non-exportable in Android KeyStore.
 */
interface InstallKeySigner {
    /** X.509 SubjectPublicKeyInfo PEM (`-----BEGIN PUBLIC KEY----- ...`). */
    fun publicKeyPem(): String

    /** ASN.1 DER-encoded `SHA256withECDSA` signature over [payload]. */
    fun sign(payload: ByteArray): ByteArray
}

/** Non-exportable EC P-256 key stored in Android KeyStore (`orpheus_sources_install_v1`). */
class AndroidKeyStoreInstallSigner(
    private val alias: String = KEY_ALIAS,
) : InstallKeySigner {
    private val lock = Any()

    private fun ensureKeyStore(): KeyStore {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!ks.containsAlias(alias)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        return ks
    }

    override fun publicKeyPem(): String = synchronized(lock) {
        val ks = ensureKeyStore()
        val cert = ks.getCertificate(alias)
            ?: throw IllegalStateException("AndroidKeyStore certificate missing for $alias")
        encodeSpkiPublicKeyPem(cert.publicKey.encoded)
    }

    override fun sign(payload: ByteArray): ByteArray = synchronized(lock) {
        val ks = ensureKeyStore()
        val privateKey = ks.getKey(alias, null) as? PrivateKey
            ?: throw IllegalStateException("AndroidKeyStore private key missing for $alias")
        Signature.getInstance(ECDSA_ALG).run {
            initSign(privateKey)
            update(payload)
            sign()
        }
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "orpheus_sources_install_v1"
        const val ECDSA_ALG = "SHA256withECDSA"
    }
}

/** Pure JCA EC P-256 signer for JVM unit tests (same SPKI PEM + ASN.1 DER SHA256withECDSA format). */
internal class JcaInstallKeySigner(
    private val keyPair: KeyPair = generateEcP256KeyPair(),
) : InstallKeySigner {
    override fun publicKeyPem(): String = encodeSpkiPublicKeyPem(keyPair.public.encoded)

    override fun sign(payload: ByteArray): ByteArray =
        Signature.getInstance(AndroidKeyStoreInstallSigner.ECDSA_ALG).run {
            initSign(keyPair.private)
            update(payload)
            sign()
        }

    companion object {
        fun generateEcP256KeyPair(): KeyPair =
            KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()
    }
}

internal fun encodeSpkiPublicKeyPem(spkiDer: ByteArray): String {
    val b64 = Base64.getEncoder().encodeToString(spkiDer)
    val lines = b64.chunked(64).joinToString("\n")
    return "-----BEGIN PUBLIC KEY-----\n$lines\n-----END PUBLIC KEY-----"
}

/** Persisted device-bound auth state stored in `orpheus_sources_auth.xml` (excluded from backup/transfer). */
data class GatewayAuthRecord(
    val installationId: String = "",
    val deviceId: String = "",
    val authMode: String = "", // "" | "auto" | "paired"
    val token: String = "",
    val expiresAtMs: Long = 0L,
    val revoked: Boolean = false,
    val lastError: String = "",
    val gatewayUrl: String = "",
)

interface GatewayAuthStore {
    fun load(): GatewayAuthRecord
    fun save(record: GatewayAuthRecord)
}

internal class SharedPrefsGatewayAuthStore(context: Context) : GatewayAuthStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): GatewayAuthRecord = GatewayAuthRecord(
        installationId = prefs.getString(KEY_INSTALLATION_ID, "").orEmpty(),
        deviceId = prefs.getString(KEY_DEVICE_ID, "").orEmpty(),
        authMode = prefs.getString(KEY_AUTH_MODE, "").orEmpty(),
        token = prefs.getString(KEY_TOKEN, "").orEmpty(),
        expiresAtMs = prefs.getLong(KEY_EXPIRES_AT_MS, 0L),
        revoked = prefs.getBoolean(KEY_REVOKED, false),
        lastError = prefs.getString(KEY_LAST_ERROR, "").orEmpty(),
        gatewayUrl = prefs.getString(KEY_GATEWAY_URL, "").orEmpty(),
    )

    override fun save(record: GatewayAuthRecord) {
        prefs.edit()
            .putString(KEY_INSTALLATION_ID, record.installationId)
            .putString(KEY_DEVICE_ID, record.deviceId)
            .putString(KEY_AUTH_MODE, record.authMode)
            .putString(KEY_TOKEN, record.token)
            .putLong(KEY_EXPIRES_AT_MS, record.expiresAtMs)
            .putBoolean(KEY_REVOKED, record.revoked)
            .putString(KEY_LAST_ERROR, record.lastError)
            .putString(KEY_GATEWAY_URL, record.gatewayUrl)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "orpheus_sources_auth"
        const val KEY_INSTALLATION_ID = "installation_id"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_AUTH_MODE = "auth_mode"
        const val KEY_TOKEN = "token"
        const val KEY_EXPIRES_AT_MS = "expires_at_ms"
        const val KEY_REVOKED = "revoked"
        const val KEY_LAST_ERROR = "last_error"
        const val KEY_GATEWAY_URL = "gateway_url"
    }
}

/** HTTP transport abstraction for [GatewayAuthClient]. */
data class SourcesAuthHttpResponse(
    val code: Int,
    val body: String,
)

interface SourcesAuthHttpTransport {
    suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse
}

internal class OkHttpSourcesAuthTransport(
    private val factory: Call.Factory = defaultHttpClient(),
) : SourcesAuthHttpTransport {
    override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("Invalid gateway URL")
        val request = Request.Builder()
            .url(parsed)
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .build()
        val call = factory.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { r ->
                            val text = readBounded(r) ?: throw IOException("Response body too large")
                            SourcesAuthHttpResponse(r.code, text)
                        }
                    }
                    if (cont.isActive) {
                        result.onSuccess { cont.resume(it) }
                            .onFailure { cont.resumeWithException(it) }
                    }
                }
            })
        }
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

    companion object {
        private const val MAX_RESPONSE_BYTES = 16_384
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = app.myspoti.extensions.SharedHttp.baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }
}

/** High-level connection state displayed in Settings -> Audio sources (Lossless). */
enum class GatewayConnectionState {
    UNCONFIGURED,
    CONNECTING,
    CONNECTED_AUTO,
    CONNECTED_PAIRED,
    REVOKED,
    UNAVAILABLE,
}

data class GatewayAuthStatus(
    val state: GatewayConnectionState = GatewayConnectionState.UNCONFIGURED,
    val authMode: String = "",
    val lastError: String = "",
    val gatewayConfigured: Boolean = false,
    val busy: Boolean = false,
)

/** Result of an auto-registration / refresh attempt. */
sealed interface GatewayAuthResult {
    data class ConnectedAuto(val deviceId: String, val token: String, val expiresAtMs: Long) : GatewayAuthResult
    data class PreservedPaired(val gatewayUrl: String) : GatewayAuthResult
    data object Unconfigured : GatewayAuthResult
    data object Revoked : GatewayAuthResult
    data class Unavailable(val reason: String) : GatewayAuthResult
}

/**
 * Testable core engine for zero-touch ECDSA P-256 installation registration & token refresh.
 *
 * Security & lifecycle invariants:
 * - Single-flight [mutex] prevents concurrent duplicate registration requests.
 * - Preserves legacy `0.5.11` manually paired `gateway_url` + `gateway_token` (`auth_mode == "paired"`).
 * - On `403 device_revoked`: persists `revoked = true`, clears extension token, stops auto-registration loops.
 * - Automatically refreshes tokens within [REFRESH_MARGIN_MS] of expiry or once on `401 session_expired`.
 * - Never logs tokens, nonces, or signatures.
 */
class GatewayAuthClient(
    private val defaultGatewayUrl: String,
    private val store: GatewayAuthStore,
    private val signer: InstallKeySigner,
    private val transport: SourcesAuthHttpTransport,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val deviceLabel: () -> String = { defaultDeviceLabel() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val readExtensionGatewaySettings: () -> Pair<String?, String?> = { null to null },
    private val syncExtensionSettings: (url: String?, token: String?) -> Unit = { _, _ -> },
    private val generateInstallationId: () -> String = { UUID.randomUUID().toString() },
    private val probePairedReachable: (suspend (url: String, token: String) -> Boolean)? = null,
) {
    private val mutex = Mutex()
    private val storeLock = Any()
    private val validatedDefaultUrl: String? = validatePublicGatewayUrl(defaultGatewayUrl)
    private val _status = MutableStateFlow(computeStatus(store.load(), busy = false))
    val status: StateFlow<GatewayAuthStatus> = _status.asStateFlow()

    /** Re-evaluates persisted & extension state (including 0.5.11 paired-upgrade migration). */
    fun refreshStatus(): GatewayAuthStatus = synchronized(storeLock) {
        val migrated = migrateLegacyPairedIfNeededLocked(store.load())
        computeStatus(migrated, busy = false).also { _status.value = it }
    }

    /** Re-syncs active persisted credentials into the bundled extension settings (resolves fresh-install startup race). */
    fun syncPersistedToExtension() {
        val rec = synchronized(storeLock) { migrateLegacyPairedIfNeededLocked(store.load()) }
        if (rec.revoked) {
            syncExtensionSettings(null, null)
            return
        }
        if (rec.gatewayUrl.isNotBlank() && rec.token.isNotBlank()) {
            syncExtensionSettings(rec.gatewayUrl, rec.token)
        }
    }

    /**
     * Ensures this installation has an active token:
     * - Stops immediately if `revoked == true`.
     * - Preserves manually paired 0.5.11 or user-paired credentials without overwriting.
     * - Reuses a valid non-expiring auto token (syncing it to extension settings).
     * - Refreshes via `/v1/install/refresh` when within [REFRESH_MARGIN_MS] of expiry (or [forceRefresh]).
     * - Registers via `/v1/install/challenge` + `/v1/install/register` on first run.
     */
    suspend fun ensureRegistered(forceRefresh: Boolean = false): GatewayAuthResult = mutex.withLock {
        val current = synchronized(storeLock) { migrateLegacyPairedIfNeededLocked(store.load()) }

        // 1. Revoked installations MUST NOT auto-re-register in loops (checked BEFORE paired mode).
        if (current.revoked) {
            syncExtensionSettings(null, null)
            _status.value = computeStatus(current, busy = false)
            return@withLock GatewayAuthResult.Revoked
        }

        // 2. Preserve manual pairing: NEVER overwrite with auto-registration,
        //    except when an unreachable legacy *.ts.net / private pairing traps upgrades away from the public default.
        if (current.authMode == AUTH_MODE_PAIRED) {
            val (extUrl, extToken) = readExtensionGatewaySettings()
            val effectiveUrl = current.gatewayUrl.ifBlank { extUrl.orEmpty() }
            val effectiveToken = current.token.ifBlank { extToken.orEmpty() }
            if (effectiveUrl.isNotBlank() && effectiveToken.isNotBlank()) {
                val probe = probePairedReachable
                val shouldMigrateLegacy = validatedDefaultUrl != null &&
                    isLegacyTailscaleOrPrivateUrl(effectiveUrl) &&
                    probe != null &&
                    !runCatching { probe(effectiveUrl, effectiveToken) }.getOrDefault(false)
                if (shouldMigrateLegacy) {
                    synchronized(storeLock) {
                        val cleared = store.load().copy(
                            authMode = "",
                            token = "",
                            deviceId = "",
                            expiresAtMs = 0L,
                            gatewayUrl = validatedDefaultUrl,
                            lastError = "",
                            revoked = false,
                        )
                        store.save(cleared)
                    }
                } else {
                    _status.value = computeStatus(current.copy(gatewayUrl = effectiveUrl, token = effectiveToken), busy = false)
                    return@withLock GatewayAuthResult.PreservedPaired(effectiveUrl)
                }
            }
        }

        val gatewayUrl = validatedDefaultUrl
            ?: validatePublicGatewayUrl(current.gatewayUrl)
        if (gatewayUrl == null) {
            _status.value = computeStatus(current.copy(gatewayUrl = ""), busy = false)
            return@withLock GatewayAuthResult.Unconfigured
        }

        // Ensure a stable installation_id exists before talking to the server.
        val baseRecord = synchronized(storeLock) {
            val latest = store.load()
            if (latest.revoked) return@synchronized latest
            if (latest.authMode == AUTH_MODE_PAIRED) return@synchronized latest
            if (latest.installationId.isBlank()) {
                latest.copy(installationId = generateInstallationId(), gatewayUrl = gatewayUrl).also(store::save)
            } else if (latest.gatewayUrl != gatewayUrl) {
                // Gateway URL changed -> previous token belongs to the old URL.
                latest.copy(gatewayUrl = gatewayUrl, token = "", expiresAtMs = 0L, deviceId = "").also(store::save)
            } else {
                latest
            }
        }
        if (baseRecord.revoked) {
            syncExtensionSettings(null, null)
            _status.value = computeStatus(baseRecord, busy = false)
            return@withLock GatewayAuthResult.Revoked
        }
        if (baseRecord.authMode == AUTH_MODE_PAIRED) {
            _status.value = computeStatus(baseRecord, busy = false)
            return@withLock GatewayAuthResult.PreservedPaired(baseRecord.gatewayUrl)
        }

        val now = clock()
        // 3. Reuse valid auto token if not near expiry and not force-refreshing.
        if (!forceRefresh &&
            baseRecord.authMode == AUTH_MODE_AUTO &&
            baseRecord.token.isNotBlank() &&
            baseRecord.expiresAtMs > now + REFRESH_MARGIN_MS
        ) {
            syncExtensionSettings(gatewayUrl, baseRecord.token)
            _status.value = computeStatus(baseRecord, busy = false)
            return@withLock GatewayAuthResult.ConnectedAuto(baseRecord.deviceId, baseRecord.token, baseRecord.expiresAtMs)
        }

        _status.value = computeStatus(baseRecord, busy = true)

        // 4. Refresh if we already have an auto-registered installation/device and want a fresh token.
        val shouldRefresh = baseRecord.authMode == AUTH_MODE_AUTO && baseRecord.deviceId.isNotBlank()
        val result = if (shouldRefresh) {
            performRefreshOrRegister(gatewayUrl, baseRecord)
        } else {
            performRegister(gatewayUrl, baseRecord)
        }
        _status.value = computeStatus(synchronized(storeLock) { store.load() }, busy = false)
        result
    }

    /** Handles a 401 `session_expired` signal from the extension: attempts one refresh. */
    suspend fun refreshOnUnauthorized(): GatewayAuthResult = ensureRegistered(forceRefresh = true)

    /** Clears legacy paired/revoked state and performs a fresh automatic registration against [validatedDefaultUrl]. */
    suspend fun reconnectAuto(): GatewayAuthResult {
        synchronized(storeLock) {
            val cleared = store.load().copy(
                authMode = "",
                revoked = false,
                token = "",
                deviceId = "",
                expiresAtMs = 0L,
                lastError = "",
                gatewayUrl = validatedDefaultUrl.orEmpty(),
            )
            store.save(cleared)
            syncExtensionSettings(validatedDefaultUrl, null)
            _status.value = computeStatus(cleared, busy = true)
        }
        return ensureRegistered(forceRefresh = true)
    }

    /** Marks the device as revoked after receiving explicit `device_revoked` from the sources gateway. */
    fun markRevoked(): GatewayAuthStatus = synchronized(storeLock) {
        val current = store.load()
        val updated = current.copy(
            revoked = true,
            token = "",
            expiresAtMs = 0L,
            lastError = ERR_DEVICE_REVOKED,
        )
        store.save(updated)
        syncExtensionSettings(null, null)
        computeStatus(updated, busy = false).also { _status.value = it }
    }

    /** Records an explicit manual pairing from the collapsed Advanced Pairing form. */
    fun recordManualPairing(baseUrl: String, token: String) = synchronized(storeLock) {
        val current = store.load()
        val updated = current.copy(
            authMode = AUTH_MODE_PAIRED,
            gatewayUrl = baseUrl,
            token = token,
            expiresAtMs = 0L,
            revoked = false,
            lastError = "",
        )
        store.save(updated)
        _status.value = computeStatus(updated, busy = false)
    }

    /** Called when user explicitly disconnects manual pairing. */
    fun onManualDisconnect() = synchronized(storeLock) {
        val current = store.load()
        val updated = current.copy(
            authMode = "",
            token = "",
            expiresAtMs = 0L,
            revoked = false,
            lastError = "",
            gatewayUrl = validatedDefaultUrl.orEmpty(),
        )
        store.save(updated)
        _status.value = computeStatus(updated, busy = false)
    }

    private fun migrateLegacyPairedIfNeededLocked(record: GatewayAuthRecord): GatewayAuthRecord {
        if (record.authMode.isNotBlank() || record.revoked) return record
        val (extUrl, extToken) = readExtensionGatewaySettings()
        if (!extUrl.isNullOrBlank() && !extToken.isNullOrBlank()) {
            val migrated = record.copy(
                authMode = AUTH_MODE_PAIRED,
                gatewayUrl = extUrl,
                token = extToken,
                revoked = false,
                lastError = "",
            )
            store.save(migrated)
            return migrated
        }
        return record
    }

    private suspend fun fetchChallenge(gatewayUrl: String): ChallengeResult {
        val resp = try {
            transport.postJson("$gatewayUrl$CHALLENGE_PATH", "{}")
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            return ChallengeResult.Failed(ERR_NETWORK)
        }
        if (resp.code == 503) {
            val err = parseErrorCode(resp.body) ?: ERR_AUTO_REGISTER_DISABLED
            return ChallengeResult.Failed(err)
        }
        if (resp.code == 429) return ChallengeResult.Failed(ERR_RATE_LIMITED)
        if (resp.code != 200) return ChallengeResult.Failed(parseErrorCode(resp.body) ?: "http_${resp.code}")

        val root = parseJsonObject(resp.body) ?: return ChallengeResult.Failed(ERR_MALFORMED)
        val challengeId = root.stringOrNull("challenge_id")?.takeIf { it.isNotBlank() }
            ?: return ChallengeResult.Failed(ERR_MALFORMED)
        val nonce = root.stringOrNull("nonce")?.takeIf { it.isNotBlank() }
            ?: return ChallengeResult.Failed(ERR_MALFORMED)
        return ChallengeResult.Ok(challengeId, nonce)
    }

    private suspend fun performRefreshOrRegister(gatewayUrl: String, record: GatewayAuthRecord): GatewayAuthResult {
        when (val ch = fetchChallenge(gatewayUrl)) {
            is ChallengeResult.Failed -> return saveUnavailable(record, ch.reason)
            is ChallengeResult.Ok -> {
                val payload = canonicalInstallPayload(
                    action = "refresh",
                    challengeId = ch.challengeId,
                    nonce = ch.nonce,
                    installationId = record.installationId,
                    appVersion = appVersion,
                )
                val sigB64 = try {
                    Base64.getEncoder().encodeToString(signer.sign(payload.toByteArray(Charsets.UTF_8)))
                } catch (_: Throwable) {
                    return saveUnavailable(record, ERR_SIGNER)
                }
                val reqJson = buildJsonObject {
                    put("installation_id", JsonPrimitive(record.installationId))
                    put("challenge_id", JsonPrimitive(ch.challengeId))
                    put("signature", JsonPrimitive(sigB64))
                    put("app_version", JsonPrimitive(appVersion))
                }.toString()

                val resp = try {
                    transport.postJson("$gatewayUrl$REFRESH_PATH", reqJson)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    return saveUnavailable(record, ERR_NETWORK)
                }
                return handleAuthResponse(gatewayUrl, record, resp, allowFallbackToRegister = true)
            }
        }
    }

    private suspend fun performRegister(gatewayUrl: String, record: GatewayAuthRecord): GatewayAuthResult {
        when (val ch = fetchChallenge(gatewayUrl)) {
            is ChallengeResult.Failed -> return saveUnavailable(record, ch.reason)
            is ChallengeResult.Ok -> {
                val pubPem: String
                val sigB64: String
                try {
                    pubPem = signer.publicKeyPem()
                    val payload = canonicalInstallPayload(
                        action = "register",
                        challengeId = ch.challengeId,
                        nonce = ch.nonce,
                        installationId = record.installationId,
                        appVersion = appVersion,
                    )
                    sigB64 = Base64.getEncoder().encodeToString(signer.sign(payload.toByteArray(Charsets.UTF_8)))
                } catch (_: Throwable) {
                    return saveUnavailable(record, ERR_SIGNER)
                }

                val reqJson = buildJsonObject {
                    put("installation_id", JsonPrimitive(record.installationId))
                    put("public_key_pem", JsonPrimitive(pubPem))
                    put("challenge_id", JsonPrimitive(ch.challengeId))
                    put("signature", JsonPrimitive(sigB64))
                    put("label", JsonPrimitive(deviceLabel().take(80)))
                    put("app_version", JsonPrimitive(appVersion))
                }.toString()

                val resp = try {
                    transport.postJson("$gatewayUrl$REGISTER_PATH", reqJson)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    return saveUnavailable(record, ERR_NETWORK)
                }
                return handleAuthResponse(gatewayUrl, record, resp, allowFallbackToRegister = false)
            }
        }
    }

    private suspend fun handleAuthResponse(
        gatewayUrl: String,
        record: GatewayAuthRecord,
        resp: SourcesAuthHttpResponse,
        allowFallbackToRegister: Boolean,
    ): GatewayAuthResult {
        val errCode = parseErrorCode(resp.body)
        // Only permanently revoke when the server explicitly returns JSON {"error":"device_revoked"}
        // (never on a generic proxy/WAF HTML 403!).
        if (resp.code == 403 && errCode == ERR_DEVICE_REVOKED) {
            val outcome = synchronized(storeLock) {
                val latest = store.load()
                if (latest.authMode == AUTH_MODE_PAIRED) {
                    return@synchronized GatewayAuthResult.PreservedPaired(latest.gatewayUrl)
                }
                val revokedRecord = latest.copy(
                    revoked = true,
                    token = "",
                    expiresAtMs = 0L,
                    lastError = ERR_DEVICE_REVOKED,
                    gatewayUrl = gatewayUrl,
                )
                store.save(revokedRecord)
                syncExtensionSettings(null, null)
                GatewayAuthResult.Revoked
            }
            return outcome
        }
        if (resp.code == 409) {
            return saveUnavailable(record, errCode ?: ERR_KEY_MISMATCH)
        }
        if (resp.code == 503) {
            return saveUnavailable(record, errCode ?: ERR_AUTO_REGISTER_DISABLED)
        }
        if (resp.code == 429) {
            return saveUnavailable(record, ERR_RATE_LIMITED)
        }
        if (allowFallbackToRegister && (resp.code == 404 || resp.code == 401)) {
            // Installation not yet registered on this server (e.g. server reset): register once.
            return performRegister(gatewayUrl, record.copy(deviceId = "", token = "", expiresAtMs = 0L))
        }
        if (resp.code != 200) {
            return saveUnavailable(record, errCode ?: "http_${resp.code}")
        }

        val root = parseJsonObject(resp.body) ?: return saveUnavailable(record, ERR_MALFORMED)
        val token = root.stringOrNull("access_token")?.takeIf { it.isNotBlank() }
            ?: return saveUnavailable(record, ERR_MALFORMED)
        val deviceId = root.stringOrNull("device_id")?.takeIf { it.isNotBlank() } ?: record.deviceId
        val expiresInSec = (root["expires_in"] as? JsonPrimitive)?.longOrNull?.coerceIn(60L, 86_400L * 30)
            ?: DEFAULT_EXPIRES_IN_SEC
        val expiresAtMs = clock() + expiresInSec * 1000L

        return synchronized(storeLock) {
            val latest = store.load()
            if (latest.revoked) {
                syncExtensionSettings(null, null)
                return@synchronized GatewayAuthResult.Revoked
            }
            if (latest.authMode == AUTH_MODE_PAIRED) {
                return@synchronized GatewayAuthResult.PreservedPaired(latest.gatewayUrl)
            }
            val saved = latest.copy(
                installationId = latest.installationId.ifBlank { record.installationId },
                deviceId = deviceId,
                authMode = AUTH_MODE_AUTO,
                token = token,
                expiresAtMs = expiresAtMs,
                revoked = false,
                lastError = "",
                gatewayUrl = gatewayUrl,
            )
            store.save(saved)
            syncExtensionSettings(gatewayUrl, token)
            GatewayAuthResult.ConnectedAuto(deviceId, token, expiresAtMs)
        }
    }

    private fun saveUnavailable(record: GatewayAuthRecord, reason: String): GatewayAuthResult {
        return synchronized(storeLock) {
            val latest = store.load()
            if (latest.revoked) return@synchronized GatewayAuthResult.Revoked
            if (latest.authMode == AUTH_MODE_PAIRED) return@synchronized GatewayAuthResult.PreservedPaired(latest.gatewayUrl)
            val updated = latest.copy(
                installationId = latest.installationId.ifBlank { record.installationId },
                lastError = reason,
            )
            store.save(updated)
            GatewayAuthResult.Unavailable(reason)
        }
    }

    private fun computeStatus(record: GatewayAuthRecord, busy: Boolean): GatewayAuthStatus {
        val configured = validatedDefaultUrl != null || record.gatewayUrl.isNotBlank()
        val state = when {
            record.revoked -> GatewayConnectionState.REVOKED
            busy -> GatewayConnectionState.CONNECTING
            record.authMode == AUTH_MODE_PAIRED && record.token.isNotBlank() -> GatewayConnectionState.CONNECTED_PAIRED
            record.authMode == AUTH_MODE_AUTO && record.token.isNotBlank() && record.lastError.isBlank() ->
                GatewayConnectionState.CONNECTED_AUTO
            !configured -> GatewayConnectionState.UNCONFIGURED
            record.lastError.isNotBlank() -> GatewayConnectionState.UNAVAILABLE
            record.authMode == AUTH_MODE_AUTO && record.token.isNotBlank() -> GatewayConnectionState.CONNECTED_AUTO
            else -> GatewayConnectionState.UNAVAILABLE
        }
        return GatewayAuthStatus(
            state = state,
            authMode = record.authMode,
            lastError = record.lastError,
            gatewayConfigured = configured,
            busy = busy,
        )
    }

    private sealed interface ChallengeResult {
        data class Ok(val challengeId: String, val nonce: String) : ChallengeResult
        data class Failed(val reason: String) : ChallengeResult
    }

    companion object {
        const val AUTH_MODE_AUTO = "auto"
        const val AUTH_MODE_PAIRED = "paired"
        const val CHALLENGE_PATH = "/v1/install/challenge"
        const val REGISTER_PATH = "/v1/install/register"
        const val REFRESH_PATH = "/v1/install/refresh"
        const val REFRESH_MARGIN_MS = 120_000L
        const val DEFAULT_EXPIRES_IN_SEC = 3600L

        const val ERR_DEVICE_REVOKED = "device_revoked"
        const val ERR_KEY_MISMATCH = "key_mismatch"
        const val ERR_AUTO_REGISTER_DISABLED = "auto_register_disabled"
        const val ERR_RATE_LIMITED = "rate_limited"
        const val ERR_NETWORK = "network_error"
        const val ERR_MALFORMED = "malformed_response"
        const val ERR_SIGNER = "keystore_error"

        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
        private val LABEL_RE = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        private val TLD_RE = Regex("^(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})$")
        private val SEGMENT_RE = Regex("^[A-Za-z0-9._~-]+$")
        private val PRIVATE_TLDS = setOf("localhost", "local", "internal", "lan", "home", "corp", "arpa")

        /** Canonical UTF-8 payload signed by ECDSA P-256 for `register` and `refresh`. */
        fun canonicalInstallPayload(
            action: String,
            challengeId: String,
            nonce: String,
            installationId: String,
            appVersion: String,
        ): String = "orpheus-install-v1\n$action\n$challengeId\n$nonce\n$installationId\n$appVersion"

        /** True for legacy Tailscale (`*.ts.net`) or private/invalid HTTPS URLs that cannot serve public zero-touch auth. */
        fun isLegacyTailscaleOrPrivateUrl(raw: String): Boolean {
            val clean = validatePublicGatewayUrl(raw) ?: return true
            val host = runCatching { URI(clean).host?.lowercase(Locale.US) }.getOrNull() ?: return true
            return host == "ts.net" || host.endsWith(".ts.net")
        }

        /**
         * Validates a public HTTPS sources gateway origin/base URL:
         * - `https://` only
         * - No userinfo, query, fragment, whitespace, quotes, or control chars
         * - Rejects port `9443` and empty/malformed ports
         * - Requires valid DNS labels + alphabetic/punycode TLD (blocks all IPv4/IPv6/shorthand/octal/hex IPs and trailing dots)
         * - Rejects private/local TLDs (`.localhost`, `.local`, `.internal`, `.lan`, `.home`, `.corp`, `.arpa`)
         */
        fun validatePublicGatewayUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.length !in 1..2048 || trimmed.any { it.isWhitespace() || it.isISOControl() || it == '\\' || it == '"' }) {
                return null
            }
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            val port = uri.port
            if (port == 9443) return null
            if (port != -1 && port !in 1..65535) return null
            val host = uri.host?.lowercase(Locale.US) ?: return null
            if (host.length !in 1..253 || host.endsWith(".") || host.contains(':') || host.startsWith("[")) return null
            val labels = host.split('.')
            if (labels.size < 2) return null
            if (labels.any { !LABEL_RE.matches(it) }) return null
            val tld = labels.last()
            if (!TLD_RE.matches(tld) || tld in PRIVATE_TLDS) return null
            val authority = uri.rawAuthority?.lowercase(Locale.US) ?: return null
            val validAuthority = authority == host || (port != -1 && authority == "$host:$port")
            if (!validAuthority) return null

            var path = uri.rawPath.orEmpty()
            if (path == "/") path = ""
            else if (path.endsWith("/")) path = path.dropLast(1)
            if (path.isNotEmpty()) {
                if (!path.startsWith("/")) return null
                val segments = path.substring(1).split('/')
                if (segments.any { it.isEmpty() || it == "." || it == ".." || !SEGMENT_RE.matches(it) }) return null
            }
            val portSuffix = if (port != -1 && port != 443) ":$port" else ""
            return "https://$host$portSuffix$path"
        }

        private fun parseJsonObject(body: String): JsonObject? =
            runCatching { JSON.parseToJsonElement(body) as? JsonObject }.getOrNull()

        private fun parseErrorCode(body: String): String? =
            parseJsonObject(body)?.stringOrNull("error")?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }

        private fun JsonObject.stringOrNull(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        private fun defaultDeviceLabel(): String {
            val parts = listOfNotNull(
                Build.MANUFACTURER?.trim()?.takeIf { it.isNotBlank() },
                Build.MODEL?.trim()?.takeIf { it.isNotBlank() },
            )
            return if (parts.isEmpty()) "Android" else parts.joinToString(" ")
        }
    }
}

/**
 * App-wide singleton orchestrating zero-touch sources gateway registration, token refresh,
 * network recovery retry, and syncing credentials into the bundled `dev.mark.lossless` extension.
 */
object GatewayAuthManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val networkWatcherRegistered = AtomicBoolean(false)
    private val initLock = Any()

    @Volatile
    private var appContext: Application? = null

    @Volatile
    private var client: GatewayAuthClient? = null

    private val _status = MutableStateFlow(GatewayAuthStatus())
    val status: StateFlow<GatewayAuthStatus> = _status.asStateFlow()

    private fun ensureClient(context: Context): GatewayAuthClient {
        client?.let { return it }
        return synchronized(initLock) {
            client?.let { return it }
            val app = context.applicationContext as? Application
            if (app != null) appContext = app
            val created = GatewayAuthClient(
                defaultGatewayUrl = BuildConfig.SOURCES_GATEWAY_URL,
                store = SharedPrefsGatewayAuthStore(context.applicationContext),
                signer = AndroidKeyStoreInstallSigner(),
                transport = OkHttpSourcesAuthTransport(),
                appVersion = BuildConfig.VERSION_NAME,
                readExtensionGatewaySettings = ::readBundledExtensionGateway,
                syncExtensionSettings = ::syncBundledExtensionGateway,
                probePairedReachable = { url, token -> probeStatusCode(url, token) == 200 },
            )
            client = created
            scope.launch {
                created.status.collect { _status.value = it }
            }
            created
        }
    }

    /**
     * Non-blocking startup entry point called from [com.music.spotui.di.Graph.init] after `Extensions.init`.
     * Never blocks main thread or playback.
     */
    fun ensureRegisteredAsync(application: Application) {
        val c = ensureClient(application)
        registerNetworkCallbackOnce(application)
        scope.launch {
            runCatching { c.ensureRegistered(forceRefresh = false) }
                .onFailure { Logbook.log("sources-auth: background register error: ${it.javaClass.simpleName}") }
        }
    }

    /** Re-syncs any persisted gateway credentials into bundled `dev.mark.lossless` after install/start. */
    fun syncPersistedToExtension() {
        val c = client ?: appContext?.let(::ensureClient) ?: return
        runCatching { c.syncPersistedToExtension() }
    }

    /** Returns true if [url] points to the configured sources gateway origin (e.g. `/v1/grants/<id>`). */
    fun matchesGatewayOrigin(url: String): Boolean {
        val reqUri = runCatching { URI(url) }.getOrNull() ?: return false
        val reqHost = reqUri.host?.lowercase(Locale.US) ?: return false
        val reqPort = if (reqUri.port != -1) reqUri.port else if (reqUri.scheme.equals("https", true)) 443 else 80
        val candidates = listOfNotNull(
            GatewayAuthClient.validatePublicGatewayUrl(BuildConfig.SOURCES_GATEWAY_URL),
            readBundledExtensionGateway().first?.let(GatewayAuthClient::validatePublicGatewayUrl),
        )
        return candidates.any { base ->
            val u = runCatching { URI(base) }.getOrNull() ?: return@any false
            val h = u.host?.lowercase(Locale.US) ?: return@any false
            val p = if (u.port != -1) u.port else 443
            reqHost == h && reqPort == p && reqUri.scheme.equals("https", true)
        }
    }

    /** Clears test overrides and cached client state. */
    internal fun resetForTests() {
        ensureReadyForCheckOverride = null
        synchronized(initLock) {
            client = null
        }
    }

    /** Explicit retry triggered by Settings UI («Переподключить»). */
    fun retryNow(context: Context) {
        val c = ensureClient(context)
        scope.launch {
            val res = runCatching { c.ensureRegistered(forceRefresh = true) }.getOrNull()
            if (res is GatewayAuthResult.ConnectedAuto || res is GatewayAuthResult.PreservedPaired) {
                runCatching { com.music.spotui.data.offline.OfflineDownloader.onFlacSourcesRecovered() }
            }
        }
    }

    /** Explicit reset + auto-registration against the default public gateway. */
    suspend fun reconnectAuto(context: Context): GatewayAuthResult {
        val c = ensureClient(context)
        val res = runCatching { c.reconnectAuto() }.getOrElse { GatewayAuthResult.Unavailable(GatewayAuthClient.ERR_NETWORK) }
        if (res is GatewayAuthResult.ConnectedAuto || res is GatewayAuthResult.PreservedPaired) {
            runCatching { com.music.spotui.data.offline.OfflineDownloader.onFlacSourcesRecovered() }
        }
        return res
    }

    @Volatile internal var ensureReadyForCheckOverride: (suspend (Context) -> Unit)? = null

    /** Ensures auto-registration / token sync has settled before running an explicit source check. */
    suspend fun ensureReadyForCheck(context: Context) {
        ensureReadyForCheckOverride?.let {
            it(context)
            return
        }
        val c = ensureClient(context)
        val res = runCatching { c.ensureRegistered(forceRefresh = false) }.getOrNull()
        val gwUrl = GatewayAuthClient.validatePublicGatewayUrl(BuildConfig.SOURCES_GATEWAY_URL)
        if (res is GatewayAuthResult.ConnectedAuto && gwUrl != null) {
            val code = kotlinx.coroutines.withContext(Dispatchers.IO) { probeStatusCode(gwUrl, res.token) }
            if (code == 401) {
                runCatching { c.refreshOnUnauthorized() }
            }
        }
    }

    private suspend fun probeStatusCode(baseUrl: String, token: String): Int = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val clean = baseUrl.trimEnd('/')
        val url = "$clean/v1/status".toHttpUrlOrNull() ?: return@withContext 0
        val client = app.myspoti.extensions.SharedHttp.baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3000, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        runCatching { client.newCall(req).execute().use { it.code } }.getOrDefault(0)
    }

    /** Synchronizes status on screen open (e.g. after app upgrade from 0.5.11). */
    fun refreshStatus(context: Context): GatewayAuthStatus {
        val c = ensureClient(context)
        return c.refreshStatus().also { _status.value = it }
    }

    /** Attempts one token refresh when the extension or download pipeline reports `401 session_expired`. */
    suspend fun refreshOnUnauthorized(): Boolean {
        val c = client ?: appContext?.let(::ensureClient) ?: return false
        return runCatching {
            c.refreshOnUnauthorized() is GatewayAuthResult.ConnectedAuto
        }.getOrDefault(false)
    }

    /** Non-blocking one-shot refresh triggered from extension outcome hooks. */
    fun refreshOnUnauthorizedAsync() {
        val c = client ?: appContext?.let(::ensureClient) ?: return
        scope.launch {
            runCatching { c.refreshOnUnauthorized() }
        }
    }

    /** Marks device revoked when the extension reports `403 device_revoked`. */
    fun onDeviceRevokedFromExtension() {
        val c = client ?: appContext?.let(::ensureClient) ?: return
        c.markRevoked()
    }

    /** Records manual pair-code connection so auto-registration never overwrites it. */
    fun recordManualPairing(baseUrl: String, token: String) {
        val c = client ?: appContext?.let(::ensureClient) ?: return
        c.recordManualPairing(baseUrl, token)
    }

    /** Clears manual pairing mode when the user disconnects manually. */
    fun onManualDisconnect() {
        val c = client ?: appContext?.let(::ensureClient) ?: return
        c.onManualDisconnect()
    }

    private fun registerNetworkCallbackOnce(application: Application) {
        if (!networkWatcherRegistered.compareAndSet(false, true)) return
        runCatching {
            val cm = application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val current = client?.status?.value ?: _status.value
                    if (current.state == GatewayConnectionState.REVOKED ||
                        current.state == GatewayConnectionState.CONNECTED_PAIRED ||
                        !current.gatewayConfigured
                    ) {
                        return
                    }
                    scope.launch {
                        val res = runCatching { ensureClient(application).ensureRegistered(forceRefresh = false) }.getOrNull()
                        if (res is GatewayAuthResult.ConnectedAuto || res is GatewayAuthResult.PreservedPaired) {
                            runCatching { com.music.spotui.data.offline.OfflineDownloader.onFlacSourcesRecovered() }
                        }
                    }
                }
            })
        }
    }

    private fun readBundledExtensionGateway(): Pair<String?, String?> {
        if (!isBundledLosslessInstalled()) return null to null
        val values = runCatching { Extensions.settingValues(Extensions.BUNDLED_LOSSLESS_ID) }.getOrNull() ?: return null to null
        val url = decodeJsonString(values[GatewayPairing.URL_KEY])
        val token = decodeJsonString(values[GatewayPairing.TOKEN_KEY])
        return url to token
    }

    private fun syncBundledExtensionGateway(url: String?, token: String?) {
        if (!isBundledLosslessInstalled()) return
        val id = Extensions.BUNDLED_LOSSLESS_ID
        val current = runCatching { Extensions.settingValues(id) }.getOrNull().orEmpty()
        val currentUrl = decodeJsonString(current[GatewayPairing.URL_KEY])
        val currentToken = decodeJsonString(current[GatewayPairing.TOKEN_KEY])
        if (url != null && currentUrl != url) {
            Extensions.setSetting(id, GatewayPairing.URL_KEY, JsonPrimitive(url).toString())
        }
        if (token == null) {
            if (currentToken != null) {
                Extensions.setSetting(id, GatewayPairing.TOKEN_KEY, null)
            }
        } else if (currentToken != token) {
            Extensions.setSetting(id, GatewayPairing.TOKEN_KEY, JsonPrimitive(token).toString())
        }
    }

    private fun isBundledLosslessInstalled(): Boolean = runCatching {
        val ext = Extensions.registry.value.find(Extensions.BUNDLED_LOSSLESS_ID)
        ext != null && (ext.source == "bundled" || ext.source == "file")
    }.getOrDefault(false)

    private fun decodeJsonString(raw: String?): String? = raw?.let {
        runCatching { Json.parseToJsonElement(it).jsonPrimitive.contentOrNull }.getOrNull()
    }
}
