package com.music.spotui.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import app.myspoti.engine.R
import com.bumptech.glide.Glide
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One selected lyric quote line with its optional active translation.
 */
data class LyricShareLine(
    val original: String,
    val translation: String? = null,
)

/**
 * Collects non-blank, non-note `(original, translation)` pairs for [range].
 */
fun collectLyricSharePairs(
    lyrics: Lyrics,
    range: IntRange,
    translations: List<String>? = null,
): List<LyricShareLine> = range.mapNotNull { idx ->
    val orig = lyrics.lines.getOrNull(idx)?.text?.trim().orEmpty()
    if (orig.isEmpty() || orig == "♪") return@mapNotNull null
    val tr = translations?.getOrNull(idx)?.trim()
        ?.takeIf { it.isNotEmpty() && it != "♪" && !it.equals(orig, ignoreCase = true) }
    LyricShareLine(original = orig, translation = tr)
}

/**
 * Formats selected `(original, translation)` lyric pairs as shareable quote text.
 */
fun formatSharedLyricQuote(
    pairs: List<LyricShareLine>,
    title: String,
    artist: String,
    trackUrl: String? = null,
): String {
    if (pairs.isEmpty()) return ""
    val hasTranslations = pairs.any { !it.translation.isNullOrBlank() }
    return buildString {
        if (hasTranslations) {
            append(
                pairs.joinToString("\n\n") { pair ->
                    if (pair.translation.isNullOrBlank()) pair.original
                    else "${pair.original}\n${pair.translation}"
                },
            )
        } else {
            append(pairs.joinToString("\n") { it.original })
        }
        append("\n\n— ").append(title).append(" · ").append(artist)
        if (!trackUrl.isNullOrBlank()) {
            append('\n').append(trackUrl)
        }
    }
}

private fun currentTrackShareUrl(): String? {
    val id = SongPlayer.currentTrackId
    val npUri = SongPlayer.nowPlaying.value.uri
    return when {
        id.isNotBlank() -> "https://open.spotify.com/track/$id"
        npUri.startsWith("ytmusic:track:") -> {
            val vid = npUri.removePrefix("ytmusic:track:").substringBefore('|').trim()
            if (vid.isNotBlank()) "https://music.youtube.com/watch?v=$vid" else null
        }
        else -> null
    }
}

/**
 * Sends the lines [range] of [lyrics] as text (including active translations when available),
 * followed by "— Title · Artist" and the song's link.
 */
