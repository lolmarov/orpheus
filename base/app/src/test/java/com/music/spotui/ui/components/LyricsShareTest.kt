package com.music.spotui.ui.components

import android.app.Application
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class LyricsShareTest {

    @Test
    fun collectLyricSharePairsSkipsNotesAndPairsTranslations() {
        val lyrics = Lyrics(
            lines = listOf(
                LyricLine(0L, "First line"),
                LyricLine(1000L, "♪"),
                LyricLine(2000L, "Second line"),
                LyricLine(3000L, "   "),
            ),
            synced = true,
        )
        val translations = listOf("Первая строка", "", "Second line", "")
        val pairs = collectLyricSharePairs(lyrics, 0..3, translations)
        assertEquals(2, pairs.size)
        assertEquals(LyricShareLine("First line", "Первая строка"), pairs[0])
        // Translation identical to original is omitted cleanly.
        assertEquals(LyricShareLine("Second line", null), pairs[1])
    }

    @Test
    fun formatSharedLyricQuoteFormatsWithAndWithoutTranslation() {
        val plain = formatSharedLyricQuote(
            pairs = listOf(LyricShareLine("Line one"), LyricShareLine("Line two")),
            title = "Numb",
            artist = "Linkin Park",
            trackUrl = "https://open.spotify.com/track/123",
        )
        assertEquals(
            "Line one\nLine two\n\n— Numb · Linkin Park\nhttps://open.spotify.com/track/123",
            plain,
        )

        val bilingual = formatSharedLyricQuote(
            pairs = listOf(
                LyricShareLine("Line one", "Первая строка"),
                LyricShareLine("Line two", "Вторая строка"),
            ),
            title = "Numb",
            artist = "Linkin Park",
        )
        assertEquals(
            "Line one\nПервая строка\n\nLine two\nВторая строка\n\n— Numb · Linkin Park",
            bilingual,
        )
    }

    @Test
    fun renderLyricQuoteCardProducesNonEmptyBitmapWithTranslation() {
        val pairs = listOf(
            LyricShareLine("I've become so numb", "Я так онемел"),
            LyricShareLine("I can't feel you there", "Я больше не чувствую тебя"),
        )
        val bmp = renderLyricQuoteCard(
            pairs = pairs,
            title = "Numb",
            artist = "Linkin Park",
            cover = null,
            accentColorArgb = 0xFFFF4F6D.toInt(),
        )
        assertEquals(1080, bmp.width)
        assertEquals(1350, bmp.height)
        assertFalse(bmp.isRecycled)
        assertTrue(bmp.getPixel(540, 675) != 0)
    }
}
