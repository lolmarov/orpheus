package com.music.spotui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.radio.RadioStation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RadioFavoritesStoreInitMediaTvGapsTest {
    private fun station(id: String) = RadioStation(
        stationUuid = id,
        name = "Station $id",
        streamUrl = "https://radio.example.com/$id.mp3",
        homepage = "https://radio.example.com",
        favicon = "",
        tags = listOf("jazz"),
        country = "France",
        countryCode = "FR",
        language = "french",
        codec = "MP3",
        bitrateKbps = 128,
        votes = 1,
        clickCount = 1,
        lastCheckOk = true,
    )

    private lateinit var storeFile: File

    @Before
    fun setUp() {
        RadioFavoritesStore.resetForTest()
        val context = ApplicationProvider.getApplicationContext<Context>()
        storeFile = File(context.filesDir, "radio_favorites.json")
        storeFile.delete()
    }

    @After
    fun tearDown() {
        RadioFavoritesStore.resetForTest()
        storeFile.delete()
    }

    @Test
    fun initDoesNotClobberEarlyMutationsAndIsIdempotent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val existing = JSONObject()
            .put("uuid", "existing")
            .put("name", "Existing")
            .put("url", "https://radio.example.com/existing.mp3")
            .put("added", 1_000L)
        storeFile.writeText(JSONObject().put("version", 1).put("favorites", JSONArray().put(existing)).toString())

        RadioFavoritesStore.init(context)
        RadioFavoritesStore.init(context)
        RadioFavoritesStore.add(station("early-add"), now = 2_000L)

        // Wait briefly for the background IO init coroutine to finish as well.
        Thread.sleep(150)

        val ids = RadioFavoritesStore.list().map { it.stationUuid }
        assertEquals(listOf("early-add", "existing"), ids)
        assertTrue(RadioFavoritesStore.isFavorite("existing"))
        assertTrue(RadioFavoritesStore.isFavorite("early-add"))

        // Reloading from disk must still contain both entries.
        RadioFavoritesStore.load(storeFile)
        assertEquals(listOf("early-add", "existing"), RadioFavoritesStore.list().map { it.stationUuid })
    }
}