fun shareLyricLines(
    context: Context,
    lyrics: Lyrics,
    range: IntRange,
    title: String,
    artist: String,
    translations: List<String>? = null,
) {
    val pairs = collectLyricSharePairs(lyrics, range, translations)
    if (pairs.isEmpty()) return
    val text = formatSharedLyricQuote(pairs, title, artist, currentTrackShareUrl())
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(
        Intent.createChooser(send, context.getString(R.string.lyrics_share))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/**
 * Renders a 1080×1350 dark Orpheus quote card PNG containing original lines and optional translations.
 */
fun renderLyricQuoteCard(
    pairs: List<LyricShareLine>,
    title: String,
    artist: String,
    cover: Bitmap? = null,
    accentColorArgb: Int = 0xFFFF4F6D.toInt(),
): Bitmap {
    val w = 1080
    val h = 1350
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // Deep obsidian background + blurred cover wash + accent gradient.
    c.drawColor(Color.rgb(10, 9, 14))
    if (cover != null) {
        val tiny = Bitmap.createScaledBitmap(cover, 16, 16, true)
        c.drawBitmap(tiny, null, RectF(-120f, -120f, w + 120f, h + 120f), paint)
    }
    val tintTop = Color.argb(
        115,
        Color.red(accentColorArgb),
        Color.green(accentColorArgb),
        Color.blue(accentColorArgb),
    )
    paint.shader = LinearGradient(
        0f,
        0f,
        0f,
        h.toFloat(),
        intArrayOf(tintTop, Color.argb(215, 10, 9, 14), Color.argb(245, 10, 9, 14)),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    paint.shader = null

    // Inner glass/tonal quote surface.
    val cardMargin = 64f
    val cardRect = RectF(cardMargin, 96f, w - cardMargin, h - 96f)
    paint.color = Color.argb(232, 21, 19, 28)
    c.drawRoundRect(cardRect, 40f, 40f, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2f
    paint.color = Color.argb(38, 255, 255, 255)
    c.drawRoundRect(cardRect, 40f, 40f, paint)
    paint.style = Paint.Style.FILL

    val innerLeft = cardRect.left + 56f
    val innerRight = cardRect.right - 56f
    val contentWidth = (innerRight - innerLeft).toInt()
    var y = cardRect.top + 56f

    // Header: mini cover + track title & artist.
    val coverSize = 112f
    val coverBox = RectF(innerLeft, y, innerLeft + coverSize, y + coverSize)
    if (cover != null) {
        val layer = c.saveLayer(coverBox, null)
        paint.color = Color.BLACK
        c.drawRoundRect(coverBox, 22f, 22f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(cover, null, coverBox, paint)
        paint.xfermode = null
        c.restoreToCount(layer)
    } else {
        paint.color = accentColorArgb
        c.drawRoundRect(coverBox, 22f, 22f, paint)
    }

    val headerTextLeft = coverBox.right + 28f
    val headerTextWidth = (innerRight - headerTextLeft).toInt().coerceAtLeast(100)
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 246, 250)
        textSize = 36f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val titleLayout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, headerTextWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(2)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()
    c.save()
    c.translate(headerTextLeft, y + 6f)
    titleLayout.draw(c)
    c.restore()

    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(165, 173, 194)
        textSize = 28f
    }
    val artistLayout = StaticLayout.Builder.obtain(artist, 0, artist.length, artistPaint, headerTextWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(1)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()
    c.save()
    c.translate(headerTextLeft, y + 14f + titleLayout.height)
    artistLayout.draw(c)
    c.restore()

    y += maxOf(coverSize, titleLayout.height + artistLayout.height + 20f) + 34f
    paint.color = Color.argb(30, 255, 255, 255)
    c.drawRect(innerLeft, y, innerRight, y + 2f, paint)
    y += 40f

    // Quote lines (+ active translations underneath).
    val hasTranslations = pairs.any { !it.translation.isNullOrBlank() }
    val dense = pairs.size >= 5 || (pairs.size >= 4 && hasTranslations)
    val origPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 246, 250)
        textSize = if (dense) 34f else 42f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val trPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 128, 151)
        textSize = if (dense) 25f else 30f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    val maxBodyBottom = cardRect.bottom - 92f

    for (pair in pairs) {
        val origLayout = StaticLayout.Builder.obtain(pair.original, 0, pair.original.length, origPaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(4f, 1.05f)
            .build()
        if (y + origLayout.height > maxBodyBottom) break
        c.save()
        c.translate(innerLeft, y)
        origLayout.draw(c)
        c.restore()
        y += origLayout.height

        val tr = pair.translation?.trim()
        if (!tr.isNullOrBlank()) {
            val trLayout = StaticLayout.Builder.obtain(tr, 0, tr.length, trPaint, contentWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(3f, 1.05f)
                .build()
            if (y + 8f + trLayout.height <= maxBodyBottom) {
                y += 8f
                c.save()
                c.translate(innerLeft, y)
                trLayout.draw(c)
                c.restore()
                y += trLayout.height
            }
        }
        y += if (dense) 22f else 28f
    }

    // Orpheus footer mark.
    val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 79, 109) }
    c.drawCircle(innerLeft + 8f, cardRect.bottom - 48f, 8f, dotPaint)
    val markPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 245, 246, 250)
        textSize = 28f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.08f
    }
    c.drawText("Orpheus", innerLeft + 28f, cardRect.bottom - 38f, markPaint)

    return out
}

/**
 * Exports a quote image card (with original lines and active translations) via [FileProvider].
 */
suspend fun shareLyricCard(
    context: Context,
    lyrics: Lyrics,
    range: IntRange,
    title: String,
    artist: String,
    coverUri: String,
    accentColor: androidx.compose.ui.graphics.Color,
    translations: List<String>? = null,
): Boolean {
    val pairs = collectLyricSharePairs(lyrics, range, translations)
    if (pairs.isEmpty()) return false
    val accentArgb = accentColor.toArgb()
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val cover = if (coverUri.isBlank()) null else {
                val bmp = Glide.with(context.applicationContext)
                    .asBitmap()
                    .load(app.myspoti.host.android.Covers.large(coverUri))
                    .submit(600, 600)
                    .get()
                if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp
            }
            val card = renderLyricQuoteCard(pairs, title, artist, cover, accentArgb)
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            File(dir, "orpheus_lyrics_card.png").also { f ->
                f.outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }.getOrNull()
    } ?: return false

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(send, context.getString(R.string.lyrics_share))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    return true
}
