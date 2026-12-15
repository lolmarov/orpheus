package app.myspoti.spotify

import app.myspoti.api.TrackFacts
import app.myspoti.api.TrackFactsCache
import app.myspoti.spotify.bridge.Bridge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackFactsTest {

    private fun json(raw: String) = Bridge.json.parseToJsonElement(raw.trimIndent())

    @Test
    fun `track captures every explicit fact its answer carries`() {
        val uri = "spotify:track:factsCapturePresent"
        val mapped = track(
            json(
                """
                {
                  "uri": "$uri",
                  "name": "Song",
                  "duration": { "totalMilliseconds": 1234 },
                  "genres": [ "rock", "art rock" ],
                  "originalReleaseYear": 1977,
                  "discNumber": 2,
                  "trackNumber": 5,
                  "popularity": 87,
                  "recordingMbid": "0f2b1a4e-8c3d-4b7e-9b1a-1234567890ab",
                  "backgroundCue": true,
                  "hasVocals": false
                }
                """,
            ),
        )
        assertNotNull(mapped)
        val facts = TrackFactsCache.get(uri)!!
        assertEquals("rock, art rock", facts.genre)
        assertEquals(1977, facts.originalYear)
        assertEquals(2, facts.disc)
        assertEquals(5, facts.position)
        assertEquals(0.87, facts.popularity ?: Double.NaN, 1e-9)
        assertEquals("0f2b1a4e-8c3d-4b7e-9b1a-1234567890ab", facts.recordingMbid)
        assertEquals(true, facts.backgroundCue)
        assertEquals(false, facts.hasVocals)
    }

    @Test
    fun `track reads a singular genre and the album's genres`() {
        val singular = "spotify:track:factsGenreSingular"
        track(json("""{ "uri": "$singular", "name": "A", "genre": "jazz" }"""))
        assertEquals("jazz", TrackFactsCache.get(singular)?.genre)

        val fromAlbum = "spotify:track:factsGenreAlbum"
        track(
            json(
                """
                {
                  "uri": "$fromAlbum",
                  "name": "B",
                  "albumOfTrack": { "uri": "spotify:album:1", "genres": [ "ambient" ] }
                }
                """,
            ),
        )
        assertEquals("ambient", TrackFactsCache.get(fromAlbum)?.genre)
    }

    @Test
    fun `absent metadata stores nothing`() {
        val uri = "spotify:track:factsAbsent"
        val mapped = track(
            json(
                """
                {
                  "uri": "$uri",
                  "name": "No metadata",
                  "duration": { "totalMilliseconds": 900 },
                  "artists": { "items": [ { "uri": "spotify:artist:1", "profile": { "name": "Someone" } } ] },
                  "albumOfTrack": {
                    "uri": "spotify:album:1",
                    "name": "A reissue",
                    "date": { "year": 2015 },
                    "coverArt": { "sources": [ { "url": "https://i.scdn.co/image/abc", "width": 640 } ] }
                  }
                }
                """,
            ),
        )
        assertNotNull(mapped)
        assertNull(TrackFactsCache.get(uri))
    }

    @Test
    fun `no fact is inferred from the artist, the row or the title`() {
        val uri = "spotify:track:factsNoInference"
        track(
            json(
                """
                {
                  "uri": "$uri",
                  "name": "Rock Anthem 1977",
                  "index": 4,
                  "rowIndex": 11,
                  "artist": { "genres": [ "rock" ] },
                  "artists": { "items": [ { "uri": "spotify:artist:1", "profile": { "name": "Band" }, "genres": [ "rock" ] } ] },
                  "albumOfTrack": {
                    "uri": "spotify:album:1",
                    "date": { "year": 2015, "isoString": "2015-03-01" },
                    "releaseDate": "2015-03-01"
                  },
                  "saved": true
                }
                """,
            ),
        )
        assertNull(TrackFactsCache.get(uri))
    }

    @Test
    fun `popularity outside 0 to 100 and an invalid mbid are dropped`() {
        val uri = "spotify:track:factsInvalid"
        track(
            json(
                """
                {
                  "uri": "$uri",
                  "name": "Odd",
                  "popularity": 150,
                  "recordingMbid": "not-a-uuid"
                }
                """,
            ),
        )
        assertNull(TrackFactsCache.get(uri))
    }

    @Test
    fun `popularity zero is a real value, not an absence`() {
        val uri = "spotify:track:factsZeroPopularity"
        track(json("""{ "uri": "$uri", "name": "Cold", "popularity": 0 }"""))
        assertEquals(0.0, TrackFactsCache.get(uri)?.popularity!!, 1e-9)
    }

    @Test
    fun `later answers merge into earlier facts and never erase them`() {
        val uri = "spotify:track:factsMerge"
        track(json("""{ "uri": "$uri", "name": "First", "genre": "jazz", "popularity": 50 }"""))
        assertEquals("jazz", TrackFactsCache.get(uri)?.genre)

        track(
            json(
                """
                {
                  "uri": "$uri",
                  "name": "Second",
                  "discNumber": 1,
                  "trackNumber": 2,
                  "hasVocals": true
                }
                """,
            ),
        )
        val merged = TrackFactsCache.get(uri)!!
        assertEquals("jazz", merged.genre)
        assertEquals(0.5, merged.popularity ?: Double.NaN, 1e-9)
        assertEquals(1, merged.disc)
        assertEquals(2, merged.position)
        assertEquals(true, merged.hasVocals)
        assertNull(merged.originalYear)
        assertNull(merged.recordingMbid)
        assertNull(merged.backgroundCue)

        // A non-empty genre from a later answer replaces an earlier one; a blank one never wins.
        track(json("""{ "uri": "$uri", "name": "Third", "genre": "bebop" }"""))
        assertEquals("bebop", TrackFactsCache.get(uri)?.genre)
        TrackFactsCache.put(uri, TrackFacts(genre = "  "))
        assertEquals("bebop", TrackFactsCache.get(uri)?.genre)
    }

    @Test
    fun `empty facts are not cached`() {
        val uri = "spotify:track:factsEmptyPut"
        TrackFactsCache.put(uri, TrackFacts())
        assertNull(TrackFactsCache.get(uri))
        TrackFactsCache.put("", TrackFacts(genre = "jazz"))
        assertNull(TrackFactsCache.get(""))
    }

    @Test
    fun `the cache keeps at most 3000 entries`() {
        val prefix = "spotify:track:factsBound"
        for (i in 0..3000) {
            TrackFactsCache.put("$prefix$i", TrackFacts(position = i + 1))
        }
        assertNull(TrackFactsCache.get("$prefix" + 0))
        assertNotNull(TrackFactsCache.get("$prefix" + 3000))
    }

    @Test
    fun `facts carry defaults when nothing is known`() {
        val facts = TrackFacts()
        assertEquals("", facts.genre)
        assertNull(facts.originalYear)
        assertNull(facts.disc)
        assertNull(facts.position)
        assertNull(facts.popularity)
        assertNull(facts.recordingMbid)
        assertNull(facts.backgroundCue)
        assertNull(facts.hasVocals)
        assertTrue(TrackFacts().isEmpty)
        assertFalse(TrackFacts(genre = "jazz").isEmpty)
    }
}
