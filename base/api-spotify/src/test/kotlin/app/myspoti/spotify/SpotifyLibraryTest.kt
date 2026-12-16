package app.myspoti.spotify

import app.myspoti.api.LibraryFilter
import app.myspoti.api.LibrarySort
import app.myspoti.api.MediaKind
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import app.myspoti.spotify.gql.Gql
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** A host that never answers: the library reads do not go through the bridge. */
private class SilentHost : BridgeHost {
    override val messages: Flow<String> = MutableSharedFlow(extraBufferCapacity = 1)
    override suspend fun evaluate(script: String) {}
}

/** Answers every bridge call with [reply] and keeps every request it was sent. */
private class AnswerHost(val reply: (String, JsonObject) -> JsonElement) : BridgeHost {
    val calls = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override suspend fun evaluate(script: String) {
        val m = Regex("""Orpheus\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
        val method = m.groupValues[2]
        val args = Bridge.json.parseToJsonElement(m.groupValues[3]).jsonObject
        calls += method to args
        val value = reply(method, args)
        messages.emit("""{"type":"result","id":${m.groupValues[1]},"ok":true,"value":$value}""")
    }
}

/** Records each GraphQL request's variables and answers with [respond]. */
private class LibraryGql(val respond: (JsonObject) -> JsonElement) : Gql {
    val filters = mutableListOf<List<String>>()
    override suspend fun query(name: String, variables: JsonObject): JsonElement {
        filters += variables["filters"]!!.jsonArray.map { it.jsonPrimitive.content }
        return respond(variables)
    }
}

/**
 * A libraryV3 answer: [offered] are the account's filter ids; [shows] the show rows, unless the
 * request asked for a filter other than [acceptedFilter] (then the server answers no rows at all).
 */
private fun libraryAnswer(
    variables: JsonObject,
    offered: List<String>,
    acceptedFilter: String?,
    shows: List<String>,
    includeTotal: Boolean = true,
): JsonElement {
    val filters = variables["filters"]!!.jsonArray.map { it.jsonPrimitive.content }
    val asked = filters.firstOrNull()
    val answersRows = asked == null || asked == acceptedFilter
    val offeredJson = offered.joinToString(",") { """{"id":"$it","name":"$it"}""" }
    val rows = if (!answersRows) "" else shows.joinToString(",") { uri ->
        """{"addedAt":{"isoString":"2026-01-01T00:00:00Z"},"depth":0,"pinned":false,"item":{"__typename":"PodcastResponseWrapper",
          "_uri":"$uri","data":{"__typename":"Podcast","uri":"$uri","name":"Show ${uri.substringAfterLast(':')}",
          "publisher":{"name":"Publisher"},"coverArt":{"sources":[]}}}}"""
    }
    val total = if (includeTotal) ""","totalCount":${if (answersRows) shows.size else 0}""" else ""
    return Bridge.json.parseToJsonElement("""{"data":{"me":{"libraryV3":{"__typename":"LibraryPage",
        "availableFilters":[$offeredJson],"items":[$rows]$total}}}}""")
}

class SpotifyLibraryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach fun stop() = scope.cancel()

    @Test fun `the shows filter is the id the account is offered`() {
        assertEquals("Podcasts", podcastFilterId(listOf("Playlists", "Artists", "Albums")))
        assertEquals("Podcasts & Shows", podcastFilterId(listOf("Playlists", "Podcasts & Shows", "Artists")))
        assertEquals("Shows", podcastFilterId(listOf("Playlists", "Shows")))
        assertEquals("Podcasts", podcastFilterId(emptyList()))
    }

    @Test fun `the podcasts chip reads the shows under the offered id`() {
        val gql = LibraryGql { v -> libraryAnswer(v, listOf("Playlists", "Podcasts & Shows"), "Podcasts & Shows", listOf("spotify:show:s1", "spotify:show:s2")) }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        val page = kotlinx.coroutines.runBlocking {
            library.items(LibraryFilter.PODCASTS, LibrarySort.RECENTS, null, 0, 50)
        }
        // One short read to learn the offered ids, then the filtered list.
        assertEquals(listOf(emptyList(), listOf("Podcasts & Shows")), gql.filters)
        assertEquals(listOf("spotify:show:s1", "spotify:show:s2"), page.items.map { it.uri })
        assertEquals(setOf(MediaKind.SHOW), page.items.map { it.kind }.toSet())
    }

    @Test fun `an account without a shows filter keeps the default id`() {
        val gql = LibraryGql { v -> libraryAnswer(v, listOf("Playlists", "Artists"), "Podcasts", emptyList()) }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        kotlinx.coroutines.runBlocking { library.items(LibraryFilter.PODCASTS, LibrarySort.RECENTS, null, 0, 50) }
        assertEquals(listOf(emptyList(), listOf("Podcasts")), gql.filters)
    }

    private fun runBridge(reply: (String, JsonObject) -> JsonElement, block: suspend (AnswerHost, Bridge) -> Unit) = runBlocking {
        val host = AnswerHost(reply)
        val bridge = Bridge(host, scope)
        host.messages.subscriptionCount.first { it > 0 }
        block(host, bridge)
    }

    @Test fun `a new account forgets the previous offered filters`() {
        var offered = listOf("Playlists", "Podcasts & Shows")
        var accepted = "Podcasts & Shows"
        val gql = LibraryGql { v -> libraryAnswer(v, offered, accepted, listOf("spotify:show:s1")) }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        runBlocking {
            library.items(LibraryFilter.PODCASTS, LibrarySort.RECENTS, null, 0, 50)
            library.forgetOfferedFilters()
            offered = listOf("Playlists", "Shows")
            accepted = "Shows"
            library.items(LibraryFilter.PODCASTS, LibrarySort.RECENTS, null, 0, 50)
        }
        assertEquals(listOf(emptyList(), listOf("Podcasts & Shows"), emptyList(), listOf("Shows")), gql.filters)
    }

    @Test fun `a stale library answer does not restore the previous account filters`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val seen = mutableListOf<List<String>>()
        val gql = object : Gql {
            override suspend fun query(name: String, variables: JsonObject): JsonElement {
                val filters = variables["filters"]!!.jsonArray.map { it.jsonPrimitive.content }
                seen += filters
                if (filters.isEmpty() && seen.count { it.isEmpty() } == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                return libraryAnswer(variables, listOf("Playlists", "Podcasts & Shows"), "Podcasts & Shows", listOf("spotify:show:s1"))
            }
        }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        val job = launch(Dispatchers.Default) {
            library.items(LibraryFilter.PODCASTS, LibrarySort.RECENTS, null, 0, 50)
        }
        entered.await()
        library.forgetOfferedFilters()
        release.complete(Unit)
        job.join()
        assertFalse(seen.any { it == listOf("Podcasts & Shows") }, "stale filters were reused: $seen")
    }

    @Test fun `rootlist contains failure is not reported as not saved`() = runBridge({ _, _ -> JsonNull }) { _, bridge ->
        val library = SpotifyLibrary(bridge, LibraryGql { error("no graphql expected") })
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { library.contains(listOf("spotify:playlist:p1")) }
        }
        assertTrue(error.message!!.contains("RootlistAPI.contains"), error.message)
    }

    @Test fun `short rootlist contains answer is rejected`() = runBridge({ _, _ -> Bridge.json.parseToJsonElement("[]") }) { _, bridge ->
        val library = SpotifyLibrary(bridge, LibraryGql { error("no graphql expected") })
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { library.contains(listOf("spotify:playlist:p1", "spotify:playlist:p2")) }
        }
        assertTrue(error.message!!.contains("expected 2, got 0"), error.message)
    }

    @Test fun `malformed library contains flag is rejected`() = runBridge({ _, _ -> Bridge.json.parseToJsonElement("[1]") }) { _, bridge ->
        val library = SpotifyLibrary(bridge, LibraryGql { error("no graphql expected") })
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { library.contains(listOf("spotify:track:t1")) }
        }
        assertTrue(error.message!!.contains("malformed flag"), error.message)
    }

    @Test fun `library writes are chunked and announce one change`() = runBridge({ _, _ -> JsonNull }) { host, bridge ->
        val library = SpotifyLibrary(bridge, LibraryGql { error("no graphql expected") })
        val changes = AtomicInteger(0)
        runBlocking {
            val job = launch(Dispatchers.Unconfined) { library.changes.collect { changes.incrementAndGet() } }
            library.add((1..101).map { "spotify:track:$it" })
            delay(20)
            job.cancel()
        }
        val adds = host.calls.filter { it.first == "library.add" }
        assertEquals(listOf(50, 50, 1), adds.map { it.second["uris"]!!.jsonArray.size })
        assertEquals(1, changes.get())
    }

    @Test fun `a failed write chunk does not announce a change`() {
        var adds = 0
        val host = AnswerHost { method, _ ->
            if (method == "library.remove" && ++adds == 2) throw IllegalStateException("middle batch failed")
            JsonNull
        }
        val bridge = Bridge(host, scope)
        val library = SpotifyLibrary(bridge, LibraryGql { error("no graphql expected") })
        val changes = AtomicInteger(0)
        runBlocking {
            host.messages.subscriptionCount.first { it > 0 }
            val job = launch(Dispatchers.Unconfined) { library.changes.collect { changes.incrementAndGet() } }
            runCatching { library.remove((1..101).map { "spotify:track:$it" }) }
            job.cancel()
        }
        assertEquals(2, adds)
        assertEquals(0, changes.get())
    }

    @Test fun `missing totalCount still offers the next page`() = runBlocking {
        val gql = LibraryGql { v -> libraryAnswer(v, listOf("Playlists"), null, listOf("spotify:show:s1", "spotify:show:s2"), includeTotal = false) }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        val page = library.items(LibraryFilter.ALL, LibrarySort.RECENTS, null, 0, 50)
        assertEquals(2, page.items.size)
        assertEquals(2, page.nextOffset)
    }

    @Test fun `missing totalCount keeps liked tracks paginating`() = runBlocking {
        val gql = object : Gql {
            override suspend fun query(name: String, variables: JsonObject): JsonElement = Bridge.json.parseToJsonElement(
                """{"data":{"me":{"library":{"tracks":{"items":[
                    {"track":{"data":{"uri":"spotify:track:t1","name":"One"}}}
                ]}}}}}"""
            )
        }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        val page = library.likedTracks(0, 50)
        assertEquals(listOf("spotify:track:t1"), page.items.map { it.track.uri })
        assertEquals(1, page.nextOffset)
    }

    @Test fun `malformed liked rows are skipped without dropping other rows`() = runBlocking {
        val gql = object : Gql {
            override suspend fun query(name: String, variables: JsonObject): JsonElement = Bridge.json.parseToJsonElement(
                """{"data":{"me":{"library":{"tracks":{"totalCount":4,"items":[
                    {"track":{"data":{"uri":"spotify:track:ok","name":"Ok"}}},
                    {"track":{"_uri":"spotify:track:fallback","data":null}},
                    {"track":{"data":null}},
                    {"track":{"data":"oops","_uri":"spotify:track:str"}}
                ]}}}}}"""
            )
        }
        val library = SpotifyLibrary(Bridge(SilentHost(), scope), gql)
        val page = library.likedTracks(0, 50)
        assertEquals(listOf("spotify:track:ok", "spotify:track:fallback", "spotify:track:str"), page.items.map { it.track.uri })
    }
}
