package com.music.spotui.extensions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class GatewayAutoRegisterTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val gatewayOrigin = "https://sources.example.com"

    private class MemoryStore(initial: GatewayAuthRecord = GatewayAuthRecord()) : GatewayAuthStore {
        @Volatile private var rec = initial
        override fun load(): GatewayAuthRecord = rec
        override fun save(record: GatewayAuthRecord) { rec = record }
    }

    private fun verifyPemSignature(pubPem: String, payload: String, sigB64: String): Boolean {
        val body = pubPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        val spki = Base64.getDecoder().decode(body)
        val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initVerify(pubKey)
        sig.update(payload.toByteArray(Charsets.UTF_8))
        return sig.verify(Base64.getDecoder().decode(sigB64))
    }

    @Test
    fun firstLaunchRegistersWithValidEcdsaP256SignatureAndSyncsExtensionSettings() = runBlocking {
        val store = MemoryStore()
        val signer = JcaInstallKeySigner()
        val now = AtomicLong(1_000_000L)
        var syncedUrl: String? = null
        var syncedToken: String? = null
        val challengeNonce = "nonce_fixture_123456"
        val challengeId = "ch_001"
        var verifiedRegisterSig = false

        val transport = object : SourcesAuthHttpTransport {
            override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                return when {
                    url.endsWith("/v1/install/challenge") -> SourcesAuthHttpResponse(
                        200,
                        buildJsonObject {
                            put("challenge_id", JsonPrimitive(challengeId))
                            put("nonce", JsonPrimitive(challengeNonce))
                            put("expires_in", JsonPrimitive(120))
                        }.toString(),
                    )
                    url.endsWith("/v1/install/register") -> {
                        val req = json.parseToJsonElement(jsonBody) as JsonObject
                        val installId = req["installation_id"]!!.jsonPrimitive.content
                        val pubPem = req["public_key_pem"]!!.jsonPrimitive.content
                        val sigB64 = req["signature"]!!.jsonPrimitive.content
                        val appVer = req["app_version"]!!.jsonPrimitive.content
                        assertEquals(challengeId, req["challenge_id"]!!.jsonPrimitive.content)
                        assertEquals("0.5.12", appVer)
                        assertTrue(pubPem.startsWith("-----BEGIN PUBLIC KEY-----"))
                        val canonical = GatewayAuthClient.canonicalInstallPayload(
                            action = "register",
                            challengeId = challengeId,
                            nonce = challengeNonce,
                            installationId = installId,
                            appVersion = appVer,
                        )
                        verifiedRegisterSig = verifyPemSignature(pubPem, canonical, sigB64)
                        SourcesAuthHttpResponse(
                            200,
                            buildJsonObject {
                                put("device_id", JsonPrimitive("dev_auto_1"))
                                put("access_token", JsonPrimitive("tok_auto_initial_1234567890"))
                                put("expires_in", JsonPrimitive(3600))
                                put("auth_mode", JsonPrimitive("auto"))
                                put("trust_scope", JsonPrimitive("public"))
                            }.toString(),
                        )
                    }
                    else -> error("Unexpected URL: $url")
                }
            }
        }

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = transport,
            appVersion = "0.5.12",
            deviceLabel = { "Test Phone" },
            clock = { now.get() },
            syncExtensionSettings = { u, t -> syncedUrl = u; syncedToken = t },
            generateInstallationId = { "install-uuid-001" },
        )

        val result = client.ensureRegistered()
        assertTrue(verifiedRegisterSig)
        assertTrue(result is GatewayAuthResult.ConnectedAuto)
        val connected = result as GatewayAuthResult.ConnectedAuto
        assertEquals("dev_auto_1", connected.deviceId)
        assertEquals("tok_auto_initial_1234567890", connected.token)
        assertEquals(gatewayOrigin, syncedUrl)
        assertEquals("tok_auto_initial_1234567890", syncedToken)
        assertEquals(GatewayConnectionState.CONNECTED_AUTO, client.status.value.state)
        assertEquals("auto", store.load().authMode)
        assertEquals("install-uuid-001", store.load().installationId)
        assertFalse(store.load().revoked)
    }

    @Test
    fun concurrentEnsureRegisteredRunsSingleFlightWithZeroDuplicateDevices() = runBlocking {
        val store = MemoryStore()
        val signer = JcaInstallKeySigner()
        val challengeCalls = AtomicInteger(0)
        val registerCalls = AtomicInteger(0)

        val transport = object : SourcesAuthHttpTransport {
            override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                delay(40)
                return when {
                    url.endsWith("/v1/install/challenge") -> {
                        challengeCalls.incrementAndGet()
                        SourcesAuthHttpResponse(200, """{"challenge_id":"c1","nonce":"n1","expires_in":120}""")
                    }
                    url.endsWith("/v1/install/register") -> {
                        registerCalls.incrementAndGet()
                        SourcesAuthHttpResponse(
                            200,
                            """{"device_id":"dev_single","access_token":"tok_single_123","expires_in":3600,"auth_mode":"auto","trust_scope":"public"}""",
                        )
                    }
                    else -> error("Unexpected URL: $url")
                }
            }
        }

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = transport,
            appVersion = "0.5.12",
            deviceLabel = { "Pixel" },
            clock = { 10_000L },
        )

        val results = (1..12).map {
            async(Dispatchers.Default) { client.ensureRegistered() }
        }.awaitAll()

        assertEquals(1, challengeCalls.get())
        assertEquals(1, registerCalls.get())
        assertTrue(results.all { it is GatewayAuthResult.ConnectedAuto && it.deviceId == "dev_single" })
    }

    @Test
    fun upgradeFrom0511PreservesExistingManualPairingAndNeverOverwrites() = runBlocking {
        val store = MemoryStore()
        val signer = JcaInstallKeySigner()
        val httpCalls = AtomicInteger(0)
        var syncedCalled = false

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = object : SourcesAuthHttpTransport {
                override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                    httpCalls.incrementAndGet()
                    error("Should never contact auto-register server for paired upgrade")
                }
            },
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
            readExtensionGatewaySettings = { "https://legacy.example.ts.net:10000" to "L".repeat(43) },
            syncExtensionSettings = { _, _ -> syncedCalled = true },
        )

        val result = client.ensureRegistered()
        assertTrue(result is GatewayAuthResult.PreservedPaired)
        assertEquals("https://legacy.example.ts.net:10000", (result as GatewayAuthResult.PreservedPaired).gatewayUrl)
        assertEquals(0, httpCalls.get())
        assertFalse(syncedCalled)
        assertEquals("paired", store.load().authMode)
        assertEquals(GatewayConnectionState.CONNECTED_PAIRED, client.status.value.state)
    }

    @Test
    fun revokedDeviceClearsExtensionTokenAndStopsAutoReRegistrationLoops() = runBlocking {
        val store = MemoryStore()
        val signer = JcaInstallKeySigner()
        val registerCalls = AtomicInteger(0)
        var syncedToken: String? = "old_token"

        val transport = object : SourcesAuthHttpTransport {
            override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                return when {
                    url.endsWith("/v1/install/challenge") ->
                        SourcesAuthHttpResponse(200, """{"challenge_id":"c_rev","nonce":"n_rev","expires_in":120}""")
                    url.endsWith("/v1/install/register") -> {
                        registerCalls.incrementAndGet()
                        SourcesAuthHttpResponse(403, """{"error":"device_revoked"}""")
                    }
                    else -> error("Unexpected URL")
                }
            }
        }

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = transport,
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
            syncExtensionSettings = { _, t -> syncedToken = t },
        )

        val first = client.ensureRegistered()
        assertEquals(GatewayAuthResult.Revoked, first)
        assertTrue(store.load().revoked)
        assertEquals("", store.load().token)
        assertNull(syncedToken)
        assertEquals(GatewayConnectionState.REVOKED, client.status.value.state)
        assertEquals(1, registerCalls.get())

        // Subsequent attempts MUST NOT hit the network again (no auto-registration loop!).
        val second = client.ensureRegistered()
        val third = client.refreshOnUnauthorized()
        assertEquals(GatewayAuthResult.Revoked, second)
        assertEquals(GatewayAuthResult.Revoked, third)
        assertEquals(1, registerCalls.get())
    }

    @Test
    fun refreshesTokenBeforeExpiryAndOnUnauthorizedWithValidRefreshSignature() = runBlocking {
        val store = MemoryStore(
            GatewayAuthRecord(
                installationId = "inst-refresh-1",
                deviceId = "dev_r1",
                authMode = "auto",
                token = "tok_old",
                expiresAtMs = 1_000_000L,
                gatewayUrl = gatewayOrigin,
            ),
        )
        val signer = JcaInstallKeySigner()
        val pubPem = signer.publicKeyPem()
        // Advance clock into the 120s refresh margin
        val now = AtomicLong(1_000_000L - 60_000L)
        var verifiedRefreshSig = false
        var syncedToken: String? = null
        val refreshCount = AtomicInteger(0)

        val transport = object : SourcesAuthHttpTransport {
            override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                return when {
                    url.endsWith("/v1/install/challenge") ->
                        SourcesAuthHttpResponse(200, """{"challenge_id":"ch_ref","nonce":"nonce_ref","expires_in":120}""")
                    url.endsWith("/v1/install/refresh") -> {
                        val n = refreshCount.incrementAndGet()
                        val req = json.parseToJsonElement(jsonBody) as JsonObject
                        val canonical = GatewayAuthClient.canonicalInstallPayload(
                            action = "refresh",
                            challengeId = req["challenge_id"]!!.jsonPrimitive.content,
                            nonce = "nonce_ref",
                            installationId = req["installation_id"]!!.jsonPrimitive.content,
                            appVersion = req["app_version"]!!.jsonPrimitive.content,
                        )
                        verifiedRefreshSig = verifyPemSignature(pubPem, canonical, req["signature"]!!.jsonPrimitive.content)
                        SourcesAuthHttpResponse(
                            200,
                            """{"device_id":"dev_r1","access_token":"tok_rotated_$n","expires_in":3600}""",
                        )
                    }
                    else -> error("Unexpected URL: $url")
                }
            }
        }

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = transport,
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
            clock = { now.get() },
            syncExtensionSettings = { _, t -> syncedToken = t },
        )

        val res1 = client.ensureRegistered()
        assertTrue(verifiedRefreshSig)
        assertTrue(res1 is GatewayAuthResult.ConnectedAuto)
        assertEquals("tok_rotated_1", (res1 as GatewayAuthResult.ConnectedAuto).token)
        assertEquals("tok_rotated_1", syncedToken)
        assertEquals(1, refreshCount.get())

        // Still fresh -> no network call
        val resCached = client.ensureRegistered()
        assertEquals("tok_rotated_1", (resCached as GatewayAuthResult.ConnectedAuto).token)
        assertEquals(1, refreshCount.get())

        // Explicit 401 session_expired -> forces one refresh
        val res401 = client.refreshOnUnauthorized()
        assertEquals("tok_rotated_2", (res401 as GatewayAuthResult.ConnectedAuto).token)
        assertEquals("tok_rotated_2", syncedToken)
        assertEquals(2, refreshCount.get())
    }

    @Test
    fun unconfiguredAndAutoRegisterDisabledStatesFailCleanly() = runBlocking {
        val unconfigured = GatewayAuthClient(
            defaultGatewayUrl = "",
            store = MemoryStore(),
            signer = JcaInstallKeySigner(),
            transport = object : SourcesAuthHttpTransport {
                override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse =
                    error("Must not call HTTP when unconfigured")
            },
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
        )
        assertEquals(GatewayAuthResult.Unconfigured, unconfigured.ensureRegistered())
        assertEquals(GatewayConnectionState.UNCONFIGURED, unconfigured.status.value.state)

        val disabled = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = MemoryStore(),
            signer = JcaInstallKeySigner(),
            transport = object : SourcesAuthHttpTransport {
                override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse =
                    SourcesAuthHttpResponse(503, """{"error":"auto_register_disabled"}""")
            },
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
        )
        val res = disabled.ensureRegistered()
        assertTrue(res is GatewayAuthResult.Unavailable && res.reason == "auto_register_disabled")
        assertEquals(GatewayConnectionState.UNAVAILABLE, disabled.status.value.state)
        assertNotNull(disabled.status.value.lastError)
    }

    @Test
    fun nonJsonProxy403DoesNotPermanentlyRevokeDevice() = runBlocking {
        val store = MemoryStore()
        val signer = JcaInstallKeySigner()
        val attempts = AtomicInteger(0)

        val transport = object : SourcesAuthHttpTransport {
            override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                return when {
                    url.endsWith("/v1/install/challenge") ->
                        SourcesAuthHttpResponse(200, """{"challenge_id":"c_waf","nonce":"n_waf","expires_in":120}""")
                    url.endsWith("/v1/install/register") -> {
                        if (attempts.incrementAndGet() == 1) {
                            SourcesAuthHttpResponse(403, "<html><body>403 Forbidden by CDN WAF</body></html>")
                        } else {
                            SourcesAuthHttpResponse(
                                200,
                                """{"device_id":"dev_ok","access_token":"tok_ok_after_waf","expires_in":3600}""",
                            )
                        }
                    }
                    else -> error("Unexpected URL")
                }
            }
        }

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = transport,
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
        )

        val first = client.ensureRegistered()
        assertTrue("Generic HTML 403 must be transient Unavailable, not Revoked", first is GatewayAuthResult.Unavailable)
        assertFalse(store.load().revoked)
        assertEquals(GatewayConnectionState.UNAVAILABLE, client.status.value.state)

        // Retry after CDN clears succeeds cleanly
        val second = client.ensureRegistered()
        assertTrue(second is GatewayAuthResult.ConnectedAuto)
        assertEquals(GatewayConnectionState.CONNECTED_AUTO, client.status.value.state)
    }

    @Test
    fun concurrentManualPairingIsNeverClobberedByInFlightAutoRegisterAndSyncPersistedReplays() = runBlocking {
        val store = MemoryStore()
        val signer = JcaInstallKeySigner()
        var syncedUrl: String? = null
        var syncedToken: String? = null
        var clientRef: GatewayAuthClient? = null

        val transport = object : SourcesAuthHttpTransport {
            override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse {
                return when {
                    url.endsWith("/v1/install/challenge") ->
                        SourcesAuthHttpResponse(200, """{"challenge_id":"c_race","nonce":"n_race","expires_in":120}""")
                    url.endsWith("/v1/install/register") -> {
                        // Simulate user completing manual pairing while auto-register HTTP call is in-flight.
                        clientRef!!.recordManualPairing("https://manual.example.ts.net:10000", "M".repeat(43))
                        SourcesAuthHttpResponse(
                            200,
                            """{"device_id":"dev_late","access_token":"tok_late_auto","expires_in":3600}""",
                        )
                    }
                    else -> error("Unexpected URL")
                }
            }
        }

        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = transport,
            appVersion = "0.5.12",
            deviceLabel = { "Phone" },
            syncExtensionSettings = { u, t -> syncedUrl = u; syncedToken = t },
        )
        clientRef = client

        val res = client.ensureRegistered()
        assertTrue("Manual pairing must win over late auto-register", res is GatewayAuthResult.PreservedPaired)
        assertEquals("paired", store.load().authMode)
        assertEquals("M".repeat(43), store.load().token)
        assertNull("Auto token must NOT overwrite extension settings", syncedToken)

        // syncPersistedToExtension replays persisted credentials after bundled extension finishes installing.
        client.syncPersistedToExtension()
        assertEquals("https://manual.example.ts.net:10000", syncedUrl)
        assertEquals("M".repeat(43), syncedToken)
    }

    @Test
    fun unreachableLegacyTailscalePairedUrlAutoMigratesToPublicDefault() = runBlocking {
        val store = MemoryStore()
        store.save(
            GatewayAuthRecord(
                authMode = GatewayAuthClient.AUTH_MODE_PAIRED,
                gatewayUrl = "https://legacy.example.ts.net:10000",
                token = "L".repeat(43),
            ),
        )
        val signer = JcaInstallKeySigner()
        var syncedUrl: String? = null
        var syncedToken: String? = null
        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = object : SourcesAuthHttpTransport {
                override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse = when {
                    url.endsWith("/v1/install/challenge") ->
                        SourcesAuthHttpResponse(200, """{"challenge_id":"c_mig","nonce":"n_mig","expires_in":120}""")
                    url.endsWith("/v1/install/register") ->
                        SourcesAuthHttpResponse(200, """{"device_id":"dev_mig","access_token":"tok_mig","expires_in":3600}""")
                    else -> error("Unexpected URL: $url")
                }
            },
            appVersion = "0.6.1",
            deviceLabel = { "Phone" },
            syncExtensionSettings = { u, t -> syncedUrl = u; syncedToken = t },
            probePairedReachable = { _, _ -> false },
        )

        val res = client.ensureRegistered()
        assertTrue("Expected auto migration on unreachable legacy *.ts.net URL, got $res", res is GatewayAuthResult.ConnectedAuto)
        assertEquals(GatewayAuthClient.AUTH_MODE_AUTO, store.load().authMode)
        assertEquals(gatewayOrigin, syncedUrl)
        assertEquals("tok_mig", syncedToken)
    }

    @Test
    fun reachableLegacyPairedUrlIsPreservedAndReconnectAutoResetsToDefault() = runBlocking {
        val store = MemoryStore()
        store.save(
            GatewayAuthRecord(
                authMode = GatewayAuthClient.AUTH_MODE_PAIRED,
                gatewayUrl = "https://alive.example.ts.net:10000",
                token = "A".repeat(43),
            ),
        )
        val signer = JcaInstallKeySigner()
        val client = GatewayAuthClient(
            defaultGatewayUrl = gatewayOrigin,
            store = store,
            signer = signer,
            transport = object : SourcesAuthHttpTransport {
                override suspend fun postJson(url: String, jsonBody: String): SourcesAuthHttpResponse = when {
                    url.endsWith("/v1/install/challenge") ->
                        SourcesAuthHttpResponse(200, """{"challenge_id":"c_rec","nonce":"n_rec","expires_in":120}""")
                    url.endsWith("/v1/install/register") ->
                        SourcesAuthHttpResponse(200, """{"device_id":"dev_rec","access_token":"tok_rec","expires_in":3600}""")
                    else -> error("Unexpected URL: $url")
                }
            },
            appVersion = "0.6.1",
            deviceLabel = { "Phone" },
            probePairedReachable = { _, _ -> true },
        )

        val preserved = client.ensureRegistered()
        assertTrue(preserved is GatewayAuthResult.PreservedPaired)

        val reconnected = client.reconnectAuto()
        assertTrue(reconnected is GatewayAuthResult.ConnectedAuto)
        assertEquals(GatewayAuthClient.AUTH_MODE_AUTO, store.load().authMode)
        assertEquals("dev_rec", store.load().deviceId)
    }
}
