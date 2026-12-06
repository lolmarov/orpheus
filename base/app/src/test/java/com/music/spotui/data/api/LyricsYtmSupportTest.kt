package com.music.spotui.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsYtmSupportTest {

    @Test
    fun ytmTrackIdIsRecognizedAndExcludesSpotifySource() {
        val ytm = LyricsApi.Track("ytm:dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", "", 213_000L)
        val spotify = LyricsApi.Track("4PTG3Z6ehGkBFwjybzWkR8", "Never Gonna Give You Up", "Rick Astley", "", 213_000L)

        assertTrue(LyricsApi.isYtmTrack(ytm))
        assertFalse(LyricsApi.isYtmTrack(spotify))

        val ytmSources = LyricsApi.sources(ytm).map { it.id }
        assertFalse(ytmSources.contains("spotify"))
        assertTrue(ytmSources.contains("yt_subtitles"))
        assertTrue(ytmSources.contains("lrclib"))

        val spSources = LyricsApi.sources(spotify).map { it.id }
        assertTrue(spSources.contains("spotify"))
        assertFalse(spSources.contains("yt_subtitles"))
    }

    @Test
    fun cleansYouTubeTitlesAndTopicArtistsForLyricsMatch() {
        assertEquals("The Weeknd", LyricsApi.cleanArtist("The Weeknd - Topic, Ariana Grande"))
        assertEquals("Blinding Lights", LyricsApi.cleanTitle("Blinding Lights (Official Music Video)", "The Weeknd - Topic"))
        assertEquals("Hello", LyricsApi.cleanTitle("Adele - Hello (Official Video)", "Adele - Topic"))
        assertEquals("Hello", LyricsApi.cleanTitle("Hello - 2011 Remaster", "Adele"))

        assertTrue(
            LyricsApi.isPlausibleMatch(
                candTitle = "Blinding Lights",
                candArtist = "The Weeknd",
                candDurationSec = 200,
                title = "Blinding Lights (Official Audio)",
                artist = "The Weeknd - Topic",
                durationSec = 201,
            ),
        )
        assertFalse(
            LyricsApi.isPlausibleMatch(
                candTitle = "Save Your Tears",
                candArtist = "The Weeknd",
                candDurationSec = 200,
                title = "Blinding Lights (Official Audio)",
                artist = "The Weeknd - Topic",
                durationSec = 200,
            ),
        )
    }

    @Test
    fun parsesWebVttAndSrtSubtitlesIntoSyncedLyrics() {
        val vtt = """
            WEBVTT
            Kind: captions
            Language: en

            00:01.250 --> 00:04.000 align:start position:0%
            <c>First</c> line
            here

            00:04.500 --> 00:07.000
            First line here

            00:08.000 --> 00:11.000
            <i>Second</i> line
        """.trimIndent()

        val parsedVtt = LyricsApi.parseVtt(vtt)
        assertNotNull(parsedVtt)
        assertTrue(parsedVtt!!.synced)
        assertEquals("YouTube", parsedVtt.provider)
        assertEquals(listOf(1250L, 8000L), parsedVtt.lines.map { it.timeMs })
        assertEquals(listOf("First line here", "Second line"), parsedVtt.lines.map { it.text })

        val srt = """
            1
            00:01:02,500 --> 00:01:05,000
            Chorus line
        """.trimIndent()

        val parsedSrt = LyricsApi.parseSrt(srt)
        assertNotNull(parsedSrt)
        assertEquals(62_500L, parsedSrt!!.lines.single().timeMs)
        assertEquals("Chorus line", parsedSrt.lines.single().text)
    }

    @Test
    fun lyricsApiResolveTrackIdDerivesYtmPrefixFromUrl() {
        assertEquals("ytm:CwkzK-F0Y00", LyricsApi.resolveTrackId("", "ytmusic:track:CwkzK-F0Y00|Gurenge"))
        assertEquals("4PTG3Z6ehGkBFwjybzWkR8", LyricsApi.resolveTrackId("4PTG3Z6ehGkBFwjybzWkR8", "spotify:track:4PTG3Z6ehGkBFwjybzWkR8"))
        assertEquals("", LyricsApi.resolveTrackId("", "local:content://media/1"))
    }
}
