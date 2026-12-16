package com.music.spotui.ui.tv

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.screens.SmartShuffle
import com.music.spotui.ui.screens.nowPlayingSong
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Repeat modes, as [SongPlayer.repeatMode] reports them. */
internal object TvRepeat {
    const val OFF = 0
    const val ALL = 1
    const val ONE = 2
    const val ONCE = 3
}

/**
 * What the TV player draws, with no engine behind it. [positionMs] is a provider: the
 * scrubber and the time labels call it every frame, so the screen does not recompose for it.
 */
@Immutable
internal data class TvPlayerState(
    val title: String = "",
    val artist: String = "",
    val trackId: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: () -> Long = { 0L },
    val durationMs: Long = 0L,
    val seekLengthMs: (() -> Long)? = null,
    val shuffle: Boolean = false,
    val smart: Boolean = false,
    val repeatMode: Int = TvRepeat.OFF,
    val liked: Boolean = false,
    val isEpisode: Boolean = false,
    val explicit: Boolean = false,
    val adPlaying: Boolean = false,
    val contextName: String = "",
    val deviceName: String? = null,
    val song: SongsModel? = null,
    val blend: com.music.spotui.ui.components.SongBlend? = null,
    val mixCue: com.music.spotui.di.LocalPlayer.MixCue? = null,
    val mixPulse: com.music.spotui.ui.components.MixPulse? = null,
)

@Stable
internal class TvPlayerActions(
    val playPause: () -> Unit = {},
    val next: () -> Unit = {},
    val previous: () -> Unit = {},
    val seekTo: (Long) -> Unit = {},
    val toggleShuffle: () -> Unit = {},
    val cycleRepeat: () -> Unit = {},
    val toggleLike: () -> Unit = {},
    val openAlbum: () -> Unit = {},
    val openArtist: () -> Unit = {},
    val openArtistRef: (app.myspoti.api.ArtistRef) -> Unit = {},
    val close: () -> Unit = {},
)

@Immutable
internal data class TvPlayerBridge(val state: TvPlayerState, val actions: TvPlayerActions)

