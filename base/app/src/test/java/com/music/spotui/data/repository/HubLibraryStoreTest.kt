package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Playlist
import com.bumptech.glide.load.DataSource
import com.music.spotui.data.DataSaverGlide
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.canonicalLibraryCollectionUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HubLibraryStoreTest {

    private class FakeHubLibrarySource : HubLibrarySource {
        var spotifyEntriesFn: suspend ((suspend (List<LibraryEntry>) -> Unit)?) -> Result<List<LibraryEntry>> =
            { Result.success(emptyList()) }
        var spotifyArtistsFn: suspend () -> Result<List<ArtistsModel>> =
            { Result.success(emptyList()) }
        var ytmPlaylistsFn: suspend () -> Result<List<Playlist>> =
            { Result.success(emptyList()) }
        var ytmAlbumsFn: suspend () -> Result<List<Album>> =
            { Result.success(emptyList()) }
        var ytmArtistsFn: suspend () -> Result<List<Artist>> =
            { Result.success(emptyList()) }
        var offlineCompositionsFn: suspend (List<HubLibraryItem>) -> Map<String, CollectionCompositionInput> =
            { emptyMap() }
        var trackedCollections: List<CollectionCompositionInput> = emptyList()
        var downloadedTrackIds: Set<String> = emptySet()
        var openedAtMap: Map<String, Long> = emptyMap()
        val persistedPrefs = HashMap<String, HubLibraryProfilePrefs>()

        override suspend fun fetchSpotifyEntries(
            onPartial: (suspend (List<LibraryEntry>) -> Unit)?,
        ): Result<List<LibraryEntry>> = spotifyEntriesFn(onPartial)

        override suspend fun fetchSpotifyArtists(): Result<List<ArtistsModel>> = spotifyArtistsFn()

        override suspend fun fetchYtmPlaylists(): Result<List<Playlist>> = ytmPlaylistsFn()

        override suspend fun fetchYtmAlbums(): Result<List<Album>> = ytmAlbumsFn()

        override suspend fun fetchYtmArtists(): Result<List<Artist>> = ytmArtistsFn()

        override suspend fun resolveOfflineCompositions(
            items: List<HubLibraryItem>,
        ): Map<String, CollectionCompositionInput> = offlineCompositionsFn(items)

        override fun currentTrackedCollections(): Collection<CollectionCompositionInput> = trackedCollections

        override fun currentDownloadedTrackIds(): Set<String> = downloadedTrackIds

        override fun lastOpenedAt(uri: String): Long = openedAtMap[uri] ?: 0L

        override fun loadProfilePrefs(accountKey: String): HubLibraryProfilePrefs =
            persistedPrefs[accountKey] ?: HubLibraryProfilePrefs()

        override fun saveProfilePrefs(accountKey: String, prefs: HubLibraryProfilePrefs) {
            persistedPrefs[accountKey] = prefs.copy(
                pinnedUris = prefs.pinnedUris?.let { HashSet(it) },
            )
        }
    }

    @After
    fun tearDown() {
        DataSaverGlide.resetDiagnosticsForTests()
    }

    @Test
    fun repeatedFiveOpensSeedImmediatelyWithoutTwoItemFlashAndPreserveKeysSortAndScroll() = runBlocking {
        val account = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyUser = "alice",
            ytmUser = "ytm_alice",
        )
        val accountKey = "true:alice|true:ytm_alice"
        val source = FakeHubLibrarySource()

        val spEntries = (1..120).map { i ->
            LibraryEntry(
                spotifyId = "sp_pl_$i",
                name = "Spotify List $i",
                subtitle = "Плейлист",
                coverUri = "https://img.example/sp_$i.jpg",
                isPlaylist = true,
                uri = "spotify:playlist:sp_pl_$i",
            )
        }
        val spArtists = (1..30).map { i ->
            ArtistsModel(name = "SP Artist $i", coverUri = "https://img.example/spa_$i.jpg", id = "spa_$i")
        }
        val ytmPlaylists = (1..80).map { i ->
            Playlist(
                uri = "ytmusic:playlist:VLyt_pl_$i",
                name = "YTM List $i",
                description = null,
                owner = "You",
                images = listOf(Image("https://img.example/ytp_$i.jpg", 250, 250)),
                trackCount = 10 + i,
            )
        }
        val ytmAlbums = (1..32).map { i ->
            Album(
                uri = "ytmusic:album:yt_al_$i",
                name = "YTM Album $i",
                artists = listOf(ArtistRef("uc_$i", "Album Artist $i")),
                images = listOf(Image("https://img.example/yta_$i.jpg", 250, 250)),
                type = "album",
                releaseDate = "2024",
                trackCount = 12,
            )
        }
        val ytmArtists = (1..20).map { i ->
            Artist(
                uri = "ytmusic:artist:UC_art_$i",
                name = "YTM Artist $i",
                images = listOf(Image("https://img.example/ytar_$i.jpg", 250, 250)),
            )
        }

        val ytmDelay = AtomicInteger(0)
        source.spotifyEntriesFn = { Result.success(spEntries) }
        source.spotifyArtistsFn = { Result.success(spArtists) }
        source.ytmPlaylistsFn = {
            ytmDelay.incrementAndGet()
            Result.success(ytmPlaylists)
        }
        source.ytmAlbumsFn = { Result.success(ytmAlbums) }
        source.ytmArtistsFn = { Result.success(ytmArtists) }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(
                source = source,
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
            )

            // Open #1 (cold start)
            val cold = store.activateAccount(accountKey, account)
            assertEquals(3, cold.items.size)
            assertTrue(cold.loading)
            assertFalse(cold.hasCatalogData)

            store.refresh(accountKey, account)
            val afterFirstLoad = store.state.value
            assertEquals(285, afterFirstLoad.items.size)
            assertFalse(afterFirstLoad.loading)
            assertTrue(afterFirstLoad.hasCatalogData)

            val expectedKeys = afterFirstLoad.items.map { "${it.service}:${it.kind}:${it.uri}" }
            val expectedSorted = HubLibrarySortEngine.arrange(
                items = afterFirstLoad.items,
                facets = HubLibraryFacets(service = ServiceSource.SPOTIFY),
                sort = HubLibrarySort.ALPHABETICAL,
                query = "List 1",
            ).map { it.uri }

            store.saveScrollPosition(accountKey, index = 42, offset = 128)

            // Opens #2..#5: synchronous seed before refresh must retain all 285 items (no "Найдено 2" flash)
            repeat(4) {
                val seeded = store.activateAccount(accountKey, account)
                assertEquals(285, seeded.items.size)
                assertFalse(seeded.loading)
                assertTrue(seeded.hasCatalogData)
                assertEquals(42, seeded.scrollIndex)
                assertEquals(128, seeded.scrollOffset)
                assertEquals(expectedKeys, seeded.items.map { "${it.service}:${it.kind}:${it.uri}" })

                val sortedOnReentry = HubLibrarySortEngine.arrange(
                    items = seeded.items,
                    facets = HubLibraryFacets(service = ServiceSource.SPOTIFY),
                    sort = HubLibrarySort.ALPHABETICAL,
                    query = "List 1",
                ).map { it.uri }
                assertEquals(expectedSorted, sortedOnReentry)

                store.refresh(accountKey, account)
                assertEquals(285, store.state.value.items.size)
            }
            assertEquals(5, ytmDelay.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun slowSingleServiceDoesNotBlockFastServiceAndFailurePreservesCachedData() = runBlocking {
        val account = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyUser = "alice",
            ytmUser = "ytm_alice",
        )
        val accountKey = "true:alice|true:ytm_alice"
        val source = FakeHubLibrarySource()

        val initialSp = listOf(
            LibraryEntry("sp1", "SP Initial", "Плейлист", "", true, uri = "spotify:playlist:sp1"),
        )
        val initialYtm = listOf(
            Playlist("ytmusic:playlist:VLyt1", "YTM Initial", null, "Me", emptyList(), 10),
        )
        source.spotifyEntriesFn = { Result.success(initialSp) }
        source.ytmPlaylistsFn = { Result.success(initialYtm) }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = HubLibraryStoreController(
                source = source,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
            )

            store.activateAccount(accountKey, account)
            store.refresh(accountKey, account)
            assertEquals(5, store.state.value.items.size) // 3 system + sp1 + yt1

            // Refresh #2: Spotify updates immediately; YTM blocks and then fails.
            val ytmGate = CompletableDeferred<Unit>()
            val spotifyApplied = CompletableDeferred<Unit>()
            source.spotifyEntriesFn = {
                Result.success(
                    initialSp + LibraryEntry("sp2", "SP Fresh", "Плейлист", "", true, uri = "spotify:playlist:sp2"),
                )
            }
            source.ytmPlaylistsFn = {
                ytmGate.await()
                Result.failure(IOException("YTM timeout"))
            }
            source.ytmAlbumsFn = { Result.failure(IOException("YTM timeout")) }

            val refreshJob = launch {
                store.refresh(accountKey, account, force = true)
            }

            // Poll briefly until Spotify's fresh item appears while YTM is STILL blocked on ytmGate.
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline) {
                if (store.state.value.items.any { it.id == "sp2" }) {
                    spotifyApplied.complete(Unit)
                    break
                }
                kotlinx.coroutines.delay(10)
            }
            assertTrue("Fast Spotify result must publish before slow YTM completes", spotifyApplied.isCompleted)
            assertTrue("Cached YTM playlist must remain visible while YTM is loading", store.state.value.items.any { it.id == "yt1" })

            // Now let YTM fail -> cached YTM item must still be preserved.
            ytmGate.complete(Unit)
            refreshJob.join()

            val afterYtmFailure = store.state.value
            assertTrue(afterYtmFailure.ytmFailed)
            assertFalse(afterYtmFailure.spotifyFailed)
            assertTrue(afterYtmFailure.items.any { it.id == "sp1" })
            assertTrue(afterYtmFailure.items.any { it.id == "sp2" })
            assertTrue("Failing YTM must not wipe cached YTM items", afterYtmFailure.items.any { it.id == "yt1" })

            // Refresh #3: Spotify fails while YTM recovers with an extra playlist -> Spotify items stay preserved.
            source.spotifyEntriesFn = { Result.failure(IllegalStateException("Spotify 503")) }
            source.spotifyArtistsFn = { Result.failure(IllegalStateException("Spotify 503")) }
            source.ytmPlaylistsFn = {
                Result.success(
                    initialYtm + Playlist("ytmusic:playlist:VLyt2", "YTM Fresh", null, "Me", emptyList(), 5),
                )
            }
            source.ytmAlbumsFn = { Result.success(emptyList()) }

            store.refresh(accountKey, account, force = true)
            val afterSpFailure = store.state.value
            assertTrue(afterSpFailure.spotifyFailed)
            assertFalse(afterSpFailure.ytmFailed)
            assertTrue("Failing Spotify must not wipe cached Spotify items", afterSpFailure.items.any { it.id == "sp1" })
            assertTrue("Failing Spotify must not wipe cached Spotify items", afterSpFailure.items.any { it.id == "sp2" })
            assertTrue(afterSpFailure.items.any { it.id == "yt1" })
            assertTrue(afterSpFailure.items.any { it.id == "yt2" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun offlineCompositionsAndSummariesAreRetainedAcrossReentryAndFilteredCleanly() = runBlocking {
        val account = AccountStatus(spotifyConnected = true, ytmConnected = false, spotifyUser = "alice")
        val accountKey = "true:alice|false:"
        val source = FakeHubLibrarySource()

        val spEntries = listOf(
            LibraryEntry("plFull", "Full Offline", "Плейлист", "", true, uri = "spotify:playlist:plFull"),
            LibraryEntry("alPartial", "Partial Album", "Альбом", "", false, uri = "spotify:album:alPartial"),
        )
        source.spotifyEntriesFn = { Result.success(spEntries) }
        source.offlineCompositionsFn = {
            mapOf(
                "spotify:album:alPartial" to CollectionCompositionInput(
                    canonicalUri = "spotify:album:alPartial",
                    trackIds = listOf("t1", "t2"),
                    isCompleteSnapshot = true,
                    tracked = false,
                ),
            )
        }
        source.trackedCollections = listOf(
            CollectionCompositionInput(
                canonicalUri = "spotify:playlist:plFull",
                trackIds = listOf("t1", "t3"),
                isCompleteSnapshot = true,
                tracked = true,
            ),
        )
        source.downloadedTrackIds = setOf("t1", "t3")

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(
                source = source,
                scope = scope,
                ioDispatcher = Dispatchers.Unconfined,
            )
            store.activateAccount(accountKey, account)
            store.refresh(accountKey, account)

            // Re-enter without running refresh yet: offline summaries and compositions must still be seeded.
            val seeded = store.activateAccount(accountKey, account)
            assertNotNull(seeded.offlineSummaries["spotify:playlist:plFull"])
            assertTrue(seeded.offlineSummaries["spotify:playlist:plFull"]!!.isFullyDownloaded)
            assertNotNull(seeded.offlineSummaries["spotify:album:alPartial"])
            assertTrue(seeded.offlineSummaries["spotify:album:alPartial"]!!.hasAnyFiles)
            assertFalse(seeded.offlineSummaries["spotify:album:alPartial"]!!.isFullyDownloaded)

            val prepared = seeded.items.map { item ->
                val snap = seeded.offlineSummaries[canonicalLibraryCollectionUri(item.uri)]
                if (snap != null) item.withOfflineSnapshot(snap) else item
            }
            val downloadedFiltered = HubLibrarySortEngine.arrange(
                items = prepared,
                facets = HubLibraryFacets(downloadedOnly = true),
                sort = HubLibrarySort.DOWNLOADED_FIRST,
            )
            assertEquals(listOf("spotify:playlist:plFull", "spotify:album:alPartial"), downloadedFiltered.map { it.uri })

            // Removing t3 via updateOfflineInputs updates plFull to partial immediately.
            val updated = store.updateOfflineInputs(
                accountKey = accountKey,
                trackedCollections = source.trackedCollections,
                downloadedTrackIds = setOf("t1"),
            )
            assertFalse(updated.offlineSummaries["spotify:playlist:plFull"]!!.isFullyDownloaded)
            assertTrue(updated.offlineSummaries["spotify:playlist:plFull"]!!.hasAnyFiles)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun accountKeyChangeCancelsStaleAsyncWorkDiscardsLateResultsAndIsolatesAccounts() = runBlocking {
        val acc1 = AccountStatus(spotifyConnected = true, ytmConnected = false, spotifyUser = "alice")
        val acc1Key = "true:alice|false:"
        val acc2 = AccountStatus(spotifyConnected = true, ytmConnected = false, spotifyUser = "bob")
        val acc2Key = "true:bob|false:"

        val source = FakeHubLibrarySource()
        val acc1Started = CompletableDeferred<Unit>()
        val acc1Release = CompletableDeferred<Unit>()
        val acc1Cancelled = AtomicBoolean(false)

        source.spotifyEntriesFn = { _ ->
            if (!acc1Started.isCompleted) {
                acc1Started.complete(Unit)
                try {
                    acc1Release.await()
                } catch (ce: CancellationException) {
                    acc1Cancelled.set(true)
                    throw ce
                }
                // Even if reached, must be discarded because generation/accountKey changed.
                Result.success(listOf(LibraryEntry("alice_secret", "Alice Secret", "Плейлист", "", true)))
            } else {
                Result.success(listOf(LibraryEntry("bob_list", "Bob List", "Плейлист", "", true)))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = HubLibraryStoreController(
                source = source,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
            )

            // Start slow refresh for acc1.
            store.activateAccount(acc1Key, acc1)
            val acc1Job = launch { store.refresh(acc1Key, acc1) }
            acc1Started.await()

            // Switch to acc2 before acc1 completes -> cancels acc1 job & isolates state.
            val acc2Initial = store.activateAccount(acc2Key, acc2)
            assertEquals(acc2Key, acc2Initial.accountKey)
            assertFalse(acc2Initial.items.any { it.id == "alice_secret" })

            acc1Release.complete(Unit)
            acc1Job.join()
            assertTrue("Switching accountKey must cancel previous account refresh", acc1Cancelled.get())

            // Now refresh acc2 and verify Alice's items and offline data never appear under Bob.
            store.refresh(acc2Key, acc2)
            val bobState = store.state.value
            assertEquals(acc2Key, bobState.accountKey)
            assertTrue(bobState.items.any { it.id == "bob_list" })
            assertFalse(bobState.items.any { it.id == "alice_secret" })

            // Verify clearing/isolating offline state when switching away from a populated account.
            store.updateOfflineInputs(
                accountKey = acc2Key,
                trackedCollections = listOf(
                    CollectionCompositionInput("spotify:playlist:bob_list", listOf("t_bob"), true, true),
                ),
                downloadedTrackIds = setOf("t_bob"),
            )
            assertNotNull(store.state.value.offlineSummaries["spotify:playlist:bob_list"])

            val acc3Key = "false:|true:ytm_carol"
            val acc3State = store.activateAccount(
                acc3Key,
                AccountStatus(spotifyConnected = false, ytmConnected = true, ytmUser = "ytm_carol"),
            )
            assertTrue(acc3State.offlineSummaries.isEmpty())
            assertFalse(acc3State.items.any { it.id == "bob_list" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dataSaverGlideDiagnosticsCountsAllDataSourcesFailuresAndResetsViaTestHook() {
        DataSaverGlide.resetDiagnosticsForTests()
        val events = ArrayList<Pair<DataSource?, Boolean>>()
        DataSaverGlide.onDiagnosticEventForTests = { src, ok -> events += src to ok }

        DataSaverGlide.diagnosticsListener.onResourceReady(
            Any(),
            "https://i.scdn.co/image/abc?sig=secret_token",
            null,
            DataSource.MEMORY_CACHE,
            true,
        )
        DataSaverGlide.diagnosticsListener.onResourceReady(
            Any(),
            "https://lh3.googleusercontent.com/cover=w120",
            null,
            DataSource.DATA_DISK_CACHE,
            false,
        )
        DataSaverGlide.diagnosticsListener.onResourceReady(
            Any(),
            "https://lh3.googleusercontent.com/cover2",
            null,
            DataSource.RESOURCE_DISK_CACHE,
            false,
        )
        DataSaverGlide.diagnosticsListener.onResourceReady(
            Any(),
            "https://i.scdn.co/image/remote",
            null,
            DataSource.REMOTE,
            false,
        )
        DataSaverGlide.recordFailure()

        val snap = DataSaverGlide.diagnostics()
        assertEquals(1L, snap.memoryCache)
        assertEquals(1L, snap.dataDiskCache)
        assertEquals(1L, snap.resourceDiskCache)
        assertEquals(1L, snap.remote)
        assertEquals(0L, snap.local)
        assertEquals(1L, snap.failures)
        assertEquals(4L, snap.totalSuccess)
        assertEquals(
            listOf(
                DataSource.MEMORY_CACHE to true,
                DataSource.DATA_DISK_CACHE to true,
                DataSource.RESOURCE_DISK_CACHE to true,
                DataSource.REMOTE to true,
                null to false,
            ),
            events,
        )

        DataSaverGlide.resetDiagnosticsForTests()
        assertEquals(DataSaverGlide.DiagnosticsSnapshot(), DataSaverGlide.diagnostics())
    }

    @Test
    fun sameDisplayNameWithDifferentIdsAcrossSignOutNeverLeaksAndIsolatesBlankIds() = runBlocking {
        val accA = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyUser = "Alex",
            ytmUser = "Alex",
            spotifyAccountId = "sp_id_a",
            ytmAccountKey = "ytm_channel_a",
        )
        val accB = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyUser = "Alex",
            ytmUser = "Alex",
            spotifyAccountId = "sp_id_b",
            ytmAccountKey = "ytm_channel_b",
        )
        val accBlankId = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyUser = "Alex",
            ytmUser = "Alex",
            spotifyAccountId = null,
            ytmAccountKey = "",
        )

        val keyA = buildLibraryIdentityKey(accA)
        val keyB = buildLibraryIdentityKey(accB)
        val keyBlank = buildLibraryIdentityKey(accBlankId)

        assertFalse("Same display name with different IDs must produce distinct keys", keyA == keyB)
        assertFalse("Temporarily blank ID must be isolated from ID-bound bucket A", keyBlank == keyA)
        assertFalse("Temporarily blank ID must be isolated from ID-bound bucket B", keyBlank == keyB)

        val source = FakeHubLibrarySource()
        val lateGate = CompletableDeferred<Unit>()
        val lateStarted = CompletableDeferred<Unit>()
        var mode = "A"
        source.spotifyEntriesFn = {
            when (mode) {
                "A" -> Result.success(
                    listOf(LibraryEntry("a_pl", "A Private List", "Плейлист", "", true, uri = "spotify:playlist:a_pl")),
                )
                "A_SLOW" -> {
                    lateStarted.complete(Unit)
                    lateGate.await()
                    Result.success(
                        listOf(LibraryEntry("a_late", "A Late List", "Плейлист", "", true, uri = "spotify:playlist:a_late")),
                    )
                }
                else -> Result.success(
                    listOf(LibraryEntry("b_pl", "B List", "Плейлист", "", true, uri = "spotify:playlist:b_pl")),
                )
            }
        }
        source.ytmPlaylistsFn = {
            when (mode) {
                "A", "A_SLOW" -> Result.success(
                    listOf(Playlist("ytmusic:playlist:VLa_yt", "A YTM", null, "Alex", emptyList(), 5)),
                )
                else -> Result.success(
                    listOf(Playlist("ytmusic:playlist:VLb_yt", "B YTM", null, "Alex", emptyList(), 7)),
                )
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = HubLibraryStoreController(
                source = source,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
            )

            // Load A and save scroll position
            store.activateAccount(keyA, accA)
            store.refresh(keyA, accA)
            assertTrue(store.state.value.items.any { it.id == "a_pl" })
            store.saveScrollPosition(keyA, index = 17, offset = 64)

            // Normal re-entry for A preserves cached items & scroll position
            val reenteredA = store.activateAccount(keyA, accA)
            assertTrue(reenteredA.items.any { it.id == "a_pl" })
            assertEquals(17, reenteredA.scrollIndex)
            assertEquals(64, reenteredA.scrollOffset)

            // Start a slow refresh for A, then sign out before A finishes
            mode = "A_SLOW"
            val slowAJob = launch { store.refresh(keyA, accA, force = true) }
            lateStarted.await()

            store.clearOnSignOut(spotify = true, ytm = true)
            assertTrue("Sign-out must clear active state immediately", store.state.value.items.isEmpty())

            // Activate B (with same display name "Alex"!) -> must never show A's items even on frame 1
            mode = "B"
            val frame1B = store.activateAccount(keyB, accB)
            assertEquals(keyB, frame1B.accountKey)
            assertFalse("B must never see A's Spotify item on frame 1", frame1B.items.any { it.id == "a_pl" })
            assertFalse("B must never see A's YTM item on frame 1", frame1B.items.any { it.id == "a_yt" })
            assertEquals(0, frame1B.scrollIndex)

            // Release late response from A -> must be discarded
            lateGate.complete(Unit)
            slowAJob.join()
            assertFalse(store.state.value.items.any { it.id == "a_late" })
            assertFalse(store.state.value.items.any { it.id == "a_pl" })

            // Refresh B -> only B's items appear
            store.refresh(keyB, accB)
            val loadedB = store.state.value
            assertTrue(loadedB.items.any { it.id == "b_pl" })
            assertTrue(loadedB.items.any { it.id == "b_yt" })
            assertFalse(loadedB.items.any { it.id == "a_pl" })
            assertFalse(loadedB.items.any { it.id == "a_late" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun perProfilePinsGridAndSortPersistAndIsolateAcrossProfileSwitchAndRestart() = runBlocking {
        val accA = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyAccountId = "sp_a",
            ytmAccountKey = "ytm_a",
        )
        val accB = AccountStatus(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyAccountId = "sp_b",
        )
        val keyA = buildLibraryIdentityKey(accA)
        val keyB = buildLibraryIdentityKey(accB)
        val source = FakeHubLibrarySource()
        source.spotifyEntriesFn = {
            Result.success(
                listOf(
                    LibraryEntry("pl_a1", "Alpha Mix", "Плейлист", "", true, uri = "spotify:playlist:pl_a1"),
                    LibraryEntry("pl_a2", "Beta Mix", "Плейлист", "", true, uri = "spotify:playlist:pl_a2"),
                ),
            )
        }
        source.ytmPlaylistsFn = {
            Result.success(
                listOf(Playlist("ytmusic:playlist:VLyt_1", "YTM Fav", null, "Me", emptyList(), 12)),
            )
        }

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store1 = HubLibraryStoreController(source, scope1, Dispatchers.Unconfined)
            val initA = store1.activateAccount(keyA, accA)
            assertEquals(setOf("spotify:collection:tracks", "ytmusic:collection:liked", "orpheus:collection:downloads"), initA.pinnedUris)
            assertFalse(initA.hasCustomPins)
            assertFalse(initA.isGrid)
            assertEquals(HubLibrarySort.RECENT, initA.sort)

            store1.refresh(keyA, accA)
            store1.togglePin(keyA, "spotify:playlist:pl_a1")
            store1.setGridMode(keyA, true)
            store1.setSort(keyA, HubLibrarySort.ALPHABETICAL)

            val stateA = store1.state.value
            assertTrue(stateA.hasCustomPins)
            assertTrue("spotify:playlist:pl_a1" in stateA.pinnedUris)
            assertTrue(stateA.isGrid)
            assertEquals(HubLibrarySort.ALPHABETICAL, stateA.sort)

            // Switch to profile B: must start with its own defaults (never inherit A's pins/grid/sort)
            val initB = store1.activateAccount(keyB, accB)
            assertEquals(setOf("spotify:collection:tracks", "orpheus:collection:downloads"), initB.pinnedUris)
            assertFalse(initB.hasCustomPins)
            assertFalse(initB.isGrid)
            assertEquals(HubLibrarySort.RECENT, initB.sort)

            store1.setPinned(keyB, "spotify:collection:tracks", pinned = false)
            store1.setPinned(keyB, "orpheus:collection:downloads", pinned = false)
            store1.setSort(keyB, HubLibrarySort.BY_SERVICE)
            assertTrue(store1.state.value.hasCustomPins)
            assertTrue("Unpinning all items must yield empty set", store1.state.value.pinnedUris.isEmpty())
            assertEquals(HubLibrarySort.BY_SERVICE, store1.state.value.sort)
        } finally {
            scope1.cancel()
        }

        // Simulate app restart with a brand-new controller sharing the same persisted prefs
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store2 = HubLibraryStoreController(source, scope2, Dispatchers.Unconfined)
            val restoredA = store2.activateAccount(keyA, accA)
            assertTrue(restoredA.hasCustomPins)
            assertEquals(
                setOf("spotify:collection:tracks", "ytmusic:collection:liked", "orpheus:collection:downloads", "spotify:playlist:pl_a1"),
                restoredA.pinnedUris,
            )
            assertTrue(restoredA.isGrid)
            assertEquals(HubLibrarySort.ALPHABETICAL, restoredA.sort)

            val restoredB = store2.activateAccount(keyB, accB)
            assertTrue("Custom empty pins must NOT revert to defaults on restart", restoredB.hasCustomPins)
            assertTrue(restoredB.pinnedUris.isEmpty())
            assertFalse(restoredB.isGrid)
            assertEquals(HubLibrarySort.BY_SERVICE, restoredB.sort)
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun singleServiceAndZeroResultFilterBehaveCleanly() = runBlocking {
        val ytmOnly = AccountStatus(
            spotifyConnected = false,
            ytmConnected = true,
            ytmAccountKey = "ytm_solo",
        )
        val ytmKey = buildLibraryIdentityKey(ytmOnly)
        val source = FakeHubLibrarySource()
        source.spotifyEntriesFn = {
            Result.success(listOf(LibraryEntry("sp_nope", "Should Not Appear", "Плейлист", "", true)))
        }
        source.ytmPlaylistsFn = {
            Result.success(listOf(Playlist("ytmusic:playlist:VLsolo1", "Solo Mix", null, "Me", emptyList(), 8)))
        }
        source.ytmAlbumsFn = {
            Result.success(
                listOf(
                    Album(
                        uri = "ytmusic:album:yt_al_1",
                        name = "Solo Album",
                        artists = listOf(ArtistRef("uc1", "Artist")),
                        images = emptyList(),
                        type = "album",
                        releaseDate = "2025",
                        trackCount = 9,
                    ),
                ),
            )
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(source, scope, Dispatchers.Unconfined)
            store.activateAccount(ytmKey, ytmOnly)
            store.refresh(ytmKey, ytmOnly)
            val items = store.state.value.items
            assertTrue(items.filterNot { it.isSystemDownloads }.all { it.service == ServiceSource.YTM })
            assertEquals(setOf("ytmusic:collection:liked", "orpheus:collection:downloads"), store.state.value.pinnedUris)
            assertEquals(4, items.size) // liked + downloads + Solo Mix + Solo Album

            // Filtering by disconnected service yields zero results
            assertTrue(
                HubLibrarySortEngine.arrange(
                    items = items,
                    facets = HubLibraryFacets(service = ServiceSource.SPOTIFY),
                    sort = HubLibrarySort.RECENT,
                ).isEmpty(),
            )
            // Filtering by downloaded when no files exist yields zero results
            assertTrue(
                HubLibrarySortEngine.arrange(
                    items = items,
                    facets = HubLibraryFacets(downloadedOnly = true),
                    sort = HubLibrarySort.RECENT,
                ).isEmpty(),
            )
            // Combining kind + non-matching query yields zero results
            assertTrue(
                HubLibrarySortEngine.arrange(
                    items = items,
                    facets = HubLibraryFacets(service = ServiceSource.YTM, kind = HubLibraryKind.ARTIST),
                    sort = HubLibrarySort.ALPHABETICAL,
                    query = "missing",
                ).isEmpty(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun downloadedFilterIncludesOnlyReadableOfflineCopiesAndUpdatesWhenRemoved() = runBlocking {
        val acc = AccountStatus(spotifyConnected = true, ytmConnected = false, spotifyAccountId = "sp_dl")
        val key = buildLibraryIdentityKey(acc)
        val source = FakeHubLibrarySource()
        source.spotifyEntriesFn = {
            Result.success(
                listOf(
                    LibraryEntry("pl1", "Saved List", "Плейлист", "", true, uri = "spotify:playlist:pl1"),
                    LibraryEntry("pl2", "Missing Copy List", "Плейлист", "", true, uri = "spotify:playlist:pl2"),
                ),
            )
        }
        source.trackedCollections = listOf(
            CollectionCompositionInput("spotify:playlist:pl1", listOf("t_ok"), true, true),
            CollectionCompositionInput("spotify:playlist:pl2", listOf("t_missing"), true, true),
        )
        // Only t_ok is really readable; t_missing is absent from readable IDs
        source.downloadedTrackIds = setOf("t_ok")

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(source, scope, Dispatchers.Unconfined)
            store.activateAccount(key, acc)
            store.refresh(key, acc)

            fun downloadedUris(): List<String> {
                val cur = store.state.value
                val prepared = cur.items.map { item ->
                    val snap = cur.offlineSummaries[canonicalLibraryCollectionUri(item.uri)]
                    if (snap != null) item.withOfflineSnapshot(snap) else item
                }
                return HubLibrarySortEngine.arrange(
                    items = prepared,
                    facets = HubLibraryFacets(downloadedOnly = true),
                    sort = cur.sort,
                ).map { it.uri }
            }

            assertEquals(listOf("spotify:playlist:pl1"), downloadedUris())

            // Simulate the last readable file disappearing on disk
            store.updateOfflineInputs(key, source.trackedCollections, emptySet())
            assertTrue(downloadedUris().isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
