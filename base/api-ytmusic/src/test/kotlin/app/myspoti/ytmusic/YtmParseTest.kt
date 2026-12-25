package app.myspoti.ytmusic

import app.myspoti.api.ArtistRef
import app.myspoti.api.Track
import app.myspoti.api.bestCoverUrl
import app.myspoti.api.resolveYtmCoverUri
import app.myspoti.ytmusic.YtmParse.Item
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The web app's answers, as synthetic fixtures shaped like the recorded ones (no real titles). */
class YtmParseTest {
    companion object {
        fun fixture(name: String): JsonObject =
            Json.parseToJsonElement(YtmParseTest::class.java.getResourceAsStream("/fixtures/$name.json")!!.bufferedReader().readText()).jsonObject
    }

    @Test fun `liked music rows, not the suggestions under them, and the next page's token`() {
        val a = fixture("liked")
        val songs = YtmParse.rows(a).filterIsInstance<Item.Song>().map { it.track }
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1", "ytmusic:track:vidAAAAAAA2"), songs.map { it.uri })
        val one = songs[0]
        assertEquals("Song One", one.name)
        assertEquals(225_000L, one.durationMs)
        assertEquals(listOf("ytmusic:artist:UCartistA000000000000000"), one.artists.map { it.uri })
        assertEquals("ytmusic:album:MPREb_albumX", one.album?.uri)
        assertTrue(one.explicit)
        assertEquals("set1", one.uid)
        assertEquals(3_723_000L, songs[1].durationMs)
        assertNull(songs[1].album)
        assertEquals("TOKEN-PAGE-2", YtmParse.continuation(a))
    }

    @Test fun `a continuation answer, without podcast episodes`() {
        val more = YtmParse.rows(fixture("liked-more")).filterIsInstance<Item.Song>().map { it.track.uri }
        assertEquals(listOf("ytmusic:track:vidAAAAAAA3"), more)
        assertNull(YtmParse.continuation(fixture("liked-more")))
    }

    @Test fun `the account's playlists, without the new playlist card`() {
        val p = YtmParse.cards(fixture("playlists")).filterIsInstance<Item.PlaylistItem>().map { it.playlist }
        assertEquals(listOf("ytmusic:playlist:LM", "ytmusic:playlist:PLroadmix0001"), p.map { it.uri })
        assertEquals(12, p[1].trackCount)
        assertEquals("Tester", p[1].owner)
        assertTrue(p[1].images.isNotEmpty())
    }

    @Test fun `a search, its top result, songs and videos, albums, playlists`() {
        val items = YtmParse.search(fixture("search"))
        val artist = items.filterIsInstance<Item.ArtistItem>().single().artist
        assertEquals("ytmusic:artist:UCartistA000000000000000", artist.uri)
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1", "ytmusic:track:vidVIDEO001"), items.filterIsInstance<Item.Song>().map { it.track.uri })
        val album = items.filterIsInstance<Item.AlbumItem>().single().album
        assertEquals("ytmusic:album:MPREb_albumX", album.uri)
        assertEquals("2021", album.releaseDate)
        assertEquals("Artist A", album.artists.single().name)
        assertEquals("ytmusic:playlist:PLroadmix0001", items.filterIsInstance<Item.PlaylistItem>().single().playlist.uri)
    }

    @Test fun `an album page, its header and its songs, which take the album and its artist`() {
        val (album, songs) = YtmParse.album("MPREb_albumX", fixture("album"))
        assertEquals("Album X", album.name)
        assertEquals("single", album.type)
        assertEquals("2021", album.releaseDate)
        assertEquals(2, album.trackCount)
        assertEquals(listOf("vidAAAAAAA1", "vidAAAAAAA3"), songs.map { it.uri.substringAfterLast(':') })
        assertTrue(songs.all { it.album?.uri == "ytmusic:album:MPREb_albumX" && it.artists.single().uri == "ytmusic:artist:UCartistA000000000000000" })
        assertEquals(240_000L, songs[1].durationMs)
    }

    @Test fun `an artist page, top songs, releases, related artists`() {
        val p = YtmParse.artist("UCartistA000000000000000", fixture("artist"))
        assertEquals("Artist A", p.artist.name)
        assertEquals("A synthetic artist.", p.about)
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1"), p.songs.map { it.uri })
        assertEquals(listOf("Album X", "Album Y"), p.albums.map { it.name })
        assertEquals(listOf("ytmusic:artist:UCartistB000000000000000"), p.related.map { it.uri })
    }

    @Test fun `a song read from its watch-next list`() {
        val t = YtmParse.watchNextTrack("vidAAAAAAA1", fixture("next"))!!
        assertEquals("Song One", t.name)
        assertEquals(225_000L, t.durationMs)
        assertEquals("ytmusic:album:MPREb_albumX", t.album?.uri)
        assertEquals("Artist A", t.artists.single().name)
        assertNull(YtmParse.watchNextTrack("vidMISSING1", fixture("next")))
    }

    @Test fun `lengths and odd answers`() {
        assertEquals(59_000L, YtmParse.lengthMs("0:59"))
        assertNull(YtmParse.lengthMs("2021"))
        assertNull(YtmParse.lengthMs(null))
        assertTrue(YtmParse.rows(JsonObject(emptyMap())).isEmpty())
        assertFalse(YtmParse.search(JsonObject(emptyMap())).isNotEmpty())
    }