@Composable
internal fun rememberTvPlayer(navController: NavController): TvPlayerBridge {
    val vm: PlayerViewModel = viewModel()
    val context = LocalContext.current
    val np by SongPlayer.nowPlaying
    val title = vm.currentSongTitle.value
    val singer = vm.currentSongSinger.value
    val cover = vm.currentSongCoverUri.value
    val album = vm.currentSongAlbum.value
    val playing = vm.currentSongPlayingState.value
    val songId = vm.currentSongId.value
    val liked = vm.likeState.value
    val shuffle = vm.shuffleState.value
    val smart = SmartShuffle.on.value != null && SmartShuffle.on.value == np.contextUri
    val smartScope = rememberCoroutineScope()
    val repeat = SongPlayer.repeatMode.value
    val buffering = SongPlayer.isBuffering
    val adPlaying = SongPlayer.adPlaying
    val episode = SongPlayer.isEpisode
    val device = SongPlayer.activeDevice.value?.name

    var duration by remember { mutableLongStateOf(SongPlayer.getDuration()) }
    LaunchedEffect(songId, np.uri) {
        while (true) {
            val d = SongPlayer.getDuration()
            if (d != duration) duration = d
            delay(if (d > 0L) 1_500L else 300L)
        }
    }

    val blend = com.music.spotui.ui.components.rememberSongBlend()
    val outgoing = blend?.takeIf { it.outgoingWords }
    val mixCue = com.music.spotui.ui.components.rememberMixCue()
    val mixPulse = com.music.spotui.ui.components.rememberMixPulse(mixCue)
    val ytmTrackId = (if (com.music.spotui.di.LocalPlayer.active.value) {
        com.music.spotui.di.LocalPlayer.ytmVideoIdOf(com.music.spotui.di.LocalPlayer.current())
    } else null)?.let { "ytmusic:track:$it" }
        ?: np.uri.takeIf { it.startsWith("ytmusic:track:") }
    val state = TvPlayerState(
        title = outgoing?.song?.title ?: title,
        artist = outgoing?.song?.artist ?: singer,
        trackId = ytmTrackId ?: com.music.spotui.ui.viewmodel.confirmedTrackIdForDisplay(np.uri, songId),
        album = album,
        coverUrl = app.myspoti.host.android.Covers.large(cover),
        playing = playing,
        buffering = buffering,
        positionMs = remember(outgoing) { outgoing?.let { o -> { o.positionMs() } } ?: { SongPlayer.getCurrentPosition() } },
        durationMs = outgoing?.song?.durationMs ?: duration,
        seekLengthMs = SongPlayer::getDuration,
        shuffle = shuffle,
        smart = smart,
        repeatMode = repeat,
        liked = liked,
        isEpisode = episode,
        explicit = np.explicit,
        adPlaying = adPlaying,
        contextName = np.contextName.ifBlank { SongPlayer.knownContextName(np.contextUri) }.ifBlank { album },
        deviceName = device,
        song = if (title.isBlank()) null else nowPlayingSong(vm),
        blend = blend,
        mixCue = mixCue,
        mixPulse = mixPulse,
    )

    val actions = remember(vm, navController) {
        TvPlayerActions(
            playPause = {
                val nowPlaying = vm.currentSongPlayingState.value
                if (nowPlaying) SongPlayer.pause() else SongPlayer.play()
                vm.updateSongState(
                    vm.currentSongCoverUri.value,
                    vm.currentSongTitle.value,
                    vm.currentSongSinger.value,
                    !nowPlaying,
                    vm.currentSongId.value,
                    vm.currentSongIndex.value,
                    vm.currentSongAlbum.value,
                )
            },
            next = { SongPlayer.swipeNext() },
            previous = { SongPlayer.previous() },
            seekTo = { SongPlayer.seekTo(it) },
            toggleShuffle = {
                val ctx = SongPlayer.nowPlaying.value.contextUri
                when {
                    SmartShuffle.on.value != null && SmartShuffle.on.value == ctx -> { SmartShuffle.on.value = null; vm.updateShuffleState(false) }
                    vm.shuffleState.value && SmartShuffle.canPlay(ctx) -> {
                        SmartShuffle.on.value = ctx
                        Toast.makeText(context, context.getString(R.string.smart_shuffle_on), Toast.LENGTH_SHORT).show()
                        smartScope.launch {
                            if (!SmartShuffle.startFor(ctx, SongPlayer.currentTrackId)) {
                                SmartShuffle.on.value = null
                                Toast.makeText(context, context.getString(R.string.page_load_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    else -> vm.updateShuffleState(!vm.shuffleState.value)
                }
            },
            cycleRepeat = { SongPlayer.cycleRepeat() },
            toggleLike = {
                val on = !vm.likeState.value
                vm.updateLikeState(on)
                if (on) Toast.makeText(context, context.getString(R.string.tv_added_to_liked), Toast.LENGTH_SHORT).show()
            },
            openAlbum = {
                com.music.spotui.ui.screens.openNowPlayingAlbum(vm, vm.currentSongSinger.value, smartScope) { navController.navigate(it) }
            },
            openArtist = {
                val trackKey = (if (com.music.spotui.di.LocalPlayer.active.value) {
                    com.music.spotui.di.LocalPlayer.ytmVideoIdOf(com.music.spotui.di.LocalPlayer.current())
                } else null)?.let { "ytmusic:track:$it" }
                    ?: np.uri.takeIf { it.startsWith("ytmusic:track:") }
                    ?: SongPlayer.currentTrackId
                vm.goToArtist(trackKey, vm.currentSongSinger.value) { route -> navController.navigate(route) }
            },
            openArtistRef = { a -> navController.navigate(com.music.spotui.ui.components.ArtistChooser.routeOf(a)) },
            close = { PlayerSheet.close() },
        )
    }
    return TvPlayerBridge(state, actions)
}
