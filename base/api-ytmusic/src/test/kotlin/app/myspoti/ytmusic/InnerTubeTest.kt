package app.myspoti.ytmusic

import app.myspoti.api.account.SignedOut
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The web app's API on a recorded session: requests checked, answers from fixtures, nothing goes out. */
class InnerTubeTest {
    private val cookie = "PREF=x; SAPISID=sapisid-test; SID=sid-test"

    /** Answers each request from [answer] (by endpoint and body) and keeps it. */
    private class Recorded(private val answer: (Request, String) -> String) : Interceptor {
        val requests = java.util.Collections.synchronizedList(ArrayList<Pair<Request, String>>())
        override fun intercept(chain: Interceptor.Chain): Response {
            val r = chain.request()
            val body = Buffer().also { r.body!!.writeTo(it) }.readUtf8()
            requests += r to body
            return Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(answer(r, body).toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun fixtureText(name: String) = InnerTubeTest::class.java.getResourceAsStream("/fixtures/$name.json")!!.bufferedReader().readText()

    private fun api(rec: Recorded, cookies: String? = cookie) =
        InnerTube(OkHttpClient.Builder().addInterceptor(rec).build(), cookies = { cookies }, clientVersion = { "1.2.3" }, nowSeconds = { 1_700_000_000 })

    @Test fun `the auth header is the web app's SAPISIDHASH`() {
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", Ytm.authorization("sapisid-test", 1_700_000_000))
        assertEquals("sapisid-test", Ytm.sapisid(cookie))
        assertEquals("b", Ytm.sapisid("__Secure-3PAPISID=b"))
        assertFalse(Ytm.signedIn("PREF=x; VISITOR_INFO1_LIVE=y"))
        assertTrue(Ytm.isVideoId("vidAAAAAAA1"))
        assertFalse(Ytm.isVideoId("spotify:track:4uLU6hMCjMI75M1A2tKUQC"))
        assertTrue(Ytm.signInDone("https://music.youtube.com/"))
        assertFalse(Ytm.signInDone("https://accounts.google.com/ServiceLogin?continue=https://music.youtube.com/"))
    }

    @Test fun `a browse carries the session, the auth header and the client, no API key`() = runTest {
        val rec = Recorded { _, _ -> fixtureText("liked") }
        api(rec).browse("VLLM")
        val (r, body) = rec.requests.single()
        assertEquals("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", r.url.toString())
        assertNull(r.url.queryParameter("key"))
        assertEquals(cookie, r.header("Cookie"))
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", r.header("Authorization"))
        assertEquals("https://music.youtube.com", r.header("X-Origin"))
        val json = Json.parseToJsonElement(body).jsonObject
        assertEquals("VLLM", json["browseId"]!!.jsonPrimitive.content)
        val client = json["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("WEB_REMIX", client["clientName"]!!.jsonPrimitive.content)
        assertEquals("1.2.3", client["clientVersion"]!!.jsonPrimitive.content)
    }

    @Test fun `signed out, auth endpoints throw without network while public search and suggestions work`() = runTest {
        val rec = Recorded { r, _ ->
            when {
                r.url.encodedPath.endsWith("/music/get_search_suggestions") -> """
                    {
                      "contents": [{
                        "searchSuggestionsSectionRenderer": {
                          "contents": [{
                            "searchSuggestionRenderer": {
                              "suggestion": { "runs": [{ "text": "daft punk" }] },
                              "navigationEndpoint": { "searchEndpoint": { "query": "daft punk" } }
                            }
                          }]
                        }
                      }]
                    }
                """.trimIndent()
                else -> fixtureText("search")
            }
        }
        assertTrue(runCatching { api(rec, cookies = "PREF=x").browse("VLLM") }.exceptionOrNull() is SignedOut)
        assertTrue(runCatching { api(rec, cookies = null).like("vidAAAAAAA1") }.exceptionOrNull() is SignedOut)
        assertTrue(rec.requests.isEmpty())

        val anonMetadata = YtmMetadata(api(rec, cookies = null))
        val searchRes = anonMetadata.searchAll("artist a")
        assertEquals(2, searchRes.results.tracks.items.size)
        assertEquals(1, searchRes.videos.size)
        assertEquals(listOf("daft punk"), anonMetadata.suggestions("daft"))

        assertEquals(3, rec.requests.size)
        assertTrue(rec.requests.all { it.first.header("Authorization") == null && it.first.header("Cookie") == null })
    }

    @Test fun `public search retries anonymously if stale cookies yield 401`() = runTest {
        val calls = java.util.Collections.synchronizedList(ArrayList<Request>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            calls += r
            val code = if (r.header("Authorization") != null) 401 else 200
            val body = if (code == 401) "{}" else fixtureText("search")
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val innerTube = InnerTube(client, cookies = { cookie }, clientVersion = { "1.2.3" }, nowSeconds = { 1_700_000_000 })
        val res = YtmMetadata(innerTube).searchAll("song")
        assertEquals(3, calls.size)
        assertTrue(calls.any { it.header("Authorization") != null })
        assertEquals(2, calls.count { it.header("Authorization") == null && it.header("Cookie") == null })
        assertEquals(2, res.results.tracks.items.size)
    }

    @Test fun `liked songs follow the next pages until enough are there`() = runTest {
        val rec = Recorded { r, body -> if (r.url.queryParameter("ctoken") == "TOKEN-PAGE-2" && "TOKEN-PAGE-2" in body) fixtureText("liked-more") else fixtureText("liked") }
        val lib = YtmLibrary(api(rec))
        val first = lib.likedTracks(0, 2)
        assertEquals(2, first.items.size)
        assertEquals(2, first.nextOffset)
        assertEquals(1, rec.requests.size)
        val all = lib.likedTracks(0, 10)
        assertEquals(listOf("Song One", "Song Two", "Song Three"), all.items.map { it.name })
        assertNull(all.nextOffset)
        val second = lib.likedTracks(2, 2)
        assertEquals(listOf("Song Three"), second.items.map { it.name })
    }

    @Test fun `playlists, a playlist's songs, the history`() = runTest {
        val rec = Recorded { _, body ->
            when {
                "FEmusic_liked_playlists" in body -> fixtureText("playlists")
                "VLPLroadmix0001" in body || "FEmusic_history" in body -> fixtureText("liked-more")
                else -> "{}"
            }
        }
        val lib = YtmLibrary(api(rec))
        assertEquals(2, lib.playlists().size)
        assertEquals(1, lib.playlistTracks("ytmusic:playlist:PLroadmix0001").items.size)
        assertTrue("VLPLroadmix0001" in rec.requests.last().second)
        assertEquals(1, lib.history().size)
        assertTrue(runCatching { lib.playlistTracks("spotify:playlist:x") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `page past the last fetched song has no repeated nextOffset`() = runTest {
        val rec = Recorded { _, _ -> fixtureText("liked") }
        // maxPages=1 stops while a continuation token is still present.
        val lib = YtmLibrary(api(rec), maxPages = 1)
        val past = lib.likedTracks(1000, 50)
        assertTrue(past.items.isEmpty(), "Expected no items past available songs")
        assertNull(past.nextOffset, "Empty page must not repeat offset")
    }

    @Test fun `history reads continuation pages beyond the first`() = runTest {
        val rec = Recorded { r, body ->
            if (r.url.queryParameter("ctoken") == "TOKEN-PAGE-2" && "TOKEN-PAGE-2" in body) fixtureText("liked-more")
            else fixtureText("liked")
        }
        val lib = YtmLibrary(api(rec))
        val all = lib.history(10)
        assertEquals(listOf("Song One", "Song Two", "Song Three"), all.map { it.name })
        assertTrue(rec.requests.size >= 2, "Second page must be requested")
    }

    @Test fun `metadata on the session, search, song, album, artist`() = runTest {
        val rec = Recorded { r, body ->
            when {
                r.url.encodedPath.endsWith("/search") -> fixtureText("search")
                r.url.encodedPath.endsWith("/next") -> fixtureText("next")
                "MPREb_albumX" in body -> fixtureText("album")
                else -> fixtureText("artist")
            }
        }
        val m = YtmMetadata(api(rec))
        val all = m.all("artist a song one")
        assertEquals(2, all.tracks.items.size)
        assertEquals(1, all.albums.items.size)
        assertTrue(m.tracks("q", offset = 30).items.isEmpty())
        assertEquals("Song One", m.track("ytmusic:track:vidAAAAAAA1").name)
        assertEquals(2, m.albumTracks("ytmusic:album:MPREb_albumX").items.size)
        assertEquals("Artist A", m.artistPage("ytmusic:artist:UCartistA000000000000000").artist.name)
        assertNull(m.isrc("ytmusic:track:vidAAAAAAA1"))
    }

    @Test fun `write endpoints send SAPISIDHASH and expected payloads`() = runTest {
        val rec = Recorded { _, _ -> """{"status":"STATUS_SUCCEEDED"}""" }
        val innerTube = api(rec)
        val lib = YtmLibrary(innerTube)

        lib.like("vid12345678")
        lib.removeLike("vid12345678")
        lib.addToPlaylist("VLPLabc123", "vid12345678")
        lib.removeFromPlaylist("PLabc123", "vid12345678", "setUid999")

        assertEquals(4, rec.requests.size)

        val (likeReq, likeBody) = rec.requests[0]
        assertEquals("https://music.youtube.com/youtubei/v1/like/like?prettyPrint=false", likeReq.url.toString())
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", likeReq.header("Authorization"))
        assertEquals(cookie, likeReq.header("Cookie"))
        val likeJson = Json.parseToJsonElement(likeBody).jsonObject
        assertEquals("vid12345678", likeJson["target"]!!.jsonObject["videoId"]!!.jsonPrimitive.content)

        val (remLikeReq, remLikeBody) = rec.requests[1]
        assertEquals("https://music.youtube.com/youtubei/v1/like/removelike?prettyPrint=false", remLikeReq.url.toString())
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", remLikeReq.header("Authorization"))
        val remLikeJson = Json.parseToJsonElement(remLikeBody).jsonObject
        assertEquals("vid12345678", remLikeJson["target"]!!.jsonObject["videoId"]!!.jsonPrimitive.content)

        val (addReq, addBody) = rec.requests[2]
        assertEquals("https://music.youtube.com/youtubei/v1/browse/edit_playlist?prettyPrint=false", addReq.url.toString())
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", addReq.header("Authorization"))
        val addJson = Json.parseToJsonElement(addBody).jsonObject
        assertEquals("PLabc123", addJson["playlistId"]!!.jsonPrimitive.content)
        val addAction = addJson["actions"]!!.jsonArray[0].jsonObject
        assertEquals("ACTION_ADD_VIDEO", addAction["action"]!!.jsonPrimitive.content)
        assertEquals("vid12345678", addAction["addedVideoId"]!!.jsonPrimitive.content)

        val (rmPlReq, rmPlBody) = rec.requests[3]
        assertEquals("https://music.youtube.com/youtubei/v1/browse/edit_playlist?prettyPrint=false", rmPlReq.url.toString())
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", rmPlReq.header("Authorization"))
        val rmPlJson = Json.parseToJsonElement(rmPlBody).jsonObject
        assertEquals("PLabc123", rmPlJson["playlistId"]!!.jsonPrimitive.content)
        val rmAction = rmPlJson["actions"]!!.jsonArray[0].jsonObject
        assertEquals("ACTION_REMOVE_VIDEO", rmAction["action"]!!.jsonPrimitive.content)
        assertEquals("vid12345678", rmAction["removedVideoId"]!!.jsonPrimitive.content)
        assertEquals("setUid999", rmAction["setVideoId"]!!.jsonPrimitive.content)
    }

    @Test fun `createPlaylist and addTracksToPlaylist send expected endpoints and batch payloads`() = runTest {
        val rec = Recorded { req, _ ->
            if (req.url.encodedPath.endsWith("/playlist/create")) """{"playlistId":"PLnew777"}""" else """{"status":"STATUS_SUCCEEDED"}"""
        }
        val lib = YtmLibrary(api(rec))

        val createdId = lib.createPlaylist("Transferred Mix", "PRIVATE", listOf("v1", "v2"))
        assertEquals("PLnew777", createdId)
        lib.addTracksToPlaylist(createdId, listOf("v3", "v4"))

        assertEquals(2, rec.requests.size)
        val (createReq, createBody) = rec.requests[0]
        assertEquals("https://music.youtube.com/youtubei/v1/playlist/create?prettyPrint=false", createReq.url.toString())
        val createJson = Json.parseToJsonElement(createBody).jsonObject
        assertEquals("Transferred Mix", createJson["title"]!!.jsonPrimitive.content)
        assertEquals("PRIVATE", createJson["privacyStatus"]!!.jsonPrimitive.content)
        assertEquals(listOf("v1", "v2"), createJson["videoIds"]!!.jsonArray.map { it.jsonPrimitive.content })

        val (batchReq, batchBody) = rec.requests[1]
        assertEquals("https://music.youtube.com/youtubei/v1/browse/edit_playlist?prettyPrint=false", batchReq.url.toString())
        val batchJson = Json.parseToJsonElement(batchBody).jsonObject
        assertEquals("PLnew777", batchJson["playlistId"]!!.jsonPrimitive.content)
        assertEquals(listOf("v3", "v4"), batchJson["actions"]!!.jsonArray.map { it.jsonObject["addedVideoId"]!!.jsonPrimitive.content })
    }

    @Test fun `home pagination and samples continuation and fallback`() = runTest {
        val home1 = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "continuations": [{ "nextContinuationData": { "continuation": "HOME-P2" } }],
                    "contents": [{
                      "musicCarouselShelfRenderer": {
                        "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Shelf 1" }] } } },
                        "contents": [{
                          "musicTwoRowItemRenderer": {
                            "title": { "runs": [{ "text": "Mix 1" }] },
                            "subtitle": { "runs": [{ "text": "YTM" }] },
                            "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } },
                            "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/1.jpg", "width": 544, "height": 544 }] } } }
                          }
                        }]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val home2 = """
            {
              "continuationContents": {
                "sectionListContinuation": {
                  "contents": [{
                    "musicCarouselShelfRenderer": {
                      "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Shelf 2" }] } } },
                      "contents": [{
                        "musicTwoRowItemRenderer": {
                          "title": { "runs": [{ "text": "Mix 2" }] },
                          "subtitle": { "runs": [{ "text": "YTM" }] },
                          "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL2", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } },
                          "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/2.jpg", "width": 544, "height": 544 }] } } }
                        }
                      }]
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val samples1 = """
            {
              "contents": {
                "musicImmersiveItemRenderer": {
                  "title": { "runs": [{ "text": "Sample 1" }] },
                  "subtitle": { "runs": [{ "text": "Artist 1" }] },
                  "navigationEndpoint": { "watchEndpoint": { "videoId": "vidS1" } },
                  "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/s1.jpg", "width": 720, "height": 1280 }] } } }
                },
                "sectionListRenderer": {
                  "continuations": [{ "nextContinuationData": { "continuation": "SMP-P2" } }]
                }
              }
            }
        """.trimIndent()
        val samples2 = """
            {
              "continuationContents": {
                "musicImmersiveItemRenderer": {
                  "title": { "runs": [{ "text": "Sample 2" }] },
                  "subtitle": { "runs": [{ "text": "Artist 2" }] },
                  "navigationEndpoint": { "watchEndpoint": { "videoId": "vidS2" } },
                  "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/s2.jpg", "width": 720, "height": 1280 }] } } }
                }
              }
            }
        """.trimIndent()

        val rec = Recorded { r, body ->
            when {
                "HOME-P2" in body || r.url.queryParameter("ctoken") == "HOME-P2" -> home2
                "FEmusic_home" in body -> home1
                "SMP-P2" in body || r.url.queryParameter("ctoken") == "SMP-P2" -> samples2
                "FEmusic_immersive" in body -> samples1
                else -> "{}"
            }
        }
        val lib = YtmLibrary(api(rec))
        val h1 = lib.home()
        assertEquals("HOME-P2", h1.continuation)
        assertEquals(listOf("Shelf 1"), h1.shelves.map { it.title })
        val h2 = lib.homeMore(h1.continuation!!)
        assertNull(h2.continuation)
        assertEquals(listOf("Shelf 2"), h2.shelves.map { it.title })

        val s1 = lib.samples()
        assertEquals(listOf("vidS1"), s1.items.map { it.videoId })
        assertEquals("SMP-P2", s1.continuation)
        assertFalse(s1.isFallback)
        val s2 = lib.samples(s1.continuation)
        assertEquals(listOf("vidS2"), s2.items.map { it.videoId })
    }

    @Test fun `samples falls back to watch-next when FEmusic_immersive is empty`() = runTest {
        val homeWithQp = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "title": { "runs": [{ "text": "Быстрый выбор" }] },
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Seed Song", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidAAAAAAA1" } } }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist A" }] } } }
                      ],
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/q.jpg", "width": 120, "height": 120 }] } } }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val rec = Recorded { r, body ->
            when {
                "FEmusic_immersive" in body -> "{}"
                "FEmusic_home" in body -> homeWithQp
                r.url.encodedPath.endsWith("/next") -> fixtureText("next")
                else -> "{}"
            }
        }
        val page = YtmLibrary(api(rec)).samples()
        assertTrue(page.isFallback)
        assertTrue(page.items.isNotEmpty())
        assertEquals("vidAAAAAAA1", page.items.first().videoId)
    }

    @Test fun `librarySnapshot loads playlists, tracks, albums, and artists`() = runTest {
        val albumsJson = """
            {
              "contents": {
                "musicTwoRowItemRenderer": {
                  "title": { "runs": [{ "text": "Lib Album" }] },
                  "subtitle": { "runs": [{ "text": "Album" }] },
                  "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_lib1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" } } } },
                  "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/la.jpg", "width": 544, "height": 544 }] } } }
                }
              }
            }
        """.trimIndent()
        // Subscribed artists (FEmusic_library_corpus_artists) — the only source the snapshot may use.
        val subscribedArtistsJson = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Lib Artist" }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Subscribed" }] } } }
                      ],
                      "navigationEndpoint": { "browseEndpoint": { "browseId": "UCartistLib1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" } } } },
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/lar.jpg", "width": 120, "height": 120 }] } } }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        // Artists inferred from liked tracks (FEmusic_library_corpus_track_artists) must not leak into the snapshot.
        val trackArtistsJson = """
            {
              "contents": {
                "musicShelfRenderer": {
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Liked Track Artist" }] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "3 songs" }] } } }
                      ],
                      "navigationEndpoint": { "browseEndpoint": { "browseId": "MPLAUCartistTrack1", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" } } } },
                      "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/lat.jpg", "width": 120, "height": 120 }] } } }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val rec = Recorded { _, body ->
            when {
                "FEmusic_liked_playlists" in body -> fixtureText("playlists")
                "VLLM" in body -> fixtureText("liked")
                "FEmusic_liked_albums" in body -> albumsJson
                "FEmusic_library_corpus_artists" in body -> subscribedArtistsJson
                "FEmusic_library_corpus_track_artists" in body -> trackArtistsJson
                else -> "{}"
            }
        }
        val snap = YtmLibrary(api(rec)).librarySnapshot()
        assertEquals(2, snap.playlists.size)
        assertEquals(2, snap.tracks.size)
        assertEquals(listOf("ytmusic:album:MPREb_lib1"), snap.albums.map { it.uri })
        // The track-corpus artist (UCartistTrack1) is only liked-track residue, not a subscription.
        assertEquals(listOf("ytmusic:artist:UCartistLib1"), snap.artists.map { it.uri })
    }

    @Test fun `likedTracks deduplicates repeated songs across VLLM continuation pages`() = runTest {
        val page2Item1 = Json.parseToJsonElement(fixtureText("liked"))
            .jsonObject["contents"]!!.jsonObject["singleColumnBrowseResultsRenderer"]!!.jsonObject["tabs"]!!.jsonArray[0]
            .jsonObject["tabRenderer"]!!.jsonObject["content"]!!.jsonObject["sectionListRenderer"]!!.jsonObject["contents"]!!.jsonArray[0]
            .jsonObject["musicPlaylistShelfRenderer"]!!.jsonObject["contents"]!!.jsonArray[0]
        val page2Item2 = Json.parseToJsonElement(fixtureText("liked-more"))
            .jsonObject["onResponseReceivedActions"]!!.jsonArray[0]
            .jsonObject["appendContinuationItemsAction"]!!.jsonObject["continuationItems"]!!.jsonArray[0]
        val page2WithDuplicate = """
            {
              "onResponseReceivedActions": [{
                "appendContinuationItemsAction": {
                  "continuationItems": [$page2Item1, $page2Item2]
                }
              }]
            }
        """.trimIndent()
        val rec = Recorded { r, body ->
            if (r.url.queryParameter("ctoken") == "TOKEN-PAGE-2" && "TOKEN-PAGE-2" in body) page2WithDuplicate
            else fixtureText("liked")
        }
        val lib = YtmLibrary(api(rec))
        val all = lib.likedTracks(0, 10)
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1", "ytmusic:track:vidAAAAAAA2", "ytmusic:track:vidAAAAAAA3"), all.items.map { it.uri })
    }

    @Test fun `RU country is neutralized to US while keeping hl ru and non-RU countries`() = runTest {
        val rec = Recorded { _, _ -> fixtureText("search") }
        val ruTube = InnerTube(
            OkHttpClient.Builder().addInterceptor(rec).build(),
            cookies = { null },
            clientVersion = { "1.2.3" },
            language = { "ru" },
            country = { "RU" },
        )
        ruTube.search("Phantom Liberty")
        val ruClient = Json.parseToJsonElement(rec.requests.last().second)
            .jsonObject["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("ru", ruClient["hl"]!!.jsonPrimitive.content)
        assertEquals("US", ruClient["gl"]!!.jsonPrimitive.content)

        val deTube = InnerTube(
            OkHttpClient.Builder().addInterceptor(rec).build(),
            cookies = { null },
            clientVersion = { "1.2.3" },
            language = { "de" },
            country = { "de" },
        )
        deTube.search("Phantom Liberty")
        val deClient = Json.parseToJsonElement(rec.requests.last().second)
            .jsonObject["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("de", deClient["hl"]!!.jsonPrimitive.content)
        assertEquals("DE", deClient["gl"]!!.jsonPrimitive.content)
    }

    @Test fun `search sends official YTM tab filter params for SONGS, VIDEOS, ALBUMS, PLAYLISTS, ARTISTS`() = runTest {
        val rec = Recorded { _, _ -> fixtureText("search") }
        val tube = api(rec, cookies = cookie)
        val meta = YtmMetadata(tube)
        val lib = YtmLibrary(tube)

        meta.searchAll("Phantom Liberty", filter = YtmSearchFilter.ALL)
        meta.tracks("Phantom Liberty")
        lib.searchVideos("Phantom Liberty")
        meta.albums("Phantom Liberty")
        meta.playlists("Phantom Liberty")
        meta.artists("Phantom Liberty")

        val sentCalls = rec.requests.map { (req, body) ->
            val obj = Json.parseToJsonElement(body).jsonObject
            val clientName = obj["context"]!!.jsonObject["client"]!!.jsonObject["clientName"]!!.jsonPrimitive.content
            val params = obj["params"]?.jsonPrimitive?.content
            val hasAuth = req.header("Authorization") != null && req.header("Cookie") != null
            Triple(clientName, hasAuth, params)
        }
        val expectedFilters = listOf(
            null,
            YtmSearchFilter.SONGS.params,
            YtmSearchFilter.VIDEOS.params,
            YtmSearchFilter.ALBUMS.params,
            YtmSearchFilter.PLAYLISTS.params,
            YtmSearchFilter.ARTISTS.params,
        )
        assertEquals(
            expectedFilters.flatMap { p -> listOf(Triple("WEB_REMIX", false, p), Triple("WEB_REMIX", true, p)) }.toSet(),
            sentCalls.toSet(),
        )
        assertEquals(12, rec.requests.size)
    }

    @Test fun `InnerTube search with sendAuth false strips Cookie Authorization and X-Goog-AuthUser for WEB_REMIX`() = runTest {
        val rec = Recorded { _, _ -> fixtureText("search") }
        val tube = api(rec, cookies = cookie)

        tube.search("Phantom Liberty", client = InnerTubeClient.WEB_REMIX, sendAuth = false)
        tube.search("Phantom Liberty", client = InnerTubeClient.WEB_REMIX, sendAuth = true)

        assertEquals(2, rec.requests.size)
        val anonReq = rec.requests[0].first
        assertNull(anonReq.header("Cookie"))
        assertNull(anonReq.header("Authorization"))
        assertNull(anonReq.header("X-Goog-AuthUser"))

        val authReq = rec.requests[1].first
        assertEquals(cookie, authReq.header("Cookie"))
        assertEquals("SAPISIDHASH 1700000000_c0178091cdd52a25dadb4af9a2cf9979070658fc", authReq.header("Authorization"))
        assertEquals("0", authReq.header("X-Goog-AuthUser"))
    }

    @Test fun `YtmMetadata tracks falls back to ALL when SONGS filter yields no songs`() = runTest {
        val rec = Recorded { _, body ->
            val params = Json.parseToJsonElement(body).jsonObject["params"]?.jsonPrimitive?.content
            if (params == YtmSearchFilter.SONGS.params) "{}" else fixtureText("search")
        }
        val tracks = YtmMetadata(api(rec, cookies = null)).tracks("Phantom Liberty", 0, 10).items
        assertEquals(2, tracks.size)
        assertEquals(4, rec.requests.size)
    }

    @Test fun `ANDROID_MUSIC search sends mobile context with RU to US neutralization and hl ru`() = runTest {
        val rec = Recorded { _, _ -> fixtureText("search") }
        val ruTube = InnerTube(
            OkHttpClient.Builder().addInterceptor(rec).build(),
            cookies = { cookie },
            clientVersion = { "1.2.3" },
            language = { "ru" },
            country = { "RU" },
        )
        ruTube.search("Phantom Liberty", client = InnerTubeClient.ANDROID_MUSIC)
        val (req, body) = rec.requests.single()
        assertEquals("21", req.header("X-YouTube-Client-Name"))
        assertEquals("7.21.50", req.header("X-YouTube-Client-Version"))
        assertTrue(req.header("User-Agent")?.contains("com.google.android.apps.youtube.music/7.21.50") == true)
        assertNull(req.header("Authorization"))
        assertNull(req.header("Cookie"))
        val client = Json.parseToJsonElement(body).jsonObject["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("ANDROID_MUSIC", client["clientName"]!!.jsonPrimitive.content)
        assertEquals("7.21.50", client["clientVersion"]!!.jsonPrimitive.content)
        assertEquals(34, client["androidSdkVersion"]!!.jsonPrimitive.content.toInt())
        assertEquals("Android", client["osName"]!!.jsonPrimitive.content)
        assertEquals("14", client["osVersion"]!!.jsonPrimitive.content)
        assertEquals("ru", client["hl"]!!.jsonPrimitive.content)
        assertEquals("US", client["gl"]!!.jsonPrimitive.content)
    }

    @Test fun `YtmMetadata searchAll merges anonymous and authenticated WEB_REMIX with deduplication and official priority`() = runTest {
        val authRestrictedCovers = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicShelfRenderer": {
                        "title": { "runs": [{ "text": "Треки" }] },
                        "contents": [
                          {
                            "musicResponsiveListItemRenderer": {
                              "flexColumns": [
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Phantom Liberty (Acoustic Cover)", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidCover1" } } }] } } },
                                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Cover Band" }] } } }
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
        val anonWebRemixAnswer = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [
                      {
                        "musicCardShelfRenderer": {
                          "title": { "runs": [{ "text": "Phantom Liberty" }] },
                          "subtitle": { "runs": [{ "text": "Песня" }, { "text": " • " }, { "text": "Dawid Podsiadło" }, { "text": " • " }, { "text": "3:55" }] },
                          "buttons": [{ "buttonRenderer": { "command": { "watchEndpoint": { "videoId": "u15tEo0wsQI", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } } } }]
                        }
                      },
                      {
                        "musicShelfRenderer": {
                          "title": { "runs": [{ "text": "Songs" }] },
                          "contents": [
                            {
                              "musicResponsiveListItemRenderer": {
                                "flexColumns": [
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Phantom Liberty (Acoustic Cover)", "navigationEndpoint": { "watchEndpoint": { "videoId": "vidCover1" } } }] } } },
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Cover Band" }] } } }
                                ]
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

        val rec = Recorded { req, body ->
            val clientName = Json.parseToJsonElement(body).jsonObject["context"]!!.jsonObject["client"]!!.jsonObject["clientName"]!!.jsonPrimitive.content
            assertEquals("WEB_REMIX", clientName)
            if (req.header("Cookie") == null && req.header("Authorization") == null) anonWebRemixAnswer else authRestrictedCovers
        }
        val bundle = YtmMetadata(api(rec, cookies = cookie)).searchAll("Phantom Liberty")
        assertEquals(2, rec.requests.size)
        assertTrue(rec.requests.any { it.first.header("Cookie") == null && it.first.header("Authorization") == null && it.first.header("X-Goog-AuthUser") == null })
        assertTrue(rec.requests.any { it.first.header("Cookie") == cookie && it.first.header("Authorization") != null && it.first.header("X-Goog-AuthUser") == "0" })
        assertEquals(listOf("ytmusic:track:u15tEo0wsQI", "ytmusic:track:vidCover1"), bundle.results.tracks.items.map { it.uri })
        assertEquals("Dawid Podsiadło", bundle.results.tracks.items.first().artists.single().name)
        assertEquals(listOf("u15tEo0wsQI"), bundle.videos.map { it.videoId })
    }

    @Test fun `YtmLibrary explore loads chart tracks from chart playlist when direct song rows are absent`() = runTest {
        val exploreRaw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": { "contents": [] } } } }]
                }
              }
            }
        """.trimIndent()
        val chartsPlaylistsOnly = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicCarouselShelfRenderer": {
                        "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Чарты" }] } } },
                        "contents": [{
                          "musicTwoRowItemRenderer": {
                            "title": { "runs": [{ "text": "Топ-100 треков" }] },
                            "subtitle": { "runs": [{ "text": "YouTube Music" }] },
                            "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLtop100", "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } } } }
                          }
                        }]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val rec = Recorded { _, body ->
            when {
                "FEmusic_explore" in body -> exploreRaw
                "FEmusic_charts" in body -> chartsPlaylistsOnly
                "VLPLtop100" in body -> fixtureText("liked")
                else -> "{}"
            }
        }
        val page = YtmLibrary(api(rec)).explore()
        assertEquals(listOf("ytmusic:track:vidAAAAAAA1", "ytmusic:track:vidAAAAAAA2"), page.charts.map { it.uri })
    }

    @Test fun `YtmLibrary likedCount uses Russian header when present and paginates beyond 100 when absent`() = runTest {
        val headerWithRuCount = """
            {
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Понравившаяся музыка" }] },
                  "secondSubtitle": { "runs": [{ "text": "342 трека" }] }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicPlaylistShelfRenderer": {
                        "continuations": [{ "nextContinuationData": { "continuation": "PAGE-2" } }],
                        "contents": [{
                          "musicResponsiveListItemRenderer": {
                            "flexColumns": [
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "S1", "navigationEndpoint": { "watchEndpoint": { "videoId": "vid001" } } }] } } },
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "A1" }] } } }
                            ]
                          }
                        }]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val recRu = Recorded { _, _ -> headerWithRuCount }
        assertEquals(342, YtmLibrary(api(recRu)).likedCount())
        assertEquals(1, recRu.requests.size)

        fun songRow(i: Int): String = """
            {
              "musicResponsiveListItemRenderer": {
                "flexColumns": [
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Track $i", "navigationEndpoint": { "watchEndpoint": { "videoId": "vid$i" } } }] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist $i" }] } } }
                ]
              }
            }
        """.trimIndent()
        val page1Rows = (1..100).joinToString(",") { songRow(it) }
        val page2Rows = (101..150).joinToString(",") { songRow(it) }
        val page1NoCount = """
            {
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Понравившаяся музыка" }] },
                  "subtitle": { "runs": [{ "text": "Автоплейлист" }] }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{ "tabRenderer": { "content": { "sectionListRenderer": {
                    "contents": [{
                      "musicPlaylistShelfRenderer": {
                        "continuations": [{ "nextContinuationData": { "continuation": "VLLM-CONT-2" } }],
                        "contents": [$page1Rows]
                      }
                    }]
                  } } } }]
                }
              }
            }
        """.trimIndent()
        val page2 = """
            {
              "continuationContents": {
                "musicPlaylistShelfContinuation": {
                  "contents": [$page2Rows]
                }
              }
            }
        """.trimIndent()
        val recPaged = Recorded { r, body ->
            if (r.url.queryParameter("ctoken") == "VLLM-CONT-2" || "VLLM-CONT-2" in body) page2 else page1NoCount
        }
        val libPaged = YtmLibrary(api(recPaged))
        assertEquals(150, libPaged.likedCount())
        assertEquals(2, recPaged.requests.size)

        val all = libPaged.likedTracks(0, 2000)
        assertEquals(150, all.items.size)
        assertEquals(150, all.total)
        assertNull(all.nextOffset)
    }

    @Test fun `account identity reads the active account's own channel id from the header`() = runTest {
        val channelId = "UC" + "a".repeat(22)
        val rec = Recorded { _, _ ->
            """
            {
              "actions": [{
                "openPopupAction": {
                  "popup": {
                    "multiPageMenuRenderer": {
                      "header": {
                        "activeAccountHeaderRenderer": {
                          "accountName": { "runs": [{ "text": "Same Name" }] },
                          "channelHandle": { "runs": [{ "text": "@same_name" }] },
                          "channelId": "$channelId"
                        }
                      }
                    }
                  }
                }
              }]
            }
            """.trimIndent()
        }
        val tube = api(rec)
        val identity: InnerTube.AccountIdentity = tube.accountIdentity()
        assertEquals("@same_name", identity.name)
        assertEquals(channelId, identity.channelId)
        assertEquals(InnerTube.AccountIdentity("@same_name", channelId), identity)
        assertEquals(1, rec.requests.size)
        val (menuReq, _) = rec.requests.single()
        assertTrue(menuReq.url.encodedPath.endsWith("/account/account_menu"))
        assertEquals(cookie, menuReq.header("Cookie"))
        assertTrue(menuReq.header("Authorization")?.startsWith("SAPISIDHASH ") == true)

        // accountName keeps its old answer and its single menu call.
        assertEquals("@same_name", tube.accountName())
        assertEquals(2, rec.requests.size)
    }

    @Test fun `account identity resolves the active handle, and a failed resolve keeps the name`() = runTest {
        val resolvedId = "UC" + "z".repeat(22)
        val menuAnswer = """
            {
              "actions": [{
                "openPopupAction": {
                  "popup": {
                    "multiPageMenuRenderer": {
                      "header": {
                        "activeAccountHeaderRenderer": {
                          "accountName": { "runs": [{ "text": "Display Only" }] },
                          "channelHandle": { "runs": [{ "text": "@музыка_1" }] }
                        }
                      }
                    }
                  }
                }
              }]
            }
        """.trimIndent()
        val rec = Recorded { r, _ ->
            if (r.url.encodedPath.endsWith("/navigation/resolve_url")) {
                """{ "endpoint": { "browseEndpoint": { "browseId": "$resolvedId" } } }"""
            } else {
                menuAnswer
            }
        }
        val identity = api(rec).accountIdentity()
        assertEquals("@музыка_1", identity.name)
        assertEquals(resolvedId, identity.channelId)
        assertEquals(2, rec.requests.size)
        val (resolveReq, resolveBody) = rec.requests[1]
        assertEquals("https://music.youtube.com/youtubei/v1/navigation/resolve_url?prettyPrint=false", resolveReq.url.toString())
        val askedUrl = Json.parseToJsonElement(resolveBody).jsonObject["url"]!!.jsonPrimitive.content
        assertEquals("https://music.youtube.com/@музыка_1", askedUrl)
        assertFalse(askedUrl.contains(resolvedId), "The id is resolved, never derived from the handle")
        assertEquals(cookie, resolveReq.header("Cookie"))

        // A resolution that answers nothing usable still keeps the name and yields no id.
        val failed = Recorded { r, _ ->
            if (r.url.encodedPath.endsWith("/navigation/resolve_url")) "{}" else menuAnswer
        }
        val kept = api(failed).accountIdentity()
        assertEquals("@музыка_1", kept.name)
        assertNull(kept.channelId)
        assertEquals(2, failed.requests.size)
    }

    @Test fun `account identity rejects malformed and unsafe ids and other accounts`() = runTest {
        val otherId = "UC" + "b".repeat(22)
        val selectedId = "UC" + "c".repeat(22)

        // Unsafe id fields and an unsafe handle: no guess, no resolve, and no other account's id.
        val unsafeMenu = """
            {
              "channelId": "$otherId",
              "actions": [{
                "openPopupAction": {
                  "popup": {
                    "multiPageMenuRenderer": {
                      "header": {
                        "activeAccountHeaderRenderer": {
                          "accountName": { "runs": [{ "text": "Same Name" }] },
                          "channelHandle": { "runs": [{ "text": "@../other" }] },
                          "channelId": "UC../../elsewhere",
                          "navigationEndpoint": { "browseEndpoint": { "browseId": "MPLAUCnotachannel" } }
                        }
                      },
                      "sections": [{
                        "accountItemRenderer": {
                          "accountName": { "runs": [{ "text": "Same Name" }] },
                          "channelId": "$otherId",
                          "isSelected": false
                        }
                      }]
                    }
                  }
                }
              }]
            }
        """.trimIndent()
        val unsafeRec = Recorded { _, _ -> unsafeMenu }
        val unsafe = api(unsafeRec).accountIdentity()
        assertEquals("@../other", unsafe.name)
        assertNull(unsafe.channelId)
        assertEquals(1, unsafeRec.requests.size, "An unsafe handle must not be resolved")
        assertFalse(unsafeRec.requests.single().second.contains(otherId))

        // A valid id elsewhere in the menu is not the active account's id.
        val neighbourMenu = """
            {
              "channelId": "$otherId",
              "actions": [{
                "openPopupAction": {
                  "popup": {
                    "multiPageMenuRenderer": {
                      "header": {
                        "activeAccountHeaderRenderer": {
                          "accountName": { "runs": [{ "text": "Same Name" }] }
                        }
                      },
                      "sections": [{
                        "accountItemRenderer": { "channelId": "$otherId" }
                      }]
                    }
                  }
                }
              }]
            }
        """.trimIndent()
        val neighbourRec = Recorded { _, _ -> neighbourMenu }
        val neighbour = api(neighbourRec).accountIdentity()
        assertEquals("Same Name", neighbour.name)
        assertNull(neighbour.channelId)
        assertEquals(1, neighbourRec.requests.size)

        // A browse endpoint inside the active header is the account's own id.
        val scopedMenu = """
            {
              "actions": [{
                "openPopupAction": {
                  "popup": {
                    "multiPageMenuRenderer": {
                      "header": {
                        "activeAccountHeaderRenderer": {
                          "accountName": { "runs": [{ "text": "Same Name" }] },
                          "channelHandle": { "runs": [{ "text": "@same_name" }] },
                          "navigationEndpoint": { "browseEndpoint": { "browseId": "$selectedId" } }
                        }
                      }
                    }
                  }
                }
              }]
            }
        """.trimIndent()
        val scopedRec = Recorded { _, _ -> scopedMenu }
        val scoped = api(scopedRec).accountIdentity()
        assertEquals(selectedId, scoped.channelId)
        assertEquals(1, scopedRec.requests.size)
    }

    @Test fun `account identity is empty without a header and signed out without a session`() = runTest {
        val rec = Recorded { _, _ -> "{}" }
        val identity = api(rec).accountIdentity()
        assertEquals(InnerTube.AccountIdentity(null, null), identity)
        assertNull(identity.name)
        assertNull(identity.channelId)
        assertEquals(1, rec.requests.size)

        val anon = Recorded { _, _ -> "{}" }
        assertTrue(runCatching { api(anon, cookies = "PREF=x").accountIdentity() }.exceptionOrNull() is SignedOut)
        assertTrue(anon.requests.isEmpty())
    }
}
