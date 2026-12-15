package com.music.spotui

import androidx.compose.ui.graphics.Color
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.MediaKind
import app.myspoti.api.RecentEntry
import app.myspoti.api.RecentItem
import app.myspoti.api.Track
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.AutoBrowser
import com.music.spotui.ui.components.hubSheetColor
import com.music.spotui.ui.components.isOwnPlaylist
import com.music.spotui.ui.components.isSystemEqAvailableForMenu
import com.music.spotui.ui.components.parseYtmUpNextTracks
import com.music.spotui.ui.components.resolveCreatePlaylistTarget
import com.music.spotui.ui.components.resolvePlaylistMenuCapabilities
import com.music.spotui.ui.components.resolveTrackMenuCapabilities
import com.music.spotui.ui.components.shouldShowEqualizerShortcut
import com.music.spotui.ui.navigation.Routes
import app.myspoti.engine.R
import com.music.spotui.data.repository.CrossServiceFeatures
import com.music.spotui.ui.screens.SettingsSearch
import com.music.spotui.ui.screens.historyCardDestination
import com.music.spotui.ui.screens.mergeConfirmedMusicHistory
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class P1P2FixesTest {

    // ── 1. YTM Track Actions & Equalizer shortcut ──

    @Test
    fun ytmTrackMenuNeverUsesEmptySpotifyUriAndRoutesYtmRadioAndArtist() {
        val ytmSong = SongsModel(
            id = 1,
            title = "Idol",
            album = "THE BOOK 3",
            singer = "YOASOBI",
            coverUri = "https://img/cover.jpg",
            url = "ytmusic:track:ZRtdQ81jPUQ|set123",
            spotifyTrackId = "",
            durationMs = 213_000,
        )
        val caps = resolveTrackMenuCapabilities(
            song = ytmSong,
            spotifyConnected = false,
            isRadio = false,
        )

        assertTrue(caps.isYtm)
        assertEquals("ZRtdQ81jPUQ", caps.ytmVideoId)
        assertEquals("ytmusic:track:ZRtdQ81jPUQ", caps.canonicalUri)
        assertEquals("ytmusic:track:ZRtdQ81jPUQ", caps.artistLookupTrackId)
        assertEquals("ytmusic:track:ZRtdQ81jPUQ", caps.extensionUri)
        assertTrue(caps.useYtmRadio)
        assertFalse(caps.useSpotifyRadio)
        assertFalse(caps.showSpotifyCredits)
        assertFalse(caps.showSpotifyTasteActions)
        assertFalse("Must never emit empty spotify:track: URI", caps.canonicalUri.startsWith("spotify:track:"))
    }

    @Test
    fun spotifyTrackMenuPreservesFullSpotifyActions() {
        val spSong = SongsModel(
            id = 2,
            title = "Nightcall",
            album = "OutRun",
            singer = "Kavinsky",
            coverUri = "https://img/sp.jpg",
            url = "spotify:track:0U0ldCRmgCqhVvD6ksG63j",
            spotifyTrackId = "0U0ldCRmgCqhVvD6ksG63j",
            durationMs = 258_000,
        )
        val caps = resolveTrackMenuCapabilities(
            song = spSong,
            spotifyConnected = true,
            isRadio = false,
        )

        assertFalse(caps.isYtm)
        assertEquals("spotify:track:0U0ldCRmgCqhVvD6ksG63j", caps.canonicalUri)
        assertEquals("0U0ldCRmgCqhVvD6ksG63j", caps.artistLookupTrackId)
        assertEquals("spotify:track:0U0ldCRmgCqhVvD6ksG63j", caps.extensionUri)
        assertTrue(caps.useSpotifyRadio)
        assertFalse(caps.useYtmRadio)
        assertTrue(caps.showSpotifyCredits)
        assertTrue(caps.showSpotifyTasteActions)
    }

    @Test
    fun parseYtmUpNextTracksExtractsQueueExcludingSeed() {
        val json = Json.parseToJsonElement(
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "musicQueueRenderer": {
                              "content": {
                                "playlistPanelRenderer": {
                                  "contents": [
                                    {
                                      "playlistPanelVideoRenderer": {
                                        "videoId": "seedVideo11",
                                        "title": {"runs": [{"text": "Seed Track"}]},
                                        "longBylineText": {"runs": [{"text": "Seed Artist"}]},
                                        "lengthText": {"runs": [{"text": "3:30"}]}
                                      }
                                    },
                                    {
                                      "playlistPanelVideoRenderer": {
                                        "videoId": "nextVideo22",
                                        "title": {"runs": [{"text": "Radio Followup"}]},
                                        "longBylineText": {"runs": [{"text": "Synth Artist"}]},
                                        "lengthText": {"runs": [{"text": "4:05"}]},
                                        "thumbnail": {"thumbnails": [{"url": "https://img/next.jpg", "width": 300, "height": 300}]}
                                      }
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )

        val tracks = parseYtmUpNextTracks("seedVideo11", json)
        assertEquals(1, tracks.size)
        assertEquals("nextVideo22", tracks[0].id)
        assertEquals("ytmusic:track:nextVideo22", tracks[0].uri)
        assertEquals("Radio Followup", tracks[0].title)
        assertEquals("Synth Artist", tracks[0].artist)
        assertEquals(245_000L, tracks[0].durationMs)
        assertEquals(ServiceSource.YTM, tracks[0].service)
    }

    @Test
    fun equalizerShortcutChecksSystemEqBridgeInSpotifyMode() {
        // LocalPlayer active -> always shown when nowPlaying
        assertTrue(shouldShowEqualizerShortcut(nowPlaying = true, localPlayerActive = true, systemEqAvailable = false))
        // Not nowPlaying -> hidden
        assertFalse(shouldShowEqualizerShortcut(nowPlaying = false, localPlayerActive = true, systemEqAvailable = true))
        // Spotify mode + SystemEqBridge available -> shown!
        assertTrue(shouldShowEqualizerShortcut(nowPlaying = true, localPlayerActive = false, systemEqAvailable = true))
        // Spotify mode + SystemEqBridge unavailable -> hidden!
        assertFalse(shouldShowEqualizerShortcut(nowPlaying = true, localPlayerActive = false, systemEqAvailable = false))

        // Availability helper checks:
        assertTrue(
            isSystemEqAvailableForMenu(
                controllerAttached = true,
                controllerEnabled = true,
                eqEnabled = true,
                loudnessNorm = false,
                hasFlatTuning = false,
                queryHasDynamicsProcessing = { false },
            ),
        )
        assertTrue(
            isSystemEqAvailableForMenu(
                controllerAttached = false,
                controllerEnabled = false,
                eqEnabled = false,
                loudnessNorm = false,
                hasFlatTuning = true,
                queryHasDynamicsProcessing = { true },
            ),
        )
        // EQ is enabled & non-flat, yet controller failed to attach -> must NOT report working!
        assertFalse(
            isSystemEqAvailableForMenu(
                controllerAttached = false,
                controllerEnabled = false,
                eqEnabled = true,
                loudnessNorm = false,
                hasFlatTuning = false,
                queryHasDynamicsProcessing = { true },
            ),
        )
        assertFalse(
            isSystemEqAvailableForMenu(
                controllerAttached = false,
                controllerEnabled = false,
                eqEnabled = false,
                loudnessNorm = false,
                hasFlatTuning = true,
                queryHasDynamicsProcessing = { false },
            ),
        )
    }

    // ── 2. Hub History Screen ──

    @Test
    fun hubHistoryCardAlwaysOpensRecentlyPlayedScreenForAllProfiles() {
        assertEquals(Routes.Recent.route, historyCardDestination(AccountStatus(spotifyConnected = false, ytmConnected = true)))
        assertEquals(Routes.Recent.route, historyCardDestination(AccountStatus(spotifyConnected = true, ytmConnected = false)))
        assertEquals(Routes.Recent.route, historyCardDestination(AccountStatus(spotifyConnected = true, ytmConnected = true)))
        assertEquals(Routes.Recent.route, historyCardDestination(AccountStatus(spotifyConnected = false, ytmConnected = false)))
    }

    @Test
    fun mergedHistoryExcludesPodcastsAndDeduplicatesConfirmedMusicAcrossServices() {
        val now = 1_700_000_000_000L
        val spotifyRecents = listOf(
            // Confirmed Spotify music track
            RecentEntry(
                item = RecentItem("spotify:track:sp1", MediaKind.TRACK, "Nightcall", "Kavinsky", listOf(Image("https://img/sp1", 300, 300)), playedAtMs = now),
                music = true,
            ),
            // Podcast episode -> MUST be excluded!
            RecentEntry(
                item = RecentItem("spotify:episode:ep1", MediaKind.EPISODE, "Tech Talk", "Host", emptyList(), playedAtMs = now - 10_000L),
                music = false,
            ),
            // Playlist entry without track -> NOT a confirmed listen, MUST be excluded!
            RecentEntry(
                item = RecentItem("spotify:playlist:pl1", MediaKind.PLAYLIST, "Opened Playlist", "User", emptyList(), playedAtMs = now - 20_000L),
                music = true,
            ),
        )
        val ytmHistory = listOf(
            // YTM track also recorded locally in ListenHistory -> should dedupe to 1 item
            Track(
                uri = "ytmusic:track:yt1",
                name = "Idol",
                durationMs = 213_000L,
                artists = listOf(ArtistRef("ytmusic:artist:uc1", "YOASOBI")),
                album = null,
                explicit = false,
                images = listOf(Image("https://img/yt1", 300, 300)),
            ),
            // YTM track only in remote history
            Track(
                uri = "ytmusic:track:yt2",
                name = "Kick Back",
                durationMs = 193_000L,
                artists = listOf(ArtistRef("ytmusic:artist:uc2", "Kenshi Yonezu")),
                album = null,
                explicit = false,
                images = emptyList(),
            ),
        )
        val localListens = listOf(
            // Duplicate of sp1 within 2 minutes -> should NOT duplicate!
            ListenHistory.Listen(
                atMs = now - 60_000L,
                key = "spotify:track:sp1",
                title = "Nightcall",
                artist = "Kavinsky",
                album = "OutRun",
                cover = "https://img/sp1",
                playedMs = 180_000L,
                source = ListenHistory.Source.SPOTIFY,
            ),
            // Local listen of yt1 -> matches YTM history yt1, keeps timestamped record once
            ListenHistory.Listen(
                atMs = now - 3_600_000L,
                key = "ytmusic:track:yt1",
                title = "Idol",
                artist = "YOASOBI",
                album = "",
                cover = "https://img/yt1",
                playedMs = 200_000L,
                source = ListenHistory.Source.LOCAL,
            ),
            // Unconfirmed listen (< 30s) -> MUST be excluded!
            ListenHistory.Listen(
                atMs = now - 7_200_000L,
                key = "spotify:track:short1",
                title = "Too Short",
                artist = "Nobody",
                album = "",
                cover = "",
                playedMs = 12_000L,
                source = ListenHistory.Source.SPOTIFY,
            ),
        )

        val merged = mergeConfirmedMusicHistory(
            spotifyRecents = spotifyRecents,
            ytmHistory = ytmHistory,
            localListens = localListens,
        )

        assertEquals(listOf("Nightcall", "Idol", "Kick Back"), merged.map { it.title })
        assertTrue(merged.none { it.uri.contains("episode") || it.uri.contains("show") || it.uri.contains("playlist") })

        // Empty profile returns empty list cleanly
        assertTrue(mergeConfirmedMusicHistory(emptyList(), emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun mergedHistoryResolvesYtmServiceForSourceYtmWithBareVideoKey() {
        val now = 1_700_000_000_000L
        val localBareYtm = listOf(
            ListenHistory.Listen(
                atMs = now,
                key = "dQw4w9WgXcQ",
                title = "Never Gonna Give You Up",
                artist = "Rick Astley",
                album = "Whenever You Need Somebody",
                cover = "",
                playedMs = 180_000L,
                source = ListenHistory.Source.YTM,
            ),
        )
        val merged = mergeConfirmedMusicHistory(
            spotifyRecents = emptyList(),
            ytmHistory = emptyList(),
            localListens = localBareYtm,
        )
        assertEquals(1, merged.size)
        assertEquals(ServiceSource.YTM, merged[0].service)
        assertEquals("ytmusic:track:dQw4w9WgXcQ", merged[0].uri)
        assertTrue("Expected resolved YTM cover URI", merged[0].coverUri.contains("dQw4w9WgXcQ"))
    }

    // ── 3. Own Playlists & Creation ──

    @Test
    fun playlistOwnershipDistinguishesOwnOtherAndSystemForSpotifyAndYtm() {
        val spOwn = ContextPageModel(uri = "spotify:playlist:sp1", type = "playlist", name = "My SP", coverUri = "", ownerUri = "spotify:user:u1")
        val spOther = ContextPageModel(uri = "spotify:playlist:sp2", type = "playlist", name = "Other SP", coverUri = "", ownerUri = "spotify:user:u2")
        val ytmOwn = ContextPageModel(uri = "ytmusic:playlist:PLmine123", type = "playlist", name = "My YTM", coverUri = "", ownerName = "@Mark")
        val ytmOwnNoAt = ContextPageModel(uri = "ytmusic:playlist:PLmine456", type = "playlist", name = "My YTM 2", coverUri = "", ownerName = "mark")
        val ytmOther = ContextPageModel(uri = "ytmusic:playlist:PLother789", type = "playlist", name = "Someone Else", coverUri = "", ownerName = "OtherCreator")
        val ytmSystem = ContextPageModel(uri = "ytmusic:playlist:RDAMVM123", type = "playlist", name = "My Mix", coverUri = "", ownerName = "@Mark")
        val ytmOfficial = ContextPageModel(uri = "ytmusic:playlist:PLoff123", type = "playlist", name = "Top Hits", coverUri = "", ownerName = "YouTube Music")

        assertTrue(isOwnPlaylist(spOwn, spotifyUserId = "u1", ytmUserName = "@Mark"))
        assertFalse(isOwnPlaylist(spOther, spotifyUserId = "u1", ytmUserName = "@Mark"))
        assertTrue(isOwnPlaylist(ytmOwn, spotifyUserId = null, ytmUserName = "@Mark"))
        assertTrue(isOwnPlaylist(ytmOwnNoAt, spotifyUserId = null, ytmUserName = "@Mark"))
        assertFalse(isOwnPlaylist(ytmOther, spotifyUserId = null, ytmUserName = "@Mark"))
        assertFalse(isOwnPlaylist(ytmSystem, spotifyUserId = null, ytmUserName = "@Mark"))
        assertFalse(isOwnPlaylist(ytmOfficial, spotifyUserId = null, ytmUserName = "@Mark"))

        // Spotify-only mutations must NEVER be enabled for YTM playlists (even own)
        val ytmCaps = resolvePlaylistMenuCapabilities(ytmOwn, isMine = true)
        assertTrue(ytmCaps.isYtm)
        assertTrue(ytmCaps.allowAddSongs)
        assertFalse(ytmCaps.allowSpotifyMutations)

        val ytmOtherCaps = resolvePlaylistMenuCapabilities(ytmOther, isMine = false)
        assertFalse(ytmOtherCaps.allowAddSongs)
        assertFalse(ytmOtherCaps.allowSpotifyMutations)

        val spCaps = resolvePlaylistMenuCapabilities(spOwn, isMine = true)
        assertFalse(spCaps.isYtm)
        assertTrue(spCaps.allowAddSongs)
        assertTrue(spCaps.allowSpotifyMutations)
    }

    @Test
    fun addToPlaylistCreationRoutesProperlyForBothSpotifyAndYtm() {
        val ytmSong = SongsModel(id = 1, title = "Idol", album = "", singer = "YOASOBI", coverUri = "", url = "ytmusic:track:ZRtdQ81jPUQ", spotifyTrackId = "")
        val spSong = SongsModel(id = 2, title = "Nightcall", album = "", singer = "Kavinsky", coverUri = "", url = "spotify:track:sp123", spotifyTrackId = "sp123")

        val ytmTarget = resolveCreatePlaylistTarget(ytmSong, spotifyConnected = false, ytmConnected = true)
        assertNotNull(ytmTarget)
        assertEquals(ServiceSource.YTM, ytmTarget!!.service)
        assertEquals("ZRtdQ81jPUQ", ytmTarget.trackId)

        val spTarget = resolveCreatePlaylistTarget(spSong, spotifyConnected = true, ytmConnected = false)
        assertNotNull(spTarget)
        assertEquals(ServiceSource.SPOTIFY, spTarget!!.service)
        assertEquals("sp123", spTarget.trackId)

        // Disconnected owning service cannot create playlist
        assertNull(resolveCreatePlaylistTarget(ytmSong, spotifyConnected = true, ytmConnected = false))
        assertNull(resolveCreatePlaylistTarget(spSong, spotifyConnected = false, ytmConnected = true))
    }

    // ── 4. Hub Sheet Surfaces (#14121B in Hub, #282828 in Spotify) ──

    @Test
    fun hubSheetColorReplacesSpotifyGreyOnlyInHubMode() {
        assertEquals(Color(0xFF14121B), hubSheetColor(AppMode.HUB))
        assertEquals(Color(0xFF282828), hubSheetColor(AppMode.SPOTIFY))
    }

    // ── 6. Android Auto ──

    @Test
    fun autoBrowserHidesPodcastsWhenDisabledAndHidesUnavailableTabs() {
        assertEquals(
            listOf("home", "library", "downloads"),
            AutoBrowser.rootTabIds(podcastsEnabled = false, spotifyConnected = true),
        )
        assertEquals(
            listOf("home", "library", "podcasts", "downloads"),
            AutoBrowser.rootTabIds(podcastsEnabled = true, spotifyConnected = true),
        )
        assertEquals(
            listOf("downloads"),
            AutoBrowser.rootTabIds(podcastsEnabled = false, spotifyConnected = false),
        )
        assertTrue(AutoBrowser.isPodcastNode("podcasts"))
        assertTrue(AutoBrowser.isPodcastNode("newep"))
        assertTrue(AutoBrowser.isPodcastNode("sh:123"))
        assertFalse(AutoBrowser.isPodcastNode("home"))
        assertFalse(AutoBrowser.isPodcastNode("downloads"))
    }

    // ── 7. Pre-APK Strict Exclusions & Unified Downloads Search ──

    @Test
    fun settingsSearchUsesUnifiedDownloadsEntryWithoutLegacyExtensionsStrings() {
        assertTrue(
            "Legacy settings_extensions_sources_title must be removed from SettingsSearch",
            SettingsSearch.classic.none { it.title == R.string.settings_extensions_sources_title },
        )
        assertTrue(
            "Legacy extensions_row_detail must be removed from SettingsSearch",
            SettingsSearch.classic.none { it.detail == R.string.extensions_row_detail },
        )
        assertTrue(
            "Unified Downloads entry must carry settings_downloads_sources_detail",
            SettingsSearch.classic.any {
                it.title == R.string.settings_group_downloads_sources &&
                    it.detail == R.string.settings_downloads_sources_detail &&
                    it.place == SettingsSearch.GROUP_DOWNLOADS
            },
        )
    }

    @Test
    fun crossServiceFeaturesDoesNotExposePlaylistTransferEntryPoint() {
        val methods = CrossServiceFeatures::class.java.declaredMethods.map { it.name }
        assertFalse("PLAN.MD forbids cross-service playlist transfer", "transferPlaylist" in methods)
    }

    @Test
    fun downloadSourceCheckCompletionHandlesRingBufferCapAndErrorsWithoutFalsePositives() {
        // Before press arrives, unrelated log line shifting indices in a full 300-line buffer must NOT complete check.
        assertFalse(
            com.music.spotui.ui.screens.isDownloadSourceCheckComplete(
                checkInProgress = true,
                logTick = 301L,
                baselineLogTick = 300L,
                lastPressedIdx = 297,
                lastResultIdx = 298,
                baselineResultIdx = 299,
                lastResultLine = "12-15 07:30:00 sources: Qobuz: ok",
                baselineResultLine = "12-15 07:30:00 sources: Qobuz: ok",
                sawCheckPress = false,
                extError = null,
            ),
        )
        // After press was seen, identical result logged within the same second at index 299 completes check.
        assertTrue(
            com.music.spotui.ui.screens.isDownloadSourceCheckComplete(
                checkInProgress = true,
                logTick = 302L,
                baselineLogTick = 300L,
                lastPressedIdx = 298,
                lastResultIdx = 299,
                baselineResultIdx = 299,
                lastResultLine = "12-15 07:30:00 sources: Qobuz: ok",
                baselineResultLine = "12-15 07:30:00 sources: Qobuz: ok",
                sawCheckPress = true,
                extError = null,
            ),
        )
        // Extension error immediately resets spinner.
        assertTrue(
            com.music.spotui.ui.screens.isDownloadSourceCheckComplete(
                checkInProgress = true,
                logTick = 300L,
                baselineLogTick = 300L,
                lastPressedIdx = -1,
                lastResultIdx = -1,
                baselineResultIdx = -1,
                lastResultLine = null,
                baselineResultLine = null,
                sawCheckPress = false,
                extError = "crash",
            ),
        )
    }
}
