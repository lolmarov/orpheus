package app.myspoti.spotify

import app.myspoti.spotify.bridge.Bridge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MappersCoverTest {

    @Test
    fun `card and playlist resolve Release Radar covers across newjams-images, images items, and spotify image uris`() {
        val cardWithItems = Bridge.json.parseToJsonElement(
            """
            {
              "__typename": "PlaylistResponseWrapper",
              "data": {
                "__typename": "Playlist",
                "uri": "spotify:playlist:37i9dQZEVXb123",
                "name": "Радар новинок",
                "ownerV2": { "data": { "name": "Spotify" } },
                "images": {
                  "items": [
                    {
                      "sources": [
                        { "url": "https://newjams-images.scdn.co/image/ab67647800003f8a/dt/v3/release-radar/abc/ru", "width": 640, "height": 640 }
                      ]
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val mappedCard = card(cardWithItems)!!
        assertEquals(
            "https://newjams-images.scdn.co/image/ab67647800003f8a/dt/v3/release-radar/abc/ru",
            mappedCard.images.single().url,
        )

        val playlistWithDirectItemUrl = Bridge.json.parseToJsonElement(
            """
            {
              "uri": "spotify:playlist:37i9dQZEVXb456",
              "name": "Release Radar",
              "images": {
                "items": [
                  { "url": "spotify:image:ab67647800003f8a112233", "width": 300, "height": 300 }
                ]
              }
            }
            """.trimIndent(),
        )
        val mappedPlaylist = playlist(playlistWithDirectItemUrl)!!
        assertEquals(
            "https://i.scdn.co/image/ab67647800003f8a112233",
            mappedPlaylist.images.single().url,
        )

        val playlistWithCoverArtFallback = Bridge.json.parseToJsonElement(
            """
            {
              "uri": "spotify:playlist:37i9dQZEVXb789",
              "name": "Радар новинок",
              "coverArt": {
                "sources": [
                  { "url": "//newjams-images.scdn.co/image/ab67647800003f8a/xyz", "width": 640, "height": 640 }
                ]
              }
            }
            """.trimIndent(),
        )
        assertEquals(
            "https://newjams-images.scdn.co/image/ab67647800003f8a/xyz",
            playlist(playlistWithCoverArtFallback)!!.images.single().url,
        )
    }
}
