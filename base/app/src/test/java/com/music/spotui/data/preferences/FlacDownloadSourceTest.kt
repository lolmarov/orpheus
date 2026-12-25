package com.music.spotui.data.preferences

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.myspoti.extensions.DownloadQuery
import app.myspoti.extensions.TrackInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FlacDownloadSourceTest {

    @Test
    fun defaultsToAutoAndPersistsAcrossQualitySwitchAndBackup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val graphApp = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        graphApp.isAccessible = true
        graphApp.set(com.music.spotui.di.Graph, ctx as Application)
        ctx.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        assertEquals(DownloadQuality.MEDIUM, getDownloadQuality(ctx))
        assertEquals(FlacDownloadSource.AUTO, getFlacDownloadSource(ctx))
        assertEquals(FlacDownloadSource.SERVER_ONLY, FlacDownloadSource.of("SERVER_ONLY"))
        assertEquals(FlacDownloadSource.PHONE_ONLY, FlacDownloadSource.of("phone_only"))
        assertEquals(FlacDownloadSource.AUTO, FlacDownloadSource.of("unknown"))

        setDownloadQuality(ctx, DownloadQuality.FLAC)
        setFlacDownloadSource(ctx, FlacDownloadSource.PHONE_ONLY)
        assertEquals(FlacDownloadSource.PHONE_ONLY, getFlacDownloadSource(ctx))

        // Switching FLAC -> AAC -> FLAC preserves the saved FLAC download source.
        setDownloadQuality(ctx, DownloadQuality.LOSSY)
        assertEquals(DownloadQuality.LOSSY, getDownloadQuality(ctx))
        assertEquals(FlacDownloadSource.PHONE_ONLY, getFlacDownloadSource(ctx))
        setDownloadQuality(ctx, DownloadQuality.FLAC)
        assertEquals(FlacDownloadSource.PHONE_ONLY, getFlacDownloadSource(ctx))

        // Backup round-trip and legacy archive lacking flacDownloadSource.
        val snap = SettingsBackup.capture(ctx)
        assertEquals("phone_only", snap.flacDownloadSource)
        val json = SettingsBackup.toJson(snap)
        val restored = SettingsBackup.fromJson(json)!!
        assertEquals("phone_only", restored.flacDownloadSource)

        val legacy = SettingsBackup.fromJson("""{"app":"Orpheus","schemaVersion":1,"downloadQuality":"FLAC"}""")!!
        assertEquals("auto", legacy.flacDownloadSource)

        // MEDIUM persists across reads, preserves FlacDownloadSource, and round-trips through SettingsBackup.
        setDownloadQuality(ctx, DownloadQuality.MEDIUM)
        assertEquals(DownloadQuality.MEDIUM, getDownloadQuality(ctx))
        assertEquals(FlacDownloadSource.PHONE_ONLY, getFlacDownloadSource(ctx))
        val medSnap = SettingsBackup.capture(ctx)
        assertEquals("MEDIUM", medSnap.downloadQuality)
        val medRestored = SettingsBackup.fromJson(SettingsBackup.toJson(medSnap))!!
        assertEquals("MEDIUM", medRestored.downloadQuality)

        // Unknown future values in backup or saved() never crash.
        assertNull(DownloadQuality.saved("UNKNOWN_FUTURE"))
        assertNull(DownloadQuality.saved("OFF"))
    }

    @Test
    fun downloadQueryIncludesSourceModeOnlyWhenSpecified() {
        val track = TrackInfo(
            id = "abc",
            uri = "spotify:track:abc",
            title = "Test",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Album",
            durationMs = 180_000L,
            isrc = null,
            cover = "",
        )
        val withMode = Json.parseToJsonElement(DownloadQuery.toJson(track, "hi-res", "server_only")).jsonObject
        assertEquals("server_only", withMode["sourceMode"]?.jsonPrimitive?.content)
        val withoutMode = Json.parseToJsonElement(DownloadQuery.toJson(track, "hi-res")).jsonObject
        assertNull(withoutMode["sourceMode"])
    }
}
