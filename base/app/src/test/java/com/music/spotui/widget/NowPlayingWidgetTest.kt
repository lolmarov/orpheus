package com.music.spotui.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.widget.ImageView
import app.myspoti.engine.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAppWidgetManager
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NowPlayingWidgetTest {

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        ShadowAppWidgetManager.reset()
        NowPlayingWidget.resetForTest()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        NowPlayingWidget.coverScope = testScope
        NowPlayingWidget.coverDecoder = { _, _ -> Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) }
    }

    @After
    fun tearDown() {
        testScope.cancel()
        NowPlayingWidget.resetForTest()
    }

    @Test
    fun coverLoadsWhileNoWidgetsExistAndUpdateAfterWidgetAddedRendersCoverNotLauncher() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NowPlayingWidget::class.java)
        assertEquals(0, manager.getAppWidgetIds(component).size)

        NowPlayingWidget.show(
            context = context,
            title = "Midnight City",
            artist = "M83",
            coverUrl = "file:///cover/midnight.jpg",
            playing = true,
        )
        assertTrue(
            "Current cover must be fetched even when no widget exists yet",
            NowPlayingWidget.hasCachedCoverForTest("file:///cover/midnight.jpg"),
        )
        assertNotNull(NowPlayingWidget.cachedCoverForTest("file:///cover/midnight.jpg"))

        val widgetId = shadowOf(manager).createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
        // Adding a widget calls onUpdate; it must render the already cached cover, not the launcher icon.
        NowPlayingWidget().onUpdate(context, manager, intArrayOf(widgetId))
        val coverView = shadowOf(manager).getViewFor(widgetId).findViewById<ImageView>(R.id.widget_cover)
        val drawable = coverView.drawable
        assertNotNull(drawable)
        assertEquals("Rendered widget cover should be the loaded 4x4 bitmap", 4, drawable.intrinsicWidth)
        assertEquals(4, drawable.intrinsicHeight)
        assertFalse(NowPlayingWidget.isLoadingCoverForTest())
    }

    @Test
    fun remoteCoverWaitsForWidgetPlacement() {
        val app = RuntimeEnvironment.getApplication()
        var requests = 0
        NowPlayingWidget.coverDecoder = { _, _ ->
            requests++
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        }
        NowPlayingWidget.show(app, "Song", "Artist", "https://example.invalid/art.jpg", true)
        assertEquals(0, requests)
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
        NowPlayingWidget().onUpdate(app, manager, intArrayOf(id))
        assertEquals(1, requests)
    }

    @Test
    fun calculateInSampleSizeDownsamplesLargeImagesInPowersOfTwo() {
        assertEquals(1, NowPlayingWidget.calculateInSampleSize(160, 160, 160, 160))
        assertEquals(1, NowPlayingWidget.calculateInSampleSize(240, 240, 160, 160))
        assertEquals(2, NowPlayingWidget.calculateInSampleSize(400, 400, 160, 160))
        assertEquals(4, NowPlayingWidget.calculateInSampleSize(640, 640, 160, 160))
        assertEquals(8, NowPlayingWidget.calculateInSampleSize(1280, 1280, 160, 160))
        assertEquals(16, NowPlayingWidget.calculateInSampleSize(3000, 3000, 160, 160))
    }

    @Test
    fun decodeCoverDownsamplesLargeFileTo160x160AndKeepsResultUnrecycled() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "large_widget_cover_test.png")
        val large = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
        try {
            FileOutputStream(file).use { out ->
                large.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            large.recycle()
        }

        val decoded = try {
            NowPlayingWidget.decodeCover(context, "file://${file.absolutePath}")
        } finally {
            file.delete()
        }

        assertNotNull(decoded)
        assertFalse(decoded!!.isRecycled)
        assertEquals(160, decoded.width)
        assertEquals(160, decoded.height)
    }
}
