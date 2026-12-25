package com.music.spotui.di

import android.app.Application
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.ui.repository.AppRepository

/** Manual replacement for Spotui's Hilt graph: app-wide singletons. */
object Graph {
    lateinit var app: Application
        private set

    val isInitialized: Boolean get() = ::app.isInitialized

    fun init(application: Application) {
        app = application
        // The data saver first: on a metered network with it on, nothing may go out, not even the page.
        com.music.spotui.data.DataSaver.init(application)
        // The Spotify session: hidden Web Player + API (operation hashes refresh themselves).
        MyspotiRuntime.start(application, loadPage = !com.music.spotui.data.DataSaver.active)
        com.music.spotui.data.local.ListenHistory.init(application)
        // YouTube Music session (SAPISID WebView cookies) & unified account repository.
        YtmSessionManager.init(application)
        com.music.spotui.data.repository.AccountRepository.init(application)
        // The streaming quality the user chose, set on the player at every page load.
        com.music.spotui.data.preferences.applyStreamingQuality(application)
        // The crossfade length (0 = off), in the player from the first song on.
        com.music.spotui.data.preferences.applyCrossfade(com.music.spotui.data.preferences.getCrossfadeSeconds(application))
        // Sync unified EQ (per-device profiles + system DynamicsProcessing for Spotify WebView when LocalPlayer is inactive).
        val loudnessNormOn = com.music.spotui.data.preferences.isLoudnessNorm(application)
        LoudnessNorm.enabled = loudnessNormOn
        com.music.spotui.data.preferences.LoudnessNormPref.sync(loudnessNormOn)
        com.music.spotui.data.preferences.EqualizerPref.init(application)
        SystemEqBridge.sync(localActive = LocalPlayer.active.value)
        com.music.spotui.ai.DjGatewayPrefs.reload(application)
        // Downloaded songs (private storage), and the downloads left unfinished last time.
        com.music.spotui.data.offline.OfflineStore.init(application)
        com.music.spotui.data.offline.OfflineCollections.init(application)
        SongPlayer.startLibraryOutbox(application)
        com.music.spotui.data.offline.OfflineCollections.refreshAll(application)
        com.music.spotui.data.local.LocalPlaylists.init(application)
        com.music.spotui.data.local.LibraryOrder.init(application)
        runCatching { com.music.spotui.data.DataSaverGlide.install(application) }
        // Background cleanup of deprecated waveform96 scrubber cache (never touches AutoMix or downloads).
        Thread {
            runCatching { java.io.File(application.cacheDir, "waveform96").deleteRecursively() }
        }.apply { isDaemon = true; name = "cleanup-waveform96" }.start()
        com.music.spotui.data.offline.OfflineDownloader.resumePending()
        // Episodes have their own queue and their own file: resumed the same way.
        com.music.spotui.data.offline.PodcastDownloader.resumePending()
        // Installed extensions: each enabled one loads in its own sandbox, off the main thread.
        com.music.spotui.extensions.Extensions.init(application)
        // Non-blocking background auto-registration with the public sources gateway (never blocks UI/playback).
        com.music.spotui.extensions.GatewayAuthManager.ensureRegisteredAsync(application)
        // Live Radio: its own setting and favorites file (see com.music.spotui.radio).
        com.music.spotui.radio.RadioFeaturePref.init(application)
        com.music.spotui.radio.RadioFavoritesStore.init(application)
        // SponsorBlock for podcasts: idle until turned on in the settings.
        com.music.spotui.podcast.SponsorSkip.init()
    }

    val api: Api by lazy { Api(app) }
    val repository: AppRepository by lazy { AppRepository(api) }
    val currentSongState: CurrentSongState by lazy { CurrentSongState() }
}
