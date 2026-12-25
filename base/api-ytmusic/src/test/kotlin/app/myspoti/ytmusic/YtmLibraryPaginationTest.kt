package app.myspoti.ytmusic

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class YtmLibraryPaginationTest {
    private val cookie = "PREF=x; SAPISID=sapisid-test; SID=sid-test"

    private class Recorded(private val answer: (Request, String) -> String) : Interceptor {
        val requests = java.util.Collections.synchronizedList(ArrayList<Pair<Request, String>>())
        override fun intercept(chain: Interceptor.Chain): Response {
            val r = chain.request()
            val body = Buffer().also { r.body!!.writeTo(it) }.readUtf8()
            requests += r to body
            return Response.Builder()
                .request(r)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(answer(r, body).toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun api(rec: Recorded) = InnerTube(
        OkHttpClient.Builder().addInterceptor(rec).build(),
        cookies = { cookie },
        clientVersion = { "1.2.3" },
        nowSeconds = { 1_700_000_000 },
    )

    private fun songItemJson(idx: Int): String {
        val vid = "vid" + idx.toString().padStart(8, '0')
        return """
            {
              "musicResponsiveListItemRenderer": {
                "flexColumns": [
                  {
                    "musicResponsiveListItemFlexColumnRenderer": {
                      "text": {
                        "runs": [{
                          "text": "Song $idx",
                          "navigationEndpoint": {
                            "watchEndpoint": {
                              "videoId": "$vid",
                              "watchEndpointMusicSupportedConfigs": {
                                "watchEndpointMusicConfig": {
                                  "musicVideoType": "MUSIC_VIDEO_TYPE_ATV"
                                }
                              }
                            }
                          }
                        }]
                      }
                    }
                  },
                  {
                    "musicResponsiveListItemFlexColumnRenderer": {
                      "text": {
                        "runs": [{
                          "text": "Artist $idx",
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "UCartist0000000000000001",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": {
                                  "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                }
                              }
                            }
                          }
                        }]
                      }
                    }
                  }
                ],
                "fixedColumns": [
                  {
                    "musicResponsiveListItemFixedColumnRenderer": {
                      "text": { "runs": [{ "text": "3:10" }] }
                    }
                  }
                ],
                "playlistItemData": { "videoId": "$vid", "playlistSetVideoId": "set$idx" }
              }
            }
        """.trimIndent()
    }

    private fun continuationItemJson(token: String): String = """
        {
          "continuationItemRenderer": {
            "continuationEndpoint": {
              "continuationCommand": { "token": "$token" }
            }
          }
        }
    """.trimIndent()

    private fun buildFirstPage(indices: List<Int>, nextToken: String?, headerTotal: Int): String {
        val items = buildList {
            indices.forEach { add(songItemJson(it)) }
            if (nextToken != null) add(continuationItemJson(nextToken))
        }.joinToString(",")
        return """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicPlaylistShelfRenderer": {
                              "contents": [$items]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              },
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Liked music" }] },
                  "secondSubtitle": { "runs": [{ "text": "$headerTotal songs" }] }
                }
              }
            }
        """.trimIndent()
    }

    private fun buildContinuationPage(indices: List<Int>, nextToken: String?): String {
        val items = buildList {
            indices.forEach { add(songItemJson(it)) }
            if (nextToken != null) add(continuationItemJson(nextToken))
        }.joinToString(",")
        return """
            {
              "onResponseReceivedActions": [{
                "appendContinuationItemsAction": {
                  "continuationItems": [$items]
                }
              }]
            }
        """.trimIndent()
    }

    @Test
    fun `likedTracks loads all 489 tracks beyond old 20-page cap without truncating at 406`() = runTest {
        // 25 pages: 24 pages of 20 tracks + 1 final page of 9 tracks = 489 unique tracks.
        val pageSize = 20
        val totalTracks = 489
        val pages = (0 until totalTracks).chunked(pageSize)
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage(pages[0], nextToken = "PAGE-1", headerTotal = totalTracks)
            } else {
                val pageIdx = token.removePrefix("PAGE-").toInt()
                val next = if (pageIdx + 1 < pages.size) "PAGE-${pageIdx + 1}" else null
                buildContinuationPage(pages[pageIdx], nextToken = next)
            }
        }

        val lib = YtmLibrary(api(rec))
        val page = lib.likedTracks(offset = 0, limit = 2000)

        assertEquals(totalTracks, page.items.size)
        assertEquals(totalTracks, page.total)
        assertNull(page.nextOffset)
        assertEquals(pages.size, rec.requests.size)

        val stats = lib.lastSongPageStats
        assertNotNull(stats)
        assertEquals(pages.size, stats!!.pagesFetched)
        assertEquals(totalTracks, stats.uniqueSongs)
        assertEquals(0, stats.duplicateRows)
        assertFalse(stats.hasMore)
    }

    @Test
    fun `sequential likedTracks pagination resumes from cached continuation cursor across page cap`() = runTest {
        // Simulate 489 tracks with a small per-call maxPages=10 so multiple sequential calls are required.
        // Without cursor caching, call 2 (offset=200) would restart from page 1 and stop at 200, truncating the list!
        val pageSize = 20
        val totalTracks = 489
        val pages = (0 until totalTracks).chunked(pageSize)
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage(pages[0], nextToken = "PAGE-1", headerTotal = totalTracks)
            } else {
                val pageIdx = token.removePrefix("PAGE-").toInt()
                val next = if (pageIdx + 1 < pages.size) "PAGE-${pageIdx + 1}" else null
                buildContinuationPage(pages[pageIdx], nextToken = next)
            }
        }

        val lib = YtmLibrary(api(rec), maxPages = 10)
        val collected = ArrayList<String>()
        var offset = 0
        var calls = 0
        while (true) {
            calls++
            val p = lib.likedTracks(offset = offset, limit = 2000)
            collected += p.items.map { it.uri }
            val next = p.nextOffset ?: break
            assertTrue(next > offset, "nextOffset must strictly advance")
            offset = next
            assertTrue(calls <= 10, "Must not spin infinitely")
        }

        assertEquals(totalTracks, collected.size)
        assertEquals(totalTracks, collected.toSet().size)
        // Page 1 must be fetched only once because subsequent calls resumed the cached continuation cursor.
        val initialBrowseCount = rec.requests.count { (r, _) -> r.url.queryParameter("ctoken") == null }
        assertEquals(1, initialBrowseCount)
        assertEquals(pages.size, rec.requests.size)
    }

    @Test
    fun `likedTracks tracks duplicate count cleanly and invalidates cursor after like mutation`() = runTest {
        var revision = 1
        val rec = Recorded { r, body ->
            when {
                r.url.encodedPath.endsWith("/like/like") -> """{"status":"STATUS_SUCCEEDED"}"""
                r.url.queryParameter("ctoken") == "PAGE-DUP" -> {
                    // Repeats track 1 from page 1 and adds track 2 (and track 3 on revision 2).
                    val ids = if (revision == 1) listOf(1, 2) else listOf(1, 2, 3)
                    buildContinuationPage(ids, nextToken = null)
                }
                else -> buildFirstPage(listOf(0, 1), nextToken = "PAGE-DUP", headerTotal = if (revision == 1) 3 else 4)
            }
        }

        val lib = YtmLibrary(api(rec))
        val first = lib.likedTracks(0, 10)
        assertEquals(3, first.items.size)
        assertEquals(1, lib.lastSongPageStats?.duplicateRows)

        revision = 2
        lib.like("vid00000003")
        val refreshed = lib.likedTracks(0, 10)
        assertEquals(4, refreshed.items.size)
    }

    private fun nonSongAlbumItemJson(idx: Int): String = """
        {
          "musicResponsiveListItemRenderer": {
            "flexColumns": [
              {
                "musicResponsiveListItemFlexColumnRenderer": {
                  "text": {
                    "runs": [{
                      "text": "Album Row $idx",
                      "navigationEndpoint": {
                        "browseEndpoint": {
                          "browseId": "MPREb_$idx",
                          "browseEndpointContextSupportedConfigs": {
                            "browseEndpointContextMusicConfig": {
                              "pageType": "MUSIC_PAGE_TYPE_ALBUM"
                            }
                          }
                        }
                      }
                    }]
                  }
                }
              }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun `concurrent same-page likedTracks calls serialize via per-browseId mutex without duplicate fetches`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                firstStarted.complete(Unit)
                kotlinx.coroutines.runBlocking { gate.await() }
                buildFirstPage((0 until 10).toList(), nextToken = "PAGE-1", headerTotal = 20)
            } else {
                buildContinuationPage((10 until 20).toList(), nextToken = null)
            }
        }

        val lib = YtmLibrary(api(rec))
        coroutineScope {
            val first = async { lib.likedTracks(offset = 0, limit = 10) }
            firstStarted.await()
            val second = async { lib.likedTracks(offset = 0, limit = 10) }
            gate.complete(Unit)
            val p1 = first.await()
            val p2 = second.await()
            assertEquals(10, p1.items.size)
            assertEquals(10, p2.items.size)
            assertEquals(p1.items.map { it.uri }, p2.items.map { it.uri })
        }
    }

    @Test
    fun `repeated continuation token breaks cleanly without infinite loop`() = runTest {
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage((0 until 10).toList(), nextToken = "LOOP-TOKEN", headerTotal = 50)
            } else {
                // Repeats the exact same token forever if not guarded
                buildContinuationPage((10 until 20).toList(), nextToken = "LOOP-TOKEN")
            }
        }

        val lib = YtmLibrary(api(rec), maxPages = 20)
        val page = lib.likedTracks(offset = 0, limit = 100)

        assertEquals(20, page.items.size)
        assertNull(page.nextOffset)
        assertEquals(2, rec.requests.size)
        assertFalse(lib.lastSongPageStats!!.hasMore)
    }

    @Test
    fun `mid-browseMore like invalidates generation and prevents stale cursor publish`() = runTest {
        val browseMoreStarted = CompletableDeferred<Unit>()
        val browseMoreRelease = CompletableDeferred<Unit>()
        var revision = 1

        val rec = Recorded { r, _ ->
            when {
                r.url.encodedPath.endsWith("/like/like") -> """{"status":"STATUS_SUCCEEDED"}"""
                r.url.queryParameter("ctoken") == "PAGE-1" -> {
                    if (revision == 1 && !browseMoreStarted.isCompleted) {
                        browseMoreStarted.complete(Unit)
                        kotlinx.coroutines.runBlocking { browseMoreRelease.await() }
                    }
                    val ids = if (revision == 1) (10 until 20).toList() else (10 until 25).toList()
                    buildContinuationPage(ids, nextToken = null)
                }
                else -> buildFirstPage(
                    (0 until 10).toList(),
                    nextToken = "PAGE-1",
                    headerTotal = if (revision == 1) 20 else 25,
                )
            }
        }

        val lib = YtmLibrary(api(rec))
        coroutineScope {
            val inFlight = async { lib.likedTracks(offset = 0, limit = 20) }
            browseMoreStarted.await()

            // Mutate while browseMore is in flight
            revision = 2
            lib.like("vid00000024")
            browseMoreRelease.complete(Unit)
            val staleResult = inFlight.await()
            assertEquals(20, staleResult.items.size)

            // Next sequential call at offset=10 must NOT reuse the stale cursor; it must re-fetch revision 2
            val freshPage = lib.likedTracks(offset = 10, limit = 20)
            assertEquals(15, freshPage.items.size)
            val initialBrowseCount = rec.requests.count { (r, _) ->
                r.url.encodedPath.endsWith("/browse") && r.url.queryParameter("ctoken") == null
            }
            assertEquals(2, initialBrowseCount)
        }
    }

    @Test
    fun `489 header rows with duplicates and non-song rows report exact SongPageStats and never mark incomplete complete`() = runTest {
        // 489 total rows: 406 unique songs + 50 duplicate songs + 33 non-song rows = 489 rows across 25 pages
        val uniqueCount = 406
        val dupCount = 50
        val nonSongCount = 33
        val headerTotal = 489

        val allRows = buildList {
            for (i in 0 until uniqueCount) add(songItemJson(i))
            for (i in 0 until dupCount) add(songItemJson(i))
            for (i in 0 until nonSongCount) add(nonSongAlbumItemJson(i))
        }
        val pages = allRows.chunked(20)
        assertEquals(headerTotal, allRows.size)

        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            val pageIdx = token?.removePrefix("PAGE-")?.toInt() ?: 0
            val next = if (pageIdx + 1 < pages.size) "PAGE-${pageIdx + 1}" else null
            val itemsJson = buildList {
                addAll(pages[pageIdx])
                if (next != null) add(continuationItemJson(next))
            }.joinToString(",")
            if (pageIdx == 0) {
                """
                {
                  "contents": {
                    "singleColumnBrowseResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "sectionListRenderer": {
                              "contents": [{
                                "musicPlaylistShelfRenderer": {
                                  "contents": [$itemsJson]
                                }
                              }]
                            }
                          }
                        }
                      }]
                    }
                  },
                  "header": {
                    "musicResponsiveHeaderRenderer": {
                      "title": { "runs": [{ "text": "Liked music" }] },
                      "secondSubtitle": { "runs": [{ "text": "$headerTotal songs" }] }
                    }
                  }
                }
                """.trimIndent()
            } else {
                """
                {
                  "onResponseReceivedActions": [{
                    "appendContinuationItemsAction": {
                      "continuationItems": [$itemsJson]
                    }
                  }]
                }
                """.trimIndent()
            }
        }

        // First check incomplete pagination (maxPages = 5): must NOT mark complete
        val partialLib = YtmLibrary(api(rec), maxPages = 5)
        val partialPage = partialLib.likedTracks(offset = 0, limit = 1000)
        assertTrue(partialLib.lastSongPageStats!!.hasMore)
        assertNotNull(partialPage.nextOffset)

        // Full pagination: 489 headerCount vs 406 uniqueSongs explained by 50 duplicates + 33 non-song rows
        val fullLib = YtmLibrary(api(rec), maxPages = 50)
        val fullPage = fullLib.likedTracks(offset = 0, limit = 1000)
        assertEquals(uniqueCount, fullPage.items.size)
        assertEquals(uniqueCount, fullPage.total)
        assertNull(fullPage.nextOffset)

        val stats = fullLib.lastSongPageStats!!
        assertEquals(headerTotal, stats.headerCount)
        assertEquals(uniqueCount, stats.uniqueSongs)
        assertEquals(dupCount, stats.duplicateRows)
        assertEquals(nonSongCount, stats.nonSongRows)
        assertFalse(stats.hasMore)
    }

    @Test
    fun `browseMore timeout does not burn continuation token so retry at offset 2 loads 3 and 4`() = runTest {
        var nextCalls = 0
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage(listOf(1, 2), nextToken = "NEXT", headerTotal = 4)
            } else {
                assertEquals("NEXT", token)
                nextCalls++
                if (nextCalls == 1) {
                    throw java.net.SocketTimeoutException("simulated NEXT timeout")
                }
                buildContinuationPage(listOf(3, 4), nextToken = null)
            }
        }

        val lib = YtmLibrary(api(rec))
        val first = lib.likedTracks(offset = 0, limit = 2)
        assertEquals(listOf("ytmusic:track:vid00000001", "ytmusic:track:vid00000002"), first.items.map { it.uri })
        assertEquals(2, first.nextOffset)

        val err = runCatching { lib.likedTracks(offset = 2, limit = 2) }.exceptionOrNull()
        assertNotNull(err, "Expected timeout on first NEXT attempt")
        assertEquals(1, nextCalls)

        val retry = lib.likedTracks(offset = 2, limit = 2)
        assertEquals(2, nextCalls)
        assertEquals(listOf("ytmusic:track:vid00000003", "ytmusic:track:vid00000004"), retry.items.map { it.uri })
        assertEquals(4, retry.total)
        assertNull(retry.nextOffset)
    }

    @Test
    fun `cancellation during browseMore does not burn continuation token on retry`() = runBlocking {
        var nextCalls = 0
        val started = CompletableDeferred<Unit>()
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage(listOf(1, 2), nextToken = "NEXT", headerTotal = 4)
            } else {
                nextCalls++
                if (nextCalls == 1) {
                    started.complete(Unit)
                    Thread.sleep(250)
                }
                buildContinuationPage(listOf(3, 4), nextToken = null)
            }
        }

        val lib = YtmLibrary(api(rec))
        val first = lib.likedTracks(offset = 0, limit = 2)
        assertEquals(2, first.items.size)

        val job = launch(Dispatchers.IO) {
            lib.likedTracks(offset = 2, limit = 2)
        }
        started.await()
        job.cancel()
        job.join()

        val retry = lib.likedTracks(offset = 2, limit = 2)
        assertEquals(listOf("ytmusic:track:vid00000003", "ytmusic:track:vid00000004"), retry.items.map { it.uri })
        assertEquals(4, retry.total)
        assertNull(retry.nextOffset)
    }

    @Test
    fun `header count above exhausted unique songs keeps available count and emits safe diagnostics`() = runTest {
        val uniqueCount = 407
        val dupCount = 20
        val nonSongCount = 5
        val headerTotal = 490
        val allRows = buildList {
            for (i in 0 until uniqueCount) add(songItemJson(i))
            for (i in 0 until dupCount) add(songItemJson(i))
            for (i in 0 until nonSongCount) add(nonSongAlbumItemJson(i))
        }
        val pages = allRows.chunked(20)
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            val pageIdx = token?.removePrefix("PAGE-")?.toInt() ?: 0
            val next = if (pageIdx + 1 < pages.size) "PAGE-${pageIdx + 1}" else null
            val itemsJson = buildList {
                addAll(pages[pageIdx])
                if (next != null) add(continuationItemJson(next))
            }.joinToString(",")
            if (pageIdx == 0) {
                """
                {
                  "contents": { "singleColumnBrowseResultsRenderer": { "tabs": [{ "tabRenderer": { "content": {
                    "sectionListRenderer": { "contents": [{ "musicPlaylistShelfRenderer": { "contents": [$itemsJson] } }] }
                  } } }] } },
                  "header": { "musicResponsiveHeaderRenderer": {
                    "title": { "runs": [{ "text": "Liked music" }] },
                    "secondSubtitle": { "runs": [{ "text": "$headerTotal songs" }] }
                  } }
                }
                """.trimIndent()
            } else {
                """{ "onResponseReceivedActions": [{ "appendContinuationItemsAction": { "continuationItems": [$itemsJson] } }] }"""
            }
        }

        val lib = YtmLibrary(api(rec), maxPages = 50)
        val page = lib.likedTracks(0, 1000)
        assertEquals(uniqueCount, page.items.size)
        assertEquals(uniqueCount, page.total)
        assertNull(page.nextOffset)
        val stats = lib.lastSongPageStats!!
        assertEquals(headerTotal, stats.headerCount)
        assertEquals(uniqueCount, stats.uniqueSongs)
        assertEquals(dupCount, stats.duplicateRows)
        assertEquals(nonSongCount, stats.nonSongRows)
        assertFalse(stats.hasMore)

        val diagnostic = lib.songPageDiagnostic()!!
        assertTrue(diagnostic.contains("headerCount=490"))
        assertTrue(diagnostic.contains("uniqueSongs=407"))
        assertTrue(diagnostic.contains("duplicateRows=20"))
        assertTrue(diagnostic.contains("nonSongRows=5"))
        assertTrue(diagnostic.contains("continuation=false"))
        assertFalse(diagnostic.contains("VLLM"))
        assertFalse(diagnostic.contains("vid"))
        assertFalse(diagnostic.contains("PAGE-"))

        // Same library/session snapshot: the UI count uses the real available songs, not the header.
        assertEquals(uniqueCount, lib.likedCount())
    }

    @Test
    fun `small per-call maxPages still finishes more than four pages sequentially`() = runTest {
        val pageSize = 1
        val totalTracks = 7
        val pages = (0 until totalTracks).chunked(pageSize)
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage(pages[0], nextToken = "PAGE-1", headerTotal = totalTracks)
            } else {
                val pageIdx = token.removePrefix("PAGE-").toInt()
                val next = if (pageIdx + 1 < pages.size) "PAGE-${pageIdx + 1}" else null
                buildContinuationPage(pages[pageIdx], nextToken = next)
            }
        }
        val lib = YtmLibrary(api(rec), maxPages = 1)
        val collected = ArrayList<String>()
        var offset = 0
        while (collected.size < totalTracks) {
            val p = lib.likedTracks(offset = offset, limit = 1)
            collected += p.items.map { it.uri }
            offset = p.nextOffset ?: break
        }
        assertEquals(totalTracks, collected.size)
        assertEquals(totalTracks, collected.toSet().size)
    }

    @Test
    fun `malformed browseMore response does not partially mutate cursor before retry`() = runTest {
        var nextCalls = 0
        val rec = Recorded { r, _ ->
            val token = r.url.queryParameter("ctoken")
            if (token == null) {
                buildFirstPage(listOf(1, 2), nextToken = "NEXT", headerTotal = 4)
            } else {
                nextCalls++
                if (nextCalls == 1) "{not-valid-json" else buildContinuationPage(listOf(3, 4), nextToken = null)
            }
        }

        val lib = YtmLibrary(api(rec))
        lib.likedTracks(offset = 0, limit = 2)
        assertNotNull(runCatching { lib.likedTracks(offset = 2, limit = 2) }.exceptionOrNull())

        val retry = lib.likedTracks(offset = 2, limit = 2)
        assertEquals(2, nextCalls)
        assertEquals(listOf("ytmusic:track:vid00000003", "ytmusic:track:vid00000004"), retry.items.map { it.uri })
        assertEquals(4, retry.total)
        assertNull(retry.nextOffset)
    }

    @Test
    fun `rowContainerContinuation prefers playlist shelf token over outer section continuation`() {
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "continuations": [{ "nextContinuationData": { "continuation": "OUTER_WRONG" } }],
                          "contents": [{
                            "musicPlaylistShelfRenderer": {
                              "contents": [
                                { "musicResponsiveListItemRenderer": { "unavailable": true } },
                                { "musicResponsiveListItemRenderer": { "unavailable": true } },
                                { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "INNER_SHELF_TOKEN" } } } }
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
        val root = kotlinx.serialization.json.Json.parseToJsonElement(raw)
        assertEquals("INNER_SHELF_TOKEN", YtmParse.rowContainerContinuation(root))
        val parsed = YtmParse.parseRowsDetailed(root)
        assertEquals(2, parsed.rawRows)
        assertEquals(2, parsed.unparsedRows)
    }
}
