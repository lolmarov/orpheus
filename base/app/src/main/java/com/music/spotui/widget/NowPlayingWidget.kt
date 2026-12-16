package com.music.spotui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.widget.RemoteViews
import app.myspoti.engine.R
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Home screen widget (4x1): the current track with previous, play / pause and next.
 * [show] is called with each now-playing change; the buttons drive [SongPlayer].
 */
class NowPlayingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        render(app, manager, ids)
        ensureCover(app, manager)
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PREVIOUS -> SongPlayer.previous()
            ACTION_TOGGLE -> if (SongPlayer.isPlaying()) SongPlayer.pause(by = "widget") else SongPlayer.play(by = "widget")
            ACTION_NEXT -> SongPlayer.next()
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        private const val ACTION_PREVIOUS = "app.myspoti.widget.PREVIOUS"
        private const val ACTION_TOGGLE = "app.myspoti.widget.TOGGLE"
        private const val ACTION_NEXT = "app.myspoti.widget.NEXT"
        private const val COVER_SIZE_PX = 160

        private data class Shown(val title: String, val artist: String, val coverUrl: String?, val playing: Boolean)

        @Volatile private var shown = Shown("", "", null, false)
        @Volatile private var cover: Bitmap? = null
        @Volatile private var coverUrl: String? = null
        @Volatile private var loadingCoverUrl: String? = null
        private val coverLock = Any()
        private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val http by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }

        /** Test seams: production uses [io] + [decodeCover]; tests can run synchronously and stub decoding. */
        internal var coverScope: CoroutineScope = io
        internal var coverDecoder: (Context, String) -> Bitmap? = { app, url -> decodeCover(app, url) }

        internal fun resetForTest() {
            shown = Shown("", "", null, false)
            cover = null
            coverUrl = null
            loadingCoverUrl = null
            coverScope = io
            coverDecoder = { app, url -> decodeCover(app, url) }
        }

        internal fun hasCachedCoverForTest(url: String): Boolean = coverUrl == url && cover != null

        internal fun cachedCoverForTest(url: String): Bitmap? = cover.takeIf { coverUrl == url }

        internal fun isLoadingCoverForTest(): Boolean = loadingCoverUrl != null

        /** The track on screen changed (or its play state): redraw the widgets, if any. */
        fun show(context: Context, title: String, artist: String, coverUrl: String?, playing: Boolean) {
            val next = Shown(title, artist, coverUrl, playing)
            if (next == shown) return
            shown = next
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
            if (ids.isNotEmpty()) render(app, manager, ids)
            // Fetch/cache the cover even when no widget is placed yet: a widget added later
            // (onUpdate) must be able to render the current track's art instead of the launcher icon.
            ensureCover(app, manager)
        }

        private fun ensureCover(app: Context, manager: AppWidgetManager) {
            val targetUrl = shown.coverUrl ?: return
            if (targetUrl == coverUrl) return
            synchronized(coverLock) {
                if (targetUrl == loadingCoverUrl) return
                loadingCoverUrl = targetUrl
            }
            coverScope.launch {
                val bmp = runCatching {
                    coverDecoder(app, targetUrl)?.let { roundCorners(it, 36f) }
                }.getOrNull()
                synchronized(coverLock) {
                    if (loadingCoverUrl == targetUrl) loadingCoverUrl = null
                }
                if (bmp == null) return@launch
                if (shown.coverUrl != targetUrl) {
                    if (!bmp.isRecycled) bmp.recycle()
                    return@launch
                }
                cover = bmp
                this@Companion.coverUrl = targetUrl
                val currentIds = manager.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
                if (currentIds.isNotEmpty()) render(app, manager, currentIds)
            }
        }

        internal fun calculateInSampleSize(
            rawWidth: Int,
            rawHeight: Int,
            reqWidth: Int = COVER_SIZE_PX,
            reqHeight: Int = COVER_SIZE_PX,
        ): Int {
            if (rawWidth <= 0 || rawHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
            var inSampleSize = 1
            if (rawHeight > reqHeight || rawWidth > reqWidth) {
                val halfHeight = rawHeight / 2
                val halfWidth = rawWidth / 2
                while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize
        }

        private fun decodeSampledFile(path: String): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
            }
            return BitmapFactory.decodeFile(path, opts)
        }

        private fun decodeSampledBytes(bytes: ByteArray): Bitmap? {
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }

        private fun decodeSampledStream(openStream: () -> java.io.InputStream?): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
            }
            return openStream()?.use { BitmapFactory.decodeStream(it, null, opts) }
        }

        internal fun decodeCover(context: Context, coverUrl: String): Bitmap? {
            val raw = when {
                coverUrl.startsWith("http://") || coverUrl.startsWith("https://") ->
                    http.newCall(Request.Builder().url(coverUrl).build()).execute().use { r ->
                        if (!r.isSuccessful) return@use null
                        decodeSampledBytes(r.body.bytes())
                    }
                coverUrl.startsWith("file://") ->
                    Uri.parse(coverUrl).path?.let(::decodeSampledFile)
                coverUrl.startsWith("content://") ->
                    decodeSampledStream { context.contentResolver.openInputStream(Uri.parse(coverUrl)) }
                else -> decodeSampledFile(coverUrl)
            } ?: return null
            if (raw.width == COVER_SIZE_PX && raw.height == COVER_SIZE_PX) return raw
            val scaled = Bitmap.createScaledBitmap(raw, COVER_SIZE_PX, COVER_SIZE_PX, true)
            if (scaled !== raw && !raw.isRecycled) {
                raw.recycle()
            }
            return scaled
        }

        private fun roundCorners(source: Bitmap, radiusPx: Float): Bitmap {
            val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
                val rect = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
                canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
                return out
            } finally {
                if (out !== source && !source.isRecycled) {
                    source.recycle()
                }
            }
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val s = shown
            val views = RemoteViews(context.packageName, R.layout.widget_now_playing).apply {
                setTextViewText(R.id.widget_title, s.title.ifBlank { context.getString(R.string.app_name) })
                setTextViewText(R.id.widget_artist, s.artist)
                val bmp = cover.takeIf { coverUrl == s.coverUrl }
                if (bmp != null) setImageViewBitmap(R.id.widget_cover, bmp) else setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
                setImageViewResource(R.id.widget_play, if (s.playing) app.myspoti.host.android.R.drawable.msp_ic_pause else app.myspoti.host.android.R.drawable.msp_ic_play)
                setOnClickPendingIntent(R.id.widget_previous, action(context, ACTION_PREVIOUS, 1))
                setOnClickPendingIntent(R.id.widget_play, action(context, ACTION_TOGGLE, 2))
                setOnClickPendingIntent(R.id.widget_next, action(context, ACTION_NEXT, 3))
                val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
                if (open != null) setOnClickPendingIntent(R.id.widget_root,
                    PendingIntent.getActivity(context, 4, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            manager.updateAppWidget(ids, views)
        }

        private fun action(context: Context, action: String, code: Int) = PendingIntent.getBroadcast(
            context, code, Intent(context, NowPlayingWidget::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