    @Test fun `homePage parses mood chips, quick picks, mixes, and 16_9 video cards`() {
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "header": {
                            "chipCloudRenderer": {
                              "chips": [{
                                "chipCloudChipRenderer": {
                                  "text": { "runs": [{ "text": "Энергия" }] },
                                  "isSelected": true,
                                  "navigationEndpoint": { "browseEndpoint": { "browseId": "FEmusic_home", "params": "ggMPOg1uX1JOQWZFeDByc2Jm" } }
                                }
                              }]
                            }
                          },
                          "contents": [
                            {
                              "musicShelfRenderer": {
                                "title": { "runs": [{ "text": "Быстрый выбор" }] },
                                "contents": [{
                                  "musicResponsiveListItemRenderer": {
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Weight of the World", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidQP1" } } }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Keiichi Okabe" }] } } }
                                    ],
                                    "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/1.jpg", "width": 120, "height": 120 }] } } }
                                  }
                                }]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Миксы для вас" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Супермикс" }] },
                                      "subtitle": { "runs": [{ "text": "Обновляется постоянно" }] },
                                      "navigationEndpoint": { "browseEndpoint": { "browseId": "VLRDsuper1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/mix.jpg", "width": 544, "height": 544 }] } } }
                                    }
                                  },
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Boiler Room Live" }] },
                                      "subtitle": { "runs": [{ "text": "Fred again.." }, { "text": "•" }, { "text": "58:14" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidLIVE1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnailCrop": "MUSIC_THUMBNAIL_CROP_UNSPECIFIED", "thumbnail": { "thumbnails": [{ "url": "https://img/live.jpg", "width": 1280, "height": 720 }] } } }
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val home = YtmParse.homePage(Json.parseToJsonElement(raw))
        assertEquals(1, home.chips.size)
        assertEquals("Энергия", home.chips[0].title)
        assertTrue(home.chips[0].selected)
        assertEquals("ytmusic:track:vidQP1", home.quickPicks.single().uri)
        assertEquals("ytmusic:playlist:RDsuper1", home.shelves.flatMap { it.items }.filterIsInstance<Item.PlaylistItem>().single().playlist.uri)
        assertEquals("vidLIVE1", home.videos.single().videoId)
        assertEquals("58:14", home.videos.single().durationText)
        assertEquals(YtmParse.ShelfLayoutHint.TRACKS_4ROW, home.shelves[0].layoutHint)
        assertEquals(YtmParse.ShelfLayoutHint.MIXED, home.shelves[1].layoutHint)
        assertEquals("vidLIVE1", home.shelves[1].items.filterIsInstance<Item.Video>().single().video.videoId)
    }

    @Test fun `explorePage parses new releases, mood buttons, charts, and videos`() {
        val exploreRaw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicCarouselShelfRenderer": {
                        "contents": [
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "New LP" }] },
                              "subtitle": { "runs": [{ "text": "Album" }, { "text": "•" }, { "text": "2026" }] },
                              "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_new1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } },
                              "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/a.jpg", "width": 544, "height": 544 }] } } }
                            }
                          },
                          {
                            "musicNavigationButtonRenderer": {
                              "buttonText": { "runs": [{ "text": "Фокус" }] },
                              "solid": { "leftStripeColor": 4285237503 },
                              "clickCommand": { "browseEndpoint": { "browseId": "FEmusic_moods_and_genres_category", "params": "mood1" } }
                            }
                          }
                        ]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val chartsRaw = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Chart Hit", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidChart1" } } }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Top Artist" }] } } }
                      ],
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/c.jpg", "width": 120, "height": 120 }] } } }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val page = YtmParse.explorePage(Json.parseToJsonElement(exploreRaw), Json.parseToJsonElement(chartsRaw))
        assertEquals("ytmusic:album:MPREb_new1", page.newReleases.single().uri)
        assertEquals("Фокус", page.moods.single().title)
        assertEquals("ytmusic:track:vidChart1", page.charts.single().uri)
    }

    @Test fun `playlistHeader and likedCount parse header metadata`() {
        val liked = fixture("liked")
        assertEquals(2, YtmParse.likedCount(liked))
        val pl = YtmParse.playlistHeader("VLPLtest1", fixture("album"))
        assertEquals("Album X", pl?.name)
    }

    @Test fun `homePage preserves shelf order, listen again, full quick picks gt 4, artists, and continuation`() {
        val qpRows = (1..6).joinToString(",") { i ->
            """
            {
              "musicResponsiveListItemRenderer": {
                "flexColumns": [
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "QP $i", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidQP$i" } } }] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist $i" }] } } }
                ],
                "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/qp$i.jpg", "width": 120, "height": 120 }] } } }
              }
            }
            """.trimIndent()
        }
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "continuations": [
                            { "nextContinuationData": { "continuation": "HOME-CONT-1" } }
                          ],
                          "contents": [
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Послушайте снова" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Repeat Song" }] },
                                      "subtitle": { "runs": [{ "text": "Artist R" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidREP1" } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/rep.jpg", "width": 226, "height": 226 }] } } }
                                    }
                                  },
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Repeat Album" }] },
                                      "subtitle": { "runs": [{ "text": "Album" }, { "text": "•" }, { "text": "2024" }] },
                                      "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_rep1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/al.jpg", "width": 226, "height": 226 }] } } }
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "musicShelfRenderer": {
                                "title": { "runs": [{ "text": "Быстрый выбор" }] },
                                "contents": [$qpRows]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Любимые артисты" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Artist Fav" }] },
                                      "subtitle": { "runs": [{ "text": "1M subscribers" }] },
                                      "navigationEndpoint": { "browseEndpoint": { "browseId": "UCfav0001", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/ar.jpg", "width": 226, "height": 226 }] } } }
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val home = YtmParse.homePage(Json.parseToJsonElement(raw))
        assertEquals("HOME-CONT-1", home.continuation)
        assertEquals(listOf("Послушайте снова", "Быстрый выбор", "Любимые артисты"), home.shelves.map { it.title })
        assertTrue(home.shelves[0].isListenAgain)
        assertEquals("Послушайте снова", home.listenAgain?.title)
        assertEquals(2, home.listenAgain?.items?.size)
        assertTrue(home.shelves[1].isQuickPicks)
        assertEquals(6, home.quickPicks.size)
        assertEquals("ytmusic:artist:UCfav0001", home.shelves[2].items.filterIsInstance<Item.ArtistItem>().single().artist.uri)
    }

    @Test fun `homePage parses sectionListContinuation page`() {
        val contRaw = """
            {
              "continuationContents": {
                "sectionListContinuation": {
                  "continuations": [
                    { "nextContinuationData": { "continuation": "HOME-CONT-2" } }
                  ],
                  "contents": [
                    {
                      "musicCarouselShelfRenderer": {
                        "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Забытые хиты" }] } } },
                        "contents": [
                          {
                            "musicTwoRowItemRenderer": {
                              "title": { "runs": [{ "text": "Forgotten Mix" }] },
                              "subtitle": { "runs": [{ "text": "YouTube Music" }] },
                              "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLforg1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } },
                              "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/f.jpg", "width": 544, "height": 544 }] } } }
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val page = YtmParse.homePage(Json.parseToJsonElement(contRaw))
        assertEquals("HOME-CONT-2", page.continuation)
        assertEquals(listOf("Забытые хиты"), page.shelves.map { it.title })
        assertEquals("ytmusic:playlist:PLforg1", page.shelves.single().items.filterIsInstance<Item.PlaylistItem>().single().playlist.uri)
    }

    @Test fun `samplesPage parses immersive renderers and continuation`() {
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "continuations": [
                            { "nextContinuationData": { "continuation": "SAMPLES-CONT-2" } }
                          ],
                          "contents": [
                            {
                              "musicImmersiveItemRenderer": {
                                "title": { "runs": [{ "text": "Sample Track" }] },
                                "subtitle": { "runs": [{ "text": "Band S", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCbandS", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" } } } } }] },
                                "navigationEndpoint": { "watchEndpoint": { "videoId": "vidSMP1", "playlistId": "RDAMVMvidSMP1" } },
                                "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/smp1.jpg", "width": 720, "height": 1280 }] } } }
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val page = YtmParse.samplesPage(Json.parseToJsonElement(raw))
        assertEquals("SAMPLES-CONT-2", page.continuation)
        assertFalse(page.isFallback)
        assertEquals(1, page.items.size)
        assertEquals("vidSMP1", page.items[0].videoId)
        assertEquals("Band S", page.items[0].artist)
        assertEquals("RDAMVMvidSMP1", page.items[0].playlistId)
    }

    @Test fun `explorePage preserves named sections, navButtons, and libraryAlbums and libraryArtists parse library items`() {
        val exploreRaw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [
                      {
                        "musicCarouselShelfRenderer": {
                          "contents": [
                            {
                              "musicNavigationButtonRenderer": {
                                "buttonText": { "runs": [{ "text": "Новинки" }] },
                                "clickCommand": { "browseEndpoint": { "browseId": "FEmusic_new_releases" } }
                              }
                            }
                          ]
                        }
                      },
                      {
                        "musicCarouselShelfRenderer": {
                          "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Новые альбомы и синглы" }] } } },
                          "contents": [
                            {
                              "musicTwoRowItemRenderer": {
                                "title": { "runs": [{ "text": "Exp Album" }] },
                                "subtitle": { "runs": [{ "text": "Album" }] },
                                "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_exp1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } },
                                "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/e.jpg", "width": 544, "height": 544 }] } } }
                              }
                            }
                          ]
                        }
                      }
                    ]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val moodsRaw = """
            {
              "contents": {
                "musicNavigationButtonRenderer": {
                  "buttonText": { "runs": [{ "text": "Чилл" }] },
                  "solid": { "leftStripeColor": 4289988085 },
                  "clickCommand": { "browseEndpoint": { "browseId": "FEmusic_moods_and_genres_category", "params": "chill1" } }
                }
              }
            }
        """.trimIndent()
        val exp = YtmParse.explorePage(Json.parseToJsonElement(exploreRaw), null, Json.parseToJsonElement(moodsRaw))
        assertEquals(listOf("Новые альбомы и синглы"), exp.sections.map { it.title })
        assertEquals(listOf("Новинки"), exp.navButtons.map { it.title })
        assertEquals(listOf("Чилл"), exp.moods.map { it.title })

        val libAlbumsRaw = """
            {
              "contents": {
                "gridRenderer": {
                  "items": [
                    {
                      "musicTwoRowItemRenderer": {
                        "title": { "runs": [{ "text": "Saved Album" }] },
                        "subtitle": { "runs": [{ "text": "Album" }] },
                        "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_saved1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } },
                        "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/sa.jpg", "width": 544, "height": 544 }] } } }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val libArtistsRaw = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "contents": [
                    {
                      "musicResponsiveListItemRenderer": {
                        "flexColumns": [
                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Saved Artist" }] } } },
                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "5 songs" }] } } }
                        ],
                        "navigationEndpoint": { "browseEndpoint": { "browseId": "MPLAUCsavedArtist1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" } } } },
                        "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/sar.jpg", "width": 120, "height": 120 }] } } }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        assertEquals("ytmusic:album:MPREb_saved1", YtmParse.libraryAlbums(Json.parseToJsonElement(libAlbumsRaw)).single().uri)
        assertEquals("ytmusic:artist:UCsavedArtist1", YtmParse.libraryArtists(Json.parseToJsonElement(libArtistsRaw)).single().uri)
    }

    @Test fun `v0_3 thumbnail upgrade, mixed shelf retention, podcast filter, and mixedForYou parsing`() {
        val rawHome = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "header": {
                            "chipCloudRenderer": {
                              "chips": [
                                { "chipCloudChipRenderer": { "text": { "runs": [{ "text": "Подкасты" }] }, "navigationEndpoint": { "browseEndpoint": { "browseId": "FEmusic_home", "params": "pod" } } } },
                                { "chipCloudChipRenderer": { "text": { "runs": [{ "text": "Заряд энергии" }] }, "navigationEndpoint": { "browseEndpoint": { "browseId": "FEmusic_home", "params": "en" } } } }
                              ]
                            }
                          },
                          "contents": [
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Послушать ещё раз" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "LowRes Thumb Song" }] },
                                      "subtitle": { "runs": [{ "text": "Artist" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidLowRes01" } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj", "width": 120, "height": 120 }] } } }
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Находки дня" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Рекомендации для вас" }] },
                                      "subtitle": { "runs": [{ "text": "YouTube Music" }] },
                                      "navigationEndpoint": { "browseEndpoint": { "browseId": "VLRDTMAK5uy_disc", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [] } } }
                                    }
                                  },
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "DEMON'S SHOT" }] },
                                      "subtitle": { "runs": [{ "text": "Artist X" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidDemonShot1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [] } } }
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val home = YtmParse.homePage(Json.parseToJsonElement(rawHome))
        assertEquals(listOf("Заряд энергии"), home.chips.map { it.title })
        assertTrue(home.listenAgain != null)
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w600-h600-l90-rj",
            home.listenAgain!!.items.filterIsInstance<Item.Song>().single().track.album?.images?.firstOrNull()?.url,
        )
        val picks = home.shelves.first { it.title == "Находки дня" }
        assertEquals(1, picks.items.filterIsInstance<Item.PlaylistItem>().size)
        val pickSongs = picks.items.filterIsInstance<Item.Song>().map { it.track }
        assertEquals(1, pickSongs.size)
        assertEquals(
            "https://i.ytimg.com/vi/vidDemonShot1/hqdefault.jpg",
            pickSongs.single().album?.images?.firstOrNull()?.url,
        )

        val mixedRaw = """
            {
              "header": { "musicResponsiveHeaderRenderer": { "title": { "runs": [{ "text": "Миксы для вас" }] } } },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "gridRenderer": {
                              "items": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Понравившаяся музыка" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLLM", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Мой супермикс" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLRDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } }
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val mixed = YtmParse.mixedForYou(Json.parseToJsonElement(mixedRaw))
        assertEquals("Миксы для вас", mixed.title)
        assertEquals(listOf("Мой супермикс"), mixed.items.filterIsInstance<Item.PlaylistItem>().map { it.playlist.name })
    }

    @Test fun `single-pass parseShelf classifies ShelfLayoutHint, Item_Video, and filters podcast shelves`() {
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Подкасты и шоу" }] } } },
                                "contents": [{
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Show 1" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLpod1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } }
                                  }
                                }]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Видеоклипы для вас" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Clip One" }] },
                                      "subtitle": { "runs": [{ "text": "Band A" }, { "text": "•" }, { "text": "3:42" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidCLIP1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/clip=w320-h180-l90-rj", "width": 320, "height": 180 }] } } }
                                    }
                                  },
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Clip Two" }] },
                                      "subtitle": { "runs": [{ "text": "Band B" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidCLIP2" } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [] } } }
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "musicShelfRenderer": {
                                "title": { "runs": [{ "text": "Трендовые треки" }] },
                                "contents": [{
                                  "musicResponsiveListItemRenderer": {
                                    "flexColumns": [
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Track 1", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidTRK1" } } }] } } },
                                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist T" }] } } }
                                    ],
                                    "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/t1.jpg", "width": 120, "height": 120 }] } } }
                                  }
                                }]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Находки дня" }] } } },
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Daily Mix" }] },
                                      "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLmix1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } }
                                    }
                                  },
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": { "runs": [{ "text": "Wide Video" }] },
                                      "subtitle": { "runs": [{ "text": "Artist V" }, { "text": "•" }, { "text": "4:05" }] },
                                      "navigationEndpoint": { "watchEndpoint": { "videoId": "vidWIDE1" } },
                                      "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnailCrop": "MUSIC_THUMBNAIL_CROP_UNSPECIFIED", "thumbnail": { "thumbnails": [] } } }
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val home = YtmParse.homePage(Json.parseToJsonElement(raw))
        assertEquals(listOf("Видеоклипы для вас", "Трендовые треки", "Находки дня"), home.shelves.map { it.title })

        val videoShelf = home.shelves[0]
        assertEquals(YtmParse.ShelfLayoutHint.VIDEOS_16_9, videoShelf.layoutHint)
        val videos = videoShelf.items.filterIsInstance<Item.Video>().map { it.video }
        assertEquals(listOf("vidCLIP1", "vidCLIP2"), videos.map { it.videoId })
        assertEquals("https://lh3.googleusercontent.com/clip=w640-h360-l90-rj", videos[0].thumbnailUrl)
        assertEquals("3:42", videos[0].durationText)
        assertEquals("https://i.ytimg.com/vi/vidCLIP2/hqdefault.jpg", videos[1].thumbnailUrl)

        val trackShelf = home.shelves[1]
        assertEquals(YtmParse.ShelfLayoutHint.TRACKS_4ROW, trackShelf.layoutHint)
        assertNull(trackShelf.items.filterIsInstance<Item.Song>().single().track.album)

        val mixedShelf = home.shelves[2]
        assertEquals(YtmParse.ShelfLayoutHint.MIXED, mixedShelf.layoutHint)
        assertEquals(2, mixedShelf.items.size)
        assertTrue(mixedShelf.items[0] is Item.PlaylistItem)
        assertTrue(mixedShelf.items[1] is Item.Video)
    }

    @Test fun `searchVideos reads both OMV rows and 16_9 cards through unified RendererReader`() {
        val searchRaw = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "title": { "runs": [{ "text": "Видеоклипы" }] },
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Row Video", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidROW1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } } }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist R" }, { "text": "•" }, { "text": "4:12" }] } } }
                      ],
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/rv.jpg", "width": 320, "height": 180 }] } } }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val found = YtmParse.searchVideos(Json.parseToJsonElement(searchRaw))
        assertEquals(1, found.size)
        assertEquals("vidROW1", found[0].videoId)
        assertEquals("Row Video", found[0].title)
        assertEquals("Artist R", found[0].subtitle)
        assertEquals("4:12", found[0].durationText)
    }

    @Test fun `rows retain direct Track images without album metadata and bestCoverUrl falls back to ytimg`() {
        val song = YtmParse.rows(fixture("liked"))
            .filterIsInstance<Item.Song>()
            .map { it.track }[1]

        assertNull(song.album)
        assertTrue(song.images.isNotEmpty())
        assertTrue(song.bestCoverUrl().contains("=w600-h600-l90-rj") || song.bestCoverUrl().startsWith("https://"))

        val bareTrack = Track(
            uri = "ytmusic:track:dQw4w9WgXcQ",
            name = "Bare Track",
            durationMs = 120_000L,
            artists = emptyList(),
            album = null,
            images = emptyList(),
        )
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", bareTrack.bestCoverUrl())
    }

    @Test fun `searchAll parses 2026 itemSectionRenderer and musicCardShelfRenderer contents in single pass`() {
        val raw2026 = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "itemSectionRenderer": {
                                "contents": [
                                  {
                                    "musicCardShelfRenderer": {
                                      "header": { "musicCardShelfHeaderBasicRenderer": { "title": { "runs": [{ "text": "Лучший результат" }] } } },
                                      "title": { "runs": [{ "text": "Top Track 2026" }] },
                                      "subtitle": { "runs": [{ "text": "Песня" }, { "text": " • " }, { "text": "Artist Alpha" }, { "text": " • " }, { "text": "3:15" }] },
                                      "onTap": {
                                        "watchEndpoint": {
                                          "videoId": "vidTOP2026A",
                                          "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } }
                                        }
                                      },
                                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/top=w120-h120-l90-rj", "width": 120, "height": 120 }] } } },
                                      "contents": [
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "flexColumns": [
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Nested Clip", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidCARDCLIP1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } } }] } } },
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Видео" }, { "text": " • " }, { "text": "Artist Alpha" }, { "text": " • " }, { "text": "4:02" }] } } }
                                            ],
                                            "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/clip=w320-h180-l90-rj", "width": 320, "height": 180 }] } } }
                                          }
                                        },
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_nested2026" } },
                                            "flexColumns": [
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Nested Album" }] } } },
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Альбом" }, { "text": " • " }, { "text": "Artist Alpha" }, { "text": " • " }, { "text": "2026" }] } } }
                                            ],
                                            "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/nested-alb.jpg", "width": 226, "height": 226 }] } } }
                                          }
                                        }
                                      ]
                                    }
                                  },
                                  {
                                    "musicResponsiveListItemRenderer": {
                                      "flexColumns": [
                                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Direct Section Song" }] } } },
                                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Песня" }, { "text": " • " }, { "text": "Artist Beta" }, { "text": " • " }, { "text": "2:48" }] } } }
                                      ],
                                      "overlay": {
                                        "musicItemThumbnailOverlayRenderer": {
                                          "content": {
                                            "musicPlayButtonRenderer": {
                                              "playNavigationEndpoint": { "watchEndpoint": { "videoId": "vidDIRECT11" } }
                                            }
                                          }
                                        }
                                      },
                                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [] } } }
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "itemSectionRenderer": {
                                "contents": [
                                  {
                                    "musicShelfRenderer": {
                                      "title": { "runs": [{ "text": "Видеоклипы" }] },
                                      "contents": [
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "flexColumns": [
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Shelf Video", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidSHLFVID1" } } }] } } },
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist Gamma" }, { "text": " • " }, { "text": "3:30" }] } } }
                                            ],
                                            "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/sv.jpg", "width": 320, "height": 180 }] } } }
                                          }
                                        }
                                      ]
                                    }
                                  },
                                  {
                                    "musicShelfRenderer": {
                                      "title": { "runs": [{ "text": "Плейлисты" }] },
                                      "contents": [
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLlive2026" } },
                                            "flexColumns": [
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Night Mix 2026" }] } } },
                                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Curator" }, { "text": " • " }, { "text": "24 tracks" }] } } }
                                            ],
                                            "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/pl.jpg", "width": 226, "height": 226 }] } } }
                                          }
                                        }
                                      ]
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val page = YtmParse.searchAll(Json.parseToJsonElement(raw2026))
        val songs = page.items.filterIsInstance<Item.Song>().map { it.track }
        assertEquals(listOf("ytmusic:track:vidTOP2026A", "ytmusic:track:vidCARDCLIP1", "ytmusic:track:vidDIRECT11"), songs.map { it.uri })
        assertEquals("Artist Alpha", songs[0].artists.single().name)
        assertEquals(195_000L, songs[0].durationMs)
        assertEquals("Artist Beta", songs[2].artists.single().name)
        assertEquals("https://i.ytimg.com/vi/vidDIRECT11/hqdefault.jpg", songs[2].bestCoverUrl())

        val albums = page.items.filterIsInstance<Item.AlbumItem>().map { it.album }
        assertEquals(listOf("ytmusic:album:MPREb_nested2026"), albums.map { it.uri })
        assertEquals("2026", albums.single().releaseDate)

        val playlists = page.items.filterIsInstance<Item.PlaylistItem>().map { it.playlist }
        assertEquals(listOf("ytmusic:playlist:PLlive2026"), playlists.map { it.uri })
        assertEquals(24, playlists.single().trackCount)

        assertEquals(listOf("vidCARDCLIP1", "vidSHLFVID1"), page.videos.map { it.videoId })
        assertEquals(page.items, YtmParse.search(Json.parseToJsonElement(raw2026)))
        assertEquals(page.videos, YtmParse.searchVideos(Json.parseToJsonElement(raw2026)))
    }

    @Test fun `searchSuggestions extracts and deduplicates suggestions`() {
        val raw = """
            {
              "contents": [{
                "searchSuggestionsSectionRenderer": {
                  "contents": [
                    {
                      "historySuggestionRenderer": {
                        "suggestion": { "runs": [{ "text": "daft punk" }] },
                        "navigationEndpoint": { "searchEndpoint": { "query": "daft punk" } }
                      }
                    },
                    {
                      "searchSuggestionRenderer": {
                        "suggestion": { "runs": [{ "text": "Daft " }, { "text": "Punk" }] },
                        "navigationEndpoint": { "searchEndpoint": { "query": "Daft Punk" } }
                      }
                    },
                    {
                      "searchSuggestionRenderer": {
                        "suggestion": { "runs": [{ "text": "daft punk random access memories" }] },
                        "navigationEndpoint": { "searchEndpoint": { "query": "daft punk random access memories" } }
                      }
                    }
                  ]
                }
              }]
            }
        """.trimIndent()
        assertEquals(
            listOf("daft punk", "daft punk random access memories"),
            YtmParse.searchSuggestions(Json.parseToJsonElement(raw)),
        )
    }

    @Test fun `resolveYtmCoverUri upscales low-res Google thumbnails and falls back by 11-char videoId`() {
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w600-h600-l90-rj",
            resolveYtmCoverUri("//lh3.googleusercontent.com/abc=w60-h60-l90-rj", "ytmusic:track:dQw4w9WgXcQ"),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/wide=w640-h360-l90-rj",
            resolveYtmCoverUri("https://lh3.googleusercontent.com/wide=w320-h180-l90-rj", null),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/hi=w1200-h1200-l90-rj",
            resolveYtmCoverUri("https://lh3.googleusercontent.com/hi=w1200-h1200-l90-rj", null),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            resolveYtmCoverUri("", "ytmusic:track:dQw4w9WgXcQ|extra"),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            resolveYtmCoverUri(null, "ytm:dQw4w9WgXcQ"),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            resolveYtmCoverUri("", "ytmusic://track/dQw4w9WgXcQ?title=Test"),
        )
        assertEquals("", resolveYtmCoverUri("", "spotify:track:4uLU6hMCjMI75M1A2tKUQC"))
    }

    @Test fun `upgradeThumbnailUrl and images clean ytimg sqp params and update Image dimensions`() {
        val cleaned = YtmParse.upgradeThumbnailUrl(
            "https://i.ytimg.com/vi/u15tEo0wsQI/sddefault.jpg?sqp=-oaymwEWCJADEOEBIAQqCghqEJQEGHgg6AJIWg&rs=AMzJL3abc",
            isWide = true,
        )
        assertEquals("https://i.ytimg.com/vi/u15tEo0wsQI/sddefault.jpg", cleaned)
        assertEquals(
            "https://i.ytimg.com/vi/u15tEo0wsQI/hqdefault.jpg",
            resolveYtmCoverUri("https://i.ytimg.com/vi/u15tEo0wsQI/hqdefault.jpg?sqp=123&rs=456", null),
        )
        assertEquals(
            "https://yt3.googleusercontent.com/artist1=w600-h600-l90-rj",
            YtmParse.upgradeThumbnailUrl("https://yt3.googleusercontent.com/artist1=s120-c-k-c0x00ffffff-no-rj"),
        )
        assertEquals(
            "https://yt3.googleusercontent.com/artist1=w600-h600-l90-rj",
            resolveYtmCoverUri("https://yt3.googleusercontent.com/artist1=s60-c-k-c0x00ffffff-no-rj", null),
        )

        val thumbJson = """
            {
              "thumbnail": {
                "thumbnails": [
                  { "url": "https://lh3.googleusercontent.com/cov=w60-h60-l90-rj", "width": 60, "height": 60 },
                  { "url": "https://lh3.googleusercontent.com/cov=w120-h120-l90-rj", "width": 120, "height": 120 }
                ]
              }
            }
        """.trimIndent()
        val parsedImgs = YtmParse.images(Json.parseToJsonElement(thumbJson) as JsonObject)
        assertEquals(600, parsedImgs.first().width)
        assertEquals(600, parsedImgs.first().height)
        assertEquals("https://lh3.googleusercontent.com/cov=w600-h600-l90-rj", parsedImgs.first().url)

        val wideJson = """
            {
              "thumbnail": {
                "thumbnails": [
                  { "url": "https://lh3.googleusercontent.com/vid=w320-h180-l90-rj", "width": 320, "height": 180 },
                  { "url": "https://i.ytimg.com/vi/u15tEo0wsQI/sddefault.jpg?sqp=-oaymwEW&rs=AMz", "width": 320, "height": 180 }
                ]
              }
            }
        """.trimIndent()
        val wideImgs = YtmParse.images(Json.parseToJsonElement(wideJson) as JsonObject)
        assertTrue(wideImgs.any { it.url == "https://lh3.googleusercontent.com/vid=w640-h360-l90-rj" && it.width == 640 && it.height == 360 })
        assertTrue(wideImgs.any { it.url == "https://i.ytimg.com/vi/u15tEo0wsQI/sddefault.jpg" && it.width == 640 && it.height == 480 })
    }

    @Test fun `readRow and searchAll keep official songs and clips that have auxiliary browseEndpoints in runs`() {
        val raw = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "itemSectionRenderer": {
                                "contents": [
                                  {
                                    "musicCardShelfRenderer": {
                                      "title": {
                                        "runs": [
                                          {
                                            "text": "Phantom Liberty",
                                            "navigationEndpoint": {
                                              "watchEndpoint": {
                                                "videoId": "u15tEo0wsQI",
                                                "watchEndpointMusicSupportedConfigs": {
                                                  "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" }
                                                }
                                              }
                                            }
                                          },
                                          {
                                            "text": " (Cyberpunk 2077)",
                                            "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_cyber2077" } }
                                          }
                                        ]
                                      },
                                      "subtitle": {
                                        "runs": [
                                          { "text": "Видео" },
                                          { "text": " • " },
                                          { "text": "Dawid Podsiadło" },
                                          { "text": " • " },
                                          { "text": "3:55" }
                                        ]
                                      },
                                      "thumbnail": {
                                        "musicThumbnailRenderer": {
                                          "thumbnail": {
                                            "thumbnails": [
                                              { "url": "https://i.ytimg.com/vi/u15tEo0wsQI/sddefault.jpg?sqp=123&rs=456", "width": 320, "height": 180 }
                                            ]
                                          }
                                        }
                                      }
                                    }
                                  },
                                  {
                                    "musicShelfRenderer": {
                                      "title": { "runs": [{ "text": "Треки" }] },
                                      "contents": [
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "flexColumns": [
                                              {
                                                "musicResponsiveListItemFlexColumnRenderer": {
                                                  "text": {
                                                    "runs": [
                                                      {
                                                        "text": "Phantom Liberty",
                                                        "navigationEndpoint": {
                                                          "watchEndpoint": {
                                                            "videoId": "vidPhantom1",
                                                            "watchEndpointMusicSupportedConfigs": {
                                                              "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                                            }
                                                          }
                                                        }
                                                      },
                                                      {
                                                        "text": " — Soundtrack",
                                                        "navigationEndpoint": {
                                                          "browseEndpoint": {
                                                            "browseId": "MPREb_phantom1",
                                                            "browseEndpointContextSupportedConfigs": {
                                                              "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" }
                                                            }
                                                          }
                                                        }
                                                      }
                                                    ]
                                                  }
                                                }
                                              },
                                              {
                                                "musicResponsiveListItemFlexColumnRenderer": {
                                                  "text": {
                                                    "runs": [
                                                      {
                                                        "text": "Dawid Podsiadło",
                                                        "navigationEndpoint": {
                                                          "browseEndpoint": {
                                                            "browseId": "UCdawid0001",
                                                            "browseEndpointContextSupportedConfigs": {
                                                              "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                                            }
                                                          }
                                                        }
                                                      },
                                                      { "text": " • " },
                                                      { "text": "3:55" }
                                                    ]
                                                  }
                                                }
                                              }
                                            ],
                                            "thumbnail": {
                                              "musicThumbnailRenderer": {
                                                "thumbnail": {
                                                  "thumbnails": [
                                                    { "url": "https://lh3.googleusercontent.com/pl=w120-h120-l90-rj", "width": 120, "height": 120 }
                                                  ]
                                                }
                                              }
                                            }
                                          }
                                        }
                                      ]
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val page = YtmParse.searchAll(Json.parseToJsonElement(raw))
        val songUris = page.items.filterIsInstance<Item.Song>().map { it.track.uri }
        assertTrue("ytmusic:track:u15tEo0wsQI" in songUris)
        assertTrue("ytmusic:track:vidPhantom1" in songUris)
        assertEquals(listOf("u15tEo0wsQI"), page.videos.map { it.videoId })
        assertEquals("https://i.ytimg.com/vi/u15tEo0wsQI/sddefault.jpg", page.videos.single().thumbnailUrl)
        val songTrack = page.items.filterIsInstance<Item.Song>().first { it.track.uri == "ytmusic:track:vidPhantom1" }.track
        assertEquals("https://lh3.googleusercontent.com/pl=w600-h600-l90-rj", songTrack.bestCoverUrl())

        // assumeVideo = true (VIDEOS tab filter even without shelf title) captures all clips
        val untitledVideoRow = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Clip Untyped", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidUNTYPED1" } } }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Dawid Podsiadło" }] } } }
                      ],
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/vidUNTYPED1/hqdefault.jpg?sqp=1&rs=2", "width": 120, "height": 90 }] } } }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val videosPage = YtmParse.searchAll(Json.parseToJsonElement(untitledVideoRow), assumeVideo = true)
        assertEquals(listOf("vidUNTYPED1"), videosPage.videos.map { it.videoId })
        assertEquals("https://i.ytimg.com/vi/vidUNTYPED1/hqdefault.jpg", videosPage.videos.single().thumbnailUrl)
    }

    @Test fun `Daily Discoveries shelf keeps 9 square aspectRatio songs as Item_Song even with MUSIC_THUMBNAIL_CROP_UNSPECIFIED`() {
        val songItems = (1..9).joinToString(",") { i ->
            """
            {
              "musicTwoRowItemRenderer": {
                "aspectRatio": "MUSIC_TWO_ROW_ITEM_THUMBNAIL_ASPECT_RATIO_SQUARE",
                "title": { "runs": [{ "text": "Square Song $i", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidSQ$i", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } } }] },
                "subtitle": { "runs": [{ "text": "Artist $i" }] },
                "navigationEndpoint": { "watchEndpoint": { "videoId": "vidSQ$i" } },
                "thumbnailRenderer": {
                  "musicThumbnailRenderer": {
                    "thumbnailCrop": "MUSIC_THUMBNAIL_CROP_UNSPECIFIED",
                    "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/sq$i=w226-h226-l90-rj", "width": 226, "height": 226 }] }
                  }
                }
              }
            }
            """.trimIndent()
        }
        val rawHome = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Находки дня" }] } } },
                              "contents": [
                                $songItems,
                                {
                                  "musicTwoRowItemRenderer": {
                                    "aspectRatio": "MUSIC_TWO_ROW_ITEM_THUMBNAIL_ASPECT_RATIO_SQUARE",
                                    "title": { "runs": [{ "text": "Рекомендации для вас" }] },
                                    "subtitle": { "runs": [{ "text": "YouTube Music" }] },
                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "VLRDTMAK5uy_nGQKSMIkpr4o9VI_2i56pkGliD6FQRo50", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } },
                                    "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnailCrop": "MUSIC_THUMBNAIL_CROP_UNSPECIFIED", "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/disc=w226-h226-l90-rj", "width": 226, "height": 226 }] } } }
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val home = YtmParse.homePage(Json.parseToJsonElement(rawHome))
        val picks = home.shelves.single { it.title == "Находки дня" }
        val songs = picks.items.filterIsInstance<Item.Song>().map { it.track }
        val playlists = picks.items.filterIsInstance<Item.PlaylistItem>().map { it.playlist }
        val videos = picks.items.filterIsInstance<Item.Video>()

        assertEquals(9, songs.size)
        assertTrue(videos.isEmpty())
        assertEquals(listOf("Рекомендации для вас"), playlists.map { it.name })
        assertEquals("Artist 1", songs.first().artists.single().name)
        assertEquals("https://lh3.googleusercontent.com/sq1=w600-h600-l90-rj", songs.first().bestCoverUrl())
    }

    @Test fun `explorePage incorporates newReleasesAnswer albums and sections`() {
        val exploreRaw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicCarouselShelfRenderer": {
                        "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Тренды" }] } } },
                        "contents": [{
                          "musicTwoRowItemRenderer": {
                            "title": { "runs": [{ "text": "Trending Mix" }] },
                            "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLtrend1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } }
                          }
                        }]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val newReleasesRaw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicCarouselShelfRenderer": {
                        "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Новые альбомы и синглы" }] } } },
                        "contents": [{
                          "musicTwoRowItemRenderer": {
                            "title": { "runs": [{ "text": "Fresh Album" }] },
                            "subtitle": { "runs": [{ "text": "Album" }, { "text": "•" }, { "text": "2026" }] },
                            "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_fresh1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } }
                          }
                        }]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()

        val page = YtmParse.explorePage(
            exploreAnswer = Json.parseToJsonElement(exploreRaw),
            newReleasesAnswer = Json.parseToJsonElement(newReleasesRaw),
        )
        assertEquals(listOf("ytmusic:album:MPREb_fresh1"), page.newReleases.map { it.uri })
        assertEquals(listOf("Тренды", "Новые альбомы и синглы"), page.sections.map { it.title })
    }

    @Test fun `explorePage charts extracts tracks from video cards when direct song rows are absent`() {
        val exploreRaw = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[]}}}}]}}}"""
        val chartsWithVideos = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicCarouselShelfRenderer": {
                        "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Клипы в тренде" }] } } },
                        "contents": [{
                          "musicTwoRowItemRenderer": {
                            "title": { "runs": [{ "text": "Phantom Liberty" }] },
                            "subtitle": { "runs": [{ "text": "Dawid Podsiadło" }, { "text": "•" }, { "text": "3:55" }] },
                            "navigationEndpoint": { "watchEndpoint": { "videoId": "u15tEo0wsQI", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
                            "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/u15tEo0wsQI/hqdefault.jpg", "width": 480, "height": 360 }] } } }
                          }
                        }]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val page = YtmParse.explorePage(
            exploreAnswer = Json.parseToJsonElement(exploreRaw),
            chartsAnswer = Json.parseToJsonElement(chartsWithVideos),
        )
        assertEquals(listOf("ytmusic:track:u15tEo0wsQI"), page.charts.map { it.uri })
        assertEquals("Dawid Podsiadło", page.charts.single().artists.single().name)
    }

    @Test fun `searchAll tracks topResultKeys from card shelf only and mergeSearchPages ranks Top Result first ahead of covers and live performances`() {
        val heraldRaw = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicCardShelfRenderer": {
                        "title": {
                          "runs": [{
                            "text": "Herald of Darkness (feat. Mr. Door и Alan Wake)",
                            "navigationEndpoint": {
                              "watchEndpoint": {
                                "videoId": "vidHeraldTop",
                                "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } }
                              }
                            }
                          }]
                        },
                        "subtitle": { "runs": [{ "text": "Old Gods of Asgard" }, { "text": " • " }, { "text": "13:48" }] },
                        "contents": [
                          {
                            "musicResponsiveListItemRenderer": {
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Herald of Darkness (Musical Performance)", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidTgaPerf" } } }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "thegameawards" }] } } }
                              ]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Herald of Darkness", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidGameSpot" } } }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "GameSpot" }] } } }
                              ]
                            }
                          },
                          {
                            "musicResponsiveListItemRenderer": {
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Herald of Darkness (Cover)", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidLittleV" } } }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Little V." }] } } }
                              ]
                            }
                          }
                        ]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()

        val parsed = YtmParse.searchAll(Json.parseToJsonElement(heraldRaw))
        assertEquals(setOf("ytmusic:track:vidHeraldTop"), parsed.topResultKeys)
        assertEquals(setOf("vidHeraldTop"), parsed.topResultVideoIds)

        // Put GameSpot exact-title item first in secondary to ensure Top Result still wins #1
        val reorderedSecondary = YtmParse.YtmSearchPage(
            items = listOf(
                parsed.items.first { (it as Item.Song).track.uri.endsWith("vidGameSpot") },
                parsed.items.first { (it as Item.Song).track.uri.endsWith("vidTgaPerf") },
                parsed.items.first { (it as Item.Song).track.uri.endsWith("vidLittleV") },
                parsed.items.first { (it as Item.Song).track.uri.endsWith("vidHeraldTop") },
            ),
            topResultKeys = parsed.topResultKeys,
            topResultVideoIds = parsed.topResultVideoIds,
        )
        val merged = YtmParse.mergeSearchPages(
            query = "Herald of Darkness",
            primary = reorderedSecondary,
            secondary = YtmParse.YtmSearchPage(),
        )
        assertEquals(
            listOf(
                "ytmusic:track:vidHeraldTop",
                "ytmusic:track:vidGameSpot",
                "ytmusic:track:vidTgaPerf",
                "ytmusic:track:vidLittleV",
            ),
            merged.items.map { (it as Item.Song).track.uri },
        )
    }

    @Test fun `mergeSearchPages ranks Official Music Video ahead of AMV, french ver, sub espanol, piano, acapella, and covers`() {
        val page = YtmParse.YtmSearchPage(
            items = listOf(
                Item.Song(Track("ytmusic:track:vAmv", "Phantom Liberty (Piksly AMV)", 200_000, listOf(ArtistRef("", "Piksly")), null)),
                Item.Song(Track("ytmusic:track:vFrench", "Phantom Liberty (French ver.)", 200_000, listOf(ArtistRef("", "Pernelle")), null)),
                Item.Song(Track("ytmusic:track:vSub", "Phantom Liberty (Sub. Español)", 200_000, listOf(ArtistRef("", "Sub")), null)),
                Item.Song(Track("ytmusic:track:vPiano", "Phantom Liberty (Piano Version)", 200_000, listOf(ArtistRef("", "Pianist")), null)),
                Item.Song(Track("ytmusic:track:vAcapella", "Phantom Liberty (Acapella)", 200_000, listOf(ArtistRef("", "Singer")), null)),
                Item.Song(Track("ytmusic:track:vRuins", "Herald of Darkness (but Alan ruins it)", 200_000, listOf(ArtistRef("", "Meme")), null)),
                Item.Song(Track("ytmusic:track:vOfficial", "Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)", 235_000, listOf(ArtistRef("", "Dawid Podsiadło")), null)),
            ),
            videos = listOf(
                YtmParse.YtmVideoCard("vAmv", "Phantom Liberty (Piksly AMV)", "Piksly", ""),
                YtmParse.YtmVideoCard("vFrench", "Phantom Liberty (French ver.)", "Pernelle", ""),
                YtmParse.YtmVideoCard("vLive", "Phantom Liberty (Live Performance)", "Live", ""),
                YtmParse.YtmVideoCard("vCoverRu", "Phantom Liberty (Кавер)", "Cover", ""),
                YtmParse.YtmVideoCard("vOfficial", "Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)", "Cyberpunk 2077", ""),
            ),
        )

        val merged = YtmParse.mergeSearchPages("Phantom Liberty", page, YtmParse.YtmSearchPage())
        assertEquals("ytmusic:track:vOfficial", (merged.items.first() as Item.Song).track.uri)
        assertEquals("vOfficial", merged.videos.first().videoId)

        // Ensure words containing "cover" as substring (e.g., "Discover") are NOT penalized as covers
        val discoverPage = YtmParse.YtmSearchPage(
            items = listOf(
                Item.Song(Track("ytmusic:track:vCov", "Discover (Acoustic Cover)", 180_000, listOf(ArtistRef("", "Cover")), null)),
                Item.Song(Track("ytmusic:track:vOrig", "Discover", 180_000, listOf(ArtistRef("", "Artist")), null)),
            ),
        )
        val mergedDiscover = YtmParse.mergeSearchPages("Discover", discoverPage, YtmParse.YtmSearchPage())
        assertEquals(listOf("ytmusic:track:vOrig", "ytmusic:track:vCov"), mergedDiscover.items.map { (it as Item.Song).track.uri })
    }

    @Test fun `mergeSearchPages ranks Official Cyberpunk 2077 Music Video #1 ahead of unofficial exact title matches without Top Card`() {
        val page = YtmParse.YtmSearchPage(
            items = listOf(
                Item.Song(Track("ytmusic:track:vBiz", "Phantom Liberty", 180_000, listOf(ArtistRef("", "Biz")), null)),
                Item.Song(Track("ytmusic:track:vNightmare", "Phantom Liberty", 190_000, listOf(ArtistRef("", "Russian Nightmare")), null)),
                Item.Song(
                    Track(
                        "ytmusic:track:vOfficial",
                        "Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)",
                        235_000,
                        listOf(ArtistRef("", "Dawid Podsiadło")),
                        null,
                    ),
                ),
            ),
            videos = listOf(
                YtmParse.YtmVideoCard("vBiz", "Phantom Liberty", "Biz", ""),
                YtmParse.YtmVideoCard("vNightmare", "Phantom Liberty", "Russian Nightmare", ""),
                YtmParse.YtmVideoCard(
                    "vOfficial",
                    "Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)",
                    "Dawid Podsiadło • 3:55",
                    "",
                ),
            ),
        )

        val merged = YtmParse.mergeSearchPages("Phantom Liberty", page, YtmParse.YtmSearchPage())
        assertEquals(
            listOf("ytmusic:track:vOfficial", "ytmusic:track:vBiz", "ytmusic:track:vNightmare"),
            merged.items.map { (it as Item.Song).track.uri },
        )
        assertEquals(listOf("vOfficial", "vBiz", "vNightmare"), merged.videos.map { it.videoId })

        assertEquals(
            "phantom liberty",
            YtmParse.extractCoreTitle("dawid podsiadło, p.t. adamczyk — phantom liberty (official cyberpunk 2077 music video)"),
        )
        assertEquals(
            "phantom liberty",
            YtmParse.extractCoreTitle("dawid podsiadło - phantom liberty (from cyberpunk 2077) [official music video]"),
        )
        assertEquals(
            "phantom liberty",
            YtmParse.extractCoreTitle("dawid podsiadło — phantom liberty official cyberpunk 2077 music video"),
        )
        assertEquals(
            "herald of darkness",
            YtmParse.extractCoreTitle("herald of darkness (feat. mr. door и alan wake)"),
        )
    }

    @Test fun `countOf and likedCount parse Russian track forms and non-breaking spaces`() {
        assertEquals(1, YtmParse.countOf("1 трек"))
        assertEquals(2, YtmParse.countOf("2 трека"))
        assertEquals(5, YtmParse.countOf("5 треков"))
        assertEquals(152, YtmParse.countOf("152 трека"))
        assertEquals(100, YtmParse.countOf("100 ТРЕКОВ"))
        assertEquals(21, YtmParse.countOf("21 композиция"))
        assertEquals(22, YtmParse.countOf("22 композиции"))
        assertEquals(340, YtmParse.countOf("340 композиций"))
        assertEquals(1, YtmParse.countOf("1 песня"))
        assertEquals(3, YtmParse.countOf("3 песни"))
        assertEquals(10, YtmParse.countOf("10 песен"))
        assertEquals(1234, YtmParse.countOf("1\u00A0234\u00A0трека"))
        assertEquals(2500, YtmParse.countOf("2\u202F500 композиций"))
        assertEquals(42, YtmParse.countOf("42 songs"))
        assertEquals(1234, YtmParse.countOf("1,234 tracks"))
        assertNull(YtmParse.countOf("2024"))
        assertNull(YtmParse.countOf("3:45"))
        assertNull(YtmParse.countOf("Track 1"))
        assertNull(YtmParse.countOf("1 трекер"))

        val vllmRu = Json.parseToJsonElement(
            """
            {
              "header": {
                "musicDetailHeaderRenderer": {
                  "title": { "runs": [{ "text": "Понравившаяся музыка" }] },
                  "secondSubtitle": { "runs": [{ "text": "1\u00A0234 трека" }, { "text": "•" }, { "text": "50 ч" }] }
                }
              },
              "contents": {
                "musicPlaylistShelfRenderer": {
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song 1", "navigationEndpoint": { "watchEndpoint": { "videoId": "vid1" } } }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist 1" }] } } }
                      ]
                    }
                  }]
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(1234, YtmParse.likedCount(vllmRu))
    }

    @Test fun `images and bestFullPoster prefer uncropped unletterboxed variants across aspect ratios`() {
        val mixedJson = """
            {
              "thumbnail": {
                "thumbnails": [
                  { "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg", "width": 640, "height": 480 },
                  { "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", "width": 480, "height": 360 },
                  { "url": "https://lh3.googleusercontent.com/clean169=w640-h360-l90-rj", "width": 640, "height": 360 },
                  { "url": "https://canvaz.scdn.co/upload/video.mp4", "width": 1080, "height": 1920 }
                ]
              }
            }
        """.trimIndent()
        val parsed = YtmParse.images(Json.parseToJsonElement(mixedJson) as JsonObject)
        assertEquals(
            "https://lh3.googleusercontent.com/clean169=w640-h360-l90-rj",
            parsed.first().url,
        )
        assertEquals(
            "https://lh3.googleusercontent.com/clean169=w640-h360-l90-rj",
            app.myspoti.api.resolveYtmFullPoster(parsed, null, "ytmusic:track:dQw4w9WgXcQ").primaryUrl,
        )

        // Preserve original aspect ratios for 1:1, 4:3, 16:9, 9:16
        val sq = app.myspoti.api.resolveYtmFullPoster(listOf(app.myspoti.api.Image("https://lh3.googleusercontent.com/sq=w600-h600-l90-rj", 600, 600)), null, null)
        assertEquals(1f, sq.aspectRatio!!, 0.01f)
        val r43 = app.myspoti.api.resolveYtmFullPoster(listOf(app.myspoti.api.Image("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", 480, 360)), null, "ytmusic:track:dQw4w9WgXcQ")
        assertEquals(4f / 3f, r43.aspectRatio!!, 0.01f)
        assertTrue(r43.hasNoBetterVariant)
        val r169 = app.myspoti.api.resolveYtmFullPoster(listOf(app.myspoti.api.Image("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", 1280, 720)), null, "ytmusic:track:dQw4w9WgXcQ")
        assertEquals(16f / 9f, r169.aspectRatio!!, 0.01f)
        assertFalse(r169.hasNoBetterVariant)
        val r916 = app.myspoti.api.resolveYtmFullPoster(listOf(app.myspoti.api.Image("https://lh3.googleusercontent.com/tall=w720-h1280-l90-rj", 720, 1280)), null, null)
        assertEquals(9f / 16f, r916.aspectRatio!!, 0.01f)
    }

    @Test fun `YtmParse populates YtmPosterCatalog and flows real candidates to resolveYtmFullPoster`() {
        app.myspoti.api.YtmPosterCatalog.clear()
        val videoId = "dQw4w9WgXcQ"
        val rowJson = Json.parseToJsonElement(
            """
            {
              "musicResponsiveListItemRenderer": {
                "flexColumns": [
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "DEMON'S SHOT", "navigationEndpoint": { "watchEndpoint": { "videoId": "$videoId" } } }] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
                ],
                "thumbnail": {
                  "musicThumbnailRenderer": {
                    "thumbnail": {
                      "thumbnails": [
                        { "url": "https://i.ytimg.com/vi/$videoId/hqdefault.jpg", "width": 480, "height": 360 },
                        { "url": "https://lh3.googleusercontent.com/clean-full=w640-h360-l90-rj", "width": 640, "height": 360 }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val parsed = YtmParse.row(rowJson["musicResponsiveListItemRenderer"] as JsonObject)
        assertTrue(parsed is Item.Song)

        // Parsing a later legacy-only row for the same videoId must NOT overwrite or drop the non-legacy variant.
        val legacyOnlyJson = Json.parseToJsonElement(
            """
            {
              "musicResponsiveListItemRenderer": {
                "flexColumns": [
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "DEMON'S SHOT", "navigationEndpoint": { "watchEndpoint": { "videoId": "$videoId" } } }] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
                ],
                "thumbnail": {
                  "musicThumbnailRenderer": {
                    "thumbnail": {
                      "thumbnails": [
                        { "url": "https://i.ytimg.com/vi/$videoId/sddefault.jpg", "width": 640, "height": 480 }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        YtmParse.row(legacyOnlyJson["musicResponsiveListItemRenderer"] as JsonObject)

        val candidates = app.myspoti.api.YtmPosterCatalog.candidatesFor("ytmusic:track:$videoId")
        assertEquals(3, candidates.size)
        val poster = app.myspoti.api.resolveYtmFullPoster(
            candidates = candidates,
            fallbackCoverUri = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            uriOrUrl = "ytmusic:track:$videoId",
        )
        assertEquals("https://lh3.googleusercontent.com/clean-full=w640-h360-l90-rj", poster.primaryUrl)
        assertFalse(poster.isLegacyLetterboxed)
        assertFalse(poster.hasNoBetterVariant)
        assertTrue(
            poster.fallbackUrl.isNotBlank() && poster.fallbackUrl != poster.primaryUrl,
            "Expected distinct real fallbackUrl, got '${poster.fallbackUrl}'",
        )
        assertEquals("https://i.ytimg.com/vi/$videoId/sddefault.jpg", poster.fallbackUrl)
    }

    @Test fun `YtmParse populates YtmPosterCatalog for video cards and samples`() {
        app.myspoti.api.YtmPosterCatalog.clear()
        val sampleVid = "AbCdEf12345"
        val sampleJson = Json.parseToJsonElement(
            """
            {
              "contents": [{
                "musicImmersiveItemRenderer": {
                  "videoId": "$sampleVid",
                  "title": { "runs": [{ "text": "Sample Song" }] },
                  "subtitle": { "runs": [{ "text": "Sample Artist" }] },
                  "thumbnail": {
                    "thumbnails": [
                      { "url": "https://i.ytimg.com/vi/$sampleVid/maxresdefault.jpg", "width": 1280, "height": 720 },
                      { "url": "https://i.ytimg.com/vi/$sampleVid/hqdefault.jpg", "width": 480, "height": 360 }
                    ]
                  }
                }
              }]
            }
            """.trimIndent(),
        )
        val page = YtmParse.samplesPage(sampleJson)
        assertEquals(1, page.items.size)
        val resolved = app.myspoti.api.resolveYtmFullPoster(
            candidates = app.myspoti.api.YtmPosterCatalog.candidatesFor("ytmusic:track:$sampleVid"),
            fallbackCoverUri = null,
            uriOrUrl = "ytmusic:track:$sampleVid",
        )
        assertEquals("https://i.ytimg.com/vi/$sampleVid/maxresdefault.jpg", resolved.primaryUrl)
        assertEquals("https://i.ytimg.com/vi/$sampleVid/hqdefault.jpg", resolved.fallbackUrl)
    }

    @Test fun `YtmPosterCatalog enforces LRU bound of 512 and thread safety`() {
        app.myspoti.api.YtmPosterCatalog.clear()
        fun vid(i: Int): String = "vid%08d".format(i)
        for (i in 0 until 512) {
            app.myspoti.api.YtmPosterCatalog.record(
                vid(i),
                listOf(app.myspoti.api.Image("https://i.ytimg.com/vi/${vid(i)}/maxresdefault.jpg", 1280, 720)),
            )
        }
        assertEquals(512, app.myspoti.api.YtmPosterCatalog.size())
        // Touch vid(0) so vid(1) becomes least-recently-used.
        assertEquals(1, app.myspoti.api.YtmPosterCatalog.candidatesFor(vid(0)).size)
        app.myspoti.api.YtmPosterCatalog.record(
            vid(512),
            listOf(app.myspoti.api.Image("https://i.ytimg.com/vi/${vid(512)}/maxresdefault.jpg", 1280, 720)),
        )
        assertEquals(512, app.myspoti.api.YtmPosterCatalog.size())
        assertEquals(1, app.myspoti.api.YtmPosterCatalog.candidatesFor(vid(0)).size)
        assertTrue(app.myspoti.api.YtmPosterCatalog.candidatesFor(vid(1)).isEmpty())
        assertEquals(1, app.myspoti.api.YtmPosterCatalog.candidatesFor(vid(512)).size)

        // Concurrent readers/writers never throw and stay bounded.
        app.myspoti.api.YtmPosterCatalog.clear()
        val threads = (0 until 8).map { t ->
            Thread {
                for (k in 0 until 150) {
                    val id = vid((t * 1000 + k) % 700)
                    app.myspoti.api.YtmPosterCatalog.record(
                        id,
                        listOf(app.myspoti.api.Image("https://i.ytimg.com/vi/$id/hqdefault.jpg", 480, 360)),
                    )
                    app.myspoti.api.YtmPosterCatalog.candidatesFor(id)
                }
            }
        }
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        assertTrue(app.myspoti.api.YtmPosterCatalog.size() <= app.myspoti.api.YtmPosterCatalog.MAX_ENTRIES)
    }

    @Test fun `samplesPage parses explicit clip bounds from watch, reel and card with overflow guard`() {
        val raw = """
            {
              "contents": [
                {
                  "musicImmersiveItemRenderer": {
                    "title": { "runs": [{ "text": "Watch Bound" }] },
                    "subtitle": { "runs": [{ "text": "Artist W" }] },
                    "navigationEndpoint": { "watchEndpoint": { "videoId": "vidBndW", "startTimeSeconds": "12.5", "endTimeSeconds": 20 } }
                  }
                },
                {
                  "musicImmersiveItemRenderer": {
                    "title": { "runs": [{ "text": "Reel Bound" }] },
                    "subtitle": { "runs": [{ "text": "Artist R" }] },
                    "onTap": { "innertubeCommand": { "reelWatchEndpoint": { "videoId": "vidBndR", "startTimeMs": "1500", "endTimeMs": 2500 } } }
                  }
                },
                {
                  "musicImmersiveItemRenderer": {
                    "videoId": "vidBndC",
                    "title": { "runs": [{ "text": "Card Bound" }] },
                    "subtitle": { "runs": [{ "text": "Artist C" }] },
                    "startTimeSeconds": 0,
                    "endTimeMs": "999999999999999999999999"
                  }
                },
                {
                  "musicImmersiveItemRenderer": {
                    "videoId": "vidBndO",
                    "title": { "runs": [{ "text": "Overflow Bound" }] },
                    "subtitle": { "runs": [{ "text": "Artist O" }] },
                    "startTimeMs": "9223372036854775808",
                    "endTimeSeconds": 1e30
                  }
                }
              ]
            }
        """.trimIndent()
        val page = YtmParse.samplesPage(Json.parseToJsonElement(raw))
        val byId = page.items.associateBy { it.videoId }
        assertEquals(12_500L, byId.getValue("vidBndW").startTimeMs)
        assertEquals(20_000L, byId.getValue("vidBndW").endTimeMs)
        assertEquals(1_500L, byId.getValue("vidBndR").startTimeMs)
        assertEquals(2_500L, byId.getValue("vidBndR").endTimeMs)
        assertEquals(0L, byId.getValue("vidBndC").startTimeMs)
        assertNull(byId.getValue("vidBndC").endTimeMs)
        assertNull(byId.getValue("vidBndO").startTimeMs)
        assertNull(byId.getValue("vidBndO").endTimeMs)
    }
}
