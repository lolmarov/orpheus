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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NowPlayingWidgetTest {

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        ShadowAppWidgetManager.reset()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        NowPlayingWidget.coverScope = testScope
        NowPlayingWidget.coverDecoder = { _, _ -> Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) }
        NowPlayingWidget.resetForTest()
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
}
