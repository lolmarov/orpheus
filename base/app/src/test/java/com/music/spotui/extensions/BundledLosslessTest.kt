package com.music.spotui.extensions

import android.app.Application
import app.myspoti.extensions.Action
import app.myspoti.extensions.Catalog
import app.myspoti.extensions.ExtensionPackage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BundledLosslessTest {
    private lateinit var tempDir: File
    private lateinit var bundledZip: ByteArray

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        tempDir = Files.createTempDirectory("bundled-lossless-test").toFile()
        Extensions.dir = File(tempDir, "extensions")
        Extensions.packages.clear()
        Extensions.update { Registry() }
        bundledZip = app.assets.open("extensions/dev.mark.lossless.zip").use { it.readBytes() }
    }

    @After
    fun tearDown() {
        Extensions.packages.clear()
        Extensions.update { Registry() }
        tempDir.deleteRecursively()
    }

    @Test
    fun restoredSourcePriorityCannotOverrideNativePlayback() {
        assertTrue(Extensions.ensureBundledExtension(bundledZip, startImmediately = false))
        val id = Extensions.BUNDLED_LOSSLESS_ID
        val audio = Action.AUDIO_SOURCE.key
        Extensions.update { r -> r.copy(
            active = r.active + (audio to id),
            priority = r.priority + (audio to listOf(id, SPOTIFY_SOURCE)),
        ) }
        Extensions.setSessionSource(id)
        assertEquals(listOf(SPOTIFY_SOURCE), Extensions.sourceLine(Action.AUDIO_SOURCE))
        assertEquals(listOf(id), Extensions.sourceLine(Action.DOWNLOAD_SOURCE))
        assertFalse(Extensions.audioSourceOn())
    }

    @Test
    fun bundledAssetParsesCleanlyWithExtensionPackage() {
        val pkg = ExtensionPackage.read(bundledZip)
        assertEquals(Extensions.BUNDLED_LOSSLESS_ID, pkg.manifest.id)
        assertEquals("Lossless sources", pkg.manifest.name)
        assertEquals("4.6.0", pkg.manifest.version)
        assertEquals(46, pkg.manifest.versionCode)
        assertEquals(emptyList<String>(), pkg.manifest.problems())
        val actions = pkg.manifest.actionSet()
        assertTrue(Action.AUDIO_SOURCE in actions)
        assertTrue(Action.DOWNLOAD_SOURCE in actions)
        assertTrue(Action.SETTINGS_PAGE in actions)
        assertEquals(listOf("strict_artist", "skip_when_no_flac", "gateway_url", "gateway_token", "check"), pkg.manifest.settings.map { it.key })
    }

    @Test
    fun minAppVersionDoesNotBlockCompatibility() {
        val entry = Catalog.Entry(
            id = "dev.mark.lossless",
            name = "Lossless sources",
            version = "4.2.0",
            versionCode = 39,
            author = "Mark",
            url = "dev.mark.lossless.zip",
            sha256 = "00",
            minAppVersion = "9.9.9",
        )
        assertTrue(entry.compatible("0.4.0-alpha"))
    }

    @Test
    fun ensureBundledExtensionInstallsAndPreservesUserToggle() {
        val pkg = ExtensionPackage.read(bundledZip)

        assertTrue(Extensions.ensureBundledExtension(bundledZip, startImmediately = false))
        val installed = Extensions.registry.value.find(Extensions.BUNDLED_LOSSLESS_ID)
        assertNotNull(installed)
        assertTrue(installed!!.enabled)
        assertEquals("bundled", installed.source)
        assertEquals(pkg.manifest.versionCode, installed.versionCode)
        assertEquals(Grants.keys(pkg.manifest), installed.granted)
        assertTrue(File(Extensions.dir, "${Extensions.BUNDLED_LOSSLESS_ID}/package.zip").isFile)
        assertEquals(listOf(SPOTIFY_SOURCE), Extensions.savedSourceLine(Action.AUDIO_SOURCE))
        Extensions.moveSource(Action.AUDIO_SOURCE, Extensions.BUNDLED_LOSSLESS_ID, -1)
        assertEquals(listOf(SPOTIFY_SOURCE), Extensions.savedSourceLine(Action.AUDIO_SOURCE))
        Extensions.moveSource(Action.AUDIO_SOURCE, SPOTIFY_SOURCE, -1)
        assertEquals(SPOTIFY_SOURCE, Extensions.savedSourceLine(Action.AUDIO_SOURCE).first())
        assertEquals(Extensions.BUNDLED_LOSSLESS_ID, Extensions.savedSourceLine(Action.DOWNLOAD_SOURCE).first())

        // User disables it -> second startup check does not overwrite or re-enable it.
        Extensions.update { r -> r.put(installed.copy(enabled = false)) }
        assertFalse(Extensions.ensureBundledExtension(bundledZip, startImmediately = false))
        assertFalse(Extensions.registry.value.find(Extensions.BUNDLED_LOSSLESS_ID)!!.enabled)

        // Older bundled version on disk (41) + saved user settings/storage -> upgrades to 43 preserving settings, storage and toggle.
        val extDir = File(Extensions.dir, Extensions.BUNDLED_LOSSLESS_ID).apply { mkdirs() }
        val settingsFile = File(extDir, "settings.json").apply { writeText("""{"strict_artist":"false"}""") }
        val storageFile = File(extDir, "storage.json").apply { writeText("""{"cached":"ok"}""") }
        Extensions.update { r ->
            r.put(
                Extensions.registry.value.find(Extensions.BUNDLED_LOSSLESS_ID)!!
                    .copy(versionCode = 41, version = "4.2.2"),
            )
        }
        assertTrue(Extensions.ensureBundledExtension(bundledZip, startImmediately = false))
        val upgraded = Extensions.registry.value.find(Extensions.BUNDLED_LOSSLESS_ID)!!
        assertEquals(46, upgraded.versionCode)
        assertEquals("4.6.0", upgraded.version)
        assertFalse(upgraded.enabled)
        assertEquals("""{"strict_artist":"false"}""", settingsFile.readText())
        assertEquals("""{"cached":"ok"}""", storageFile.readText())
    }

    @Test
    fun bundledLosslessStartsCleanlyInRealExtensionRuntimeAndHonorsDynamicGatewayHost() {
        val pkg = ExtensionPackage.read(bundledZip)
        val capturedUrls = mutableListOf<String>()
        val store = app.myspoti.extensions.MemoryStorage()
        val host = object : app.myspoti.extensions.Host {
            override fun http(extensionId: String, request: app.myspoti.extensions.HttpRequest): app.myspoti.extensions.HttpResponse {
                capturedUrls += request.url
                return app.myspoti.extensions.HttpResponse(404, emptyMap(), """{"error":"not_found"}""")
            }
            override fun log(extensionId: String, message: String) = Unit
            override fun storage(extensionId: String): app.myspoti.extensions.Storage = store
            override fun setting(extensionId: String, key: String): String? = when (key) {
                "gateway_url" -> "\"https://sources.example.com\""
                "gateway_token" -> "\"tok_test_1234567890\""
                else -> null
            }
        }

        val rt = app.myspoti.extensions.ExtensionRuntime(
            manifest = pkg.manifest,
            script = pkg.script,
            host = host,
            grantedKeys = Grants.keys(pkg.manifest),
            extraHttpsHosts = { setOf("sources.example.com") },
        )
        try {
            rt.start()
            assertTrue(rt.provides(app.myspoti.extensions.Hook.DOWNLOAD_SOURCE))
            assertTrue(rt.provides(app.myspoti.extensions.Hook.AUDIO_SOURCE))
            // Exercise the real `check` setting event against the dynamic non-ts.net HTTPS gateway host.
            rt.emit(app.myspoti.extensions.ExtensionRuntime.EVENT_SETTING, """{"key":"check","pressed":true}""", 5_000L)
            assertTrue(
                "Expected real main.js to reach dynamic HTTPS gateway host: $capturedUrls",
                capturedUrls.any { it.startsWith("https://sources.example.com/v1/status") },
            )
        } finally {
            rt.close()
        }

        // Verify dynamic allowlist permits ONLY exact HTTPS host and blocks unlisted hosts or plain http.
        capturedUrls.clear()
        val probeScript = """
            myspoti.provide('status', function() {
                var results = {};
                try { results.httpsAllowed = myspoti.http.get('https://sources.example.com/v1/status').status; } catch (e) { results.httpsAllowed = String(e); }
                try { results.httpRejected = myspoti.http.get('http://sources.example.com/v1/status').status; } catch (e) { results.httpRejected = String(e); }
                try { results.otherRejected = myspoti.http.get('https://evil.example.com/v1/status').status; } catch (e) { results.otherRejected = String(e); }
                return { ok: true, detail: JSON.stringify(results) };
            });
        """.trimIndent()
        val probeRt = app.myspoti.extensions.ExtensionRuntime(
            manifest = pkg.manifest,
            script = probeScript,
            host = host,
            grantedKeys = Grants.keys(pkg.manifest),
            extraHttpsHosts = { setOf("sources.example.com") },
        )
        try {
            probeRt.start()
            val detail = probeRt.call(app.myspoti.extensions.Hook.STATUS, "{}", 5_000L).orEmpty()
            val outer = org.json.JSONObject(detail)
            val inner = org.json.JSONObject(outer.getString("detail"))
            assertEquals("Expected dynamic HTTPS host allowed: $detail", 404, inner.getInt("httpsAllowed"))
            assertTrue("Expected plain http rejected: $detail", inner.getString("httpRejected").contains("not in this extension's network hosts"))
            assertTrue("Expected unlisted host rejected: $detail", inner.getString("otherRejected").contains("not in this extension's network hosts"))
            assertEquals(listOf("https://sources.example.com/v1/status"), capturedUrls)
        } finally {
            probeRt.close()
        }
    }
}
