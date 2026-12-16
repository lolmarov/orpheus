/*
 * Adapted from Apple Music TV (https://github.com/JObersi10/apple-music-tv), GPL-3.0,
 * android/app/src/main/java/com/applemusicktv/ui/screens/NowPlayingScreen.kt at 7e5c594
 * (NowPlayingScreen, PlayerProgressBar, rememberSmoothProgressMs).
 * Modified for Orpheus, 2026-11.
 *
 * Changes: Orpheus's player state and actions, its mesh backdrop from
 * the cover instead of the beat-driven orbs, its lyrics panel; shuffle, repeat and like on the
 * transport row instead of an options menu; Orpheus's queue panel and Connect devices beside the
 * lyrics; the artist opens its page; no motion cover, sleep timer, live radio, screensaver or
 * full-screen lyrics.
 */
package com.music.spotui.ui.tv

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.compose.rememberNavController
import app.myspoti.engine.R
import com.music.spotui.ui.components.ArtistChooser
import com.music.spotui.ui.look.MeshGradientBackground
import com.music.spotui.ui.look.rememberArtworkColors
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.screens.KeepScreenOnForLyrics
import com.music.spotui.ui.screens.rememberLyricsState
import com.music.spotui.ui.viewmodel.LyricsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** The controls hide after this long without the remote; the cover, title and lyrics stay. */
private const val CHROME_HIDE_MS = 8_000L

/**
 * The full-screen player: the cover's colours as a slow mesh behind everything; on the left the
 * cover, title, artist, the transport and a seek bar the D-pad scrubs by 10 s; on the right the
 * synced lyrics. Idle, the controls fade and only the cover, its words and the lyrics remain.
 */
@Composable
internal fun TvNowPlaying(onArtist: (id: String, name: String) -> Unit) {
    // The TV opens its own artist page: the controller only satisfies the bridge.
    val bridge = rememberTvPlayer(rememberNavController())
    val state = bridge.state
    var devices by remember { mutableStateOf(false) }
    if (devices) TvDevicesDialog { devices = false }
    val scope = rememberCoroutineScope()
    TvPlayerScreen(
        state, bridge.actions, rememberArtworkColors(state.coverUrl.ifBlank { null }),
        onArtist = {
            scope.launch {
                val artists = ArtistChooser.artistsOf(state.trackId, state.artist)
                val a = artists.firstOrNull { it.uri.isNotBlank() } ?: artists.firstOrNull() ?: return@launch
                onArtist(ArtistChooser.artistIdOf(a), a.name)
            }
        },
        onDevices = { devices = true },
    ) { queue, modifier ->
        if (queue) TvQueuePanel(modifier) else TvLyricsPanel(modifier)
    }
}

@Composable
private fun TvLyricsPanel(modifier: Modifier) {
    val vm: LyricsViewModel = viewModel()
    val song = Graph.currentSongState
    val state = rememberLyricsState(vm, song.title.value, song.singer.value)
    KeepScreenOnForLyrics(song.playingState.value && state is LyricsViewModel.State.Loaded)
    when (state) {
        is LyricsViewModel.State.Loading -> Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = TvAccent)
        }
        is LyricsViewModel.State.NotFound -> Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.tv_lyrics_none), color = TvSubtle, fontSize = 22.sp)
        }
        is LyricsViewModel.State.Loaded -> {
            val synced = state.lyrics.synced
            val lines = state.lyrics.lines
            val listState = rememberLazyListState()
            var posMs by remember { mutableLongStateOf(SongPlayer.getCurrentPosition()) }
            LaunchedEffect(state.lyrics) {
                if (!synced) return@LaunchedEffect
                while (isActive) {
                    posMs = SongPlayer.getCurrentPosition()
                    delay(120)
                }
            }
            val activeIndex = remember(lines, posMs, synced) {
                if (!synced) -1 else lines.indexOfLast { it.timeMs <= posMs }.coerceAtLeast(0)
            }
            LaunchedEffect(activeIndex, state.lyrics) {
                if (synced && activeIndex in lines.indices) {
                    listState.animateScrollToItem((activeIndex - 1).coerceAtLeast(0))
                } else if (!synced && lines.isNotEmpty()) {
                    listState.scrollToItem(0)
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = modifier,
            ) {
                itemsIndexed(lines) { index, line ->
                    val active = index == activeIndex
                    Text(
                        text = line.text,
                        color = if (!synced || active) Color.White else Color.White.copy(alpha = 0.45f),
                        fontSize = if (active) 28.sp else 24.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                        lineHeight = 34.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (synced) Modifier.clickable { SongPlayer.seekTo(line.timeMs) } else Modifier)
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TvQueuePanel(modifier: Modifier) {
    val q by SongPlayer.engineQueue
    val upcoming = q.queued + q.nextUp
    LazyColumn(
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        if (upcoming.isEmpty()) {
            item {
                Text(stringResource(R.string.tv_now_playing), color = TvSubtle, fontSize = 18.sp)
            }
        } else {
            itemsIndexed(upcoming, key = { i, item -> "${item.uri}#$i" }) { _, item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvPill(RoundedCornerShape(10.dp), focusedFill = Color(0x22FFFFFF), focusedScale = 1f) {
                            SongPlayer.skipTo(item)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    TvCover(item.song.coverUri, Modifier.size(48.dp), RoundedCornerShape(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.song.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(item.song.singer, color = TvSubtle, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The player drawn from plain state; [panel] draws the lyrics, or the queue when its flag is set. */
@Composable
internal fun TvPlayerScreen(
    state: TvPlayerState,
    actions: TvPlayerActions,
    palette: com.music.spotui.ui.look.MeshPalette,
    onArtist: () -> Unit,
    onDevices: () -> Unit,
    panel: @Composable (queue: Boolean, Modifier) -> Unit,
) {

    var chromeVisible by remember { mutableStateOf(true) }
    var lastNavMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(chromeVisible, lastNavMs, state.playing) {
        if (!chromeVisible || !state.playing) return@LaunchedEffect
        while (isActive) {
            delay(500)
            if (System.currentTimeMillis() - lastNavMs > CHROME_HIDE_MS) { chromeVisible = false; break }
        }
    }
    // Into idle slowly, back at once: the controls are there the moment the remote is touched.
    val idle by animateFloatAsState(
        if (chromeVisible) 0f else 1f,
        if (chromeVisible) tween(240, easing = FastOutSlowInEasing) else tween(1600, easing = FastOutSlowInEasing),
        label = "idle",
    )
    val chromeAlpha = 1f - idle
    var queue by remember { mutableStateOf(false) }

    Box(
        Modifier.fillMaxSize().background(TvBg).onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown) {
                lastNavMs = System.currentTimeMillis()
                // The first press only brings the controls back: focus does not also jump.
                if (!chromeVisible) { chromeVisible = true; return@onPreviewKeyEvent true }
            }
            false
        },
    ) {
        MeshGradientBackground(palette, Modifier.fillMaxSize(), trackKey = state.title)
        // Darker towards the right, where the lyrics are read, and at the bottom.
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0x33000000), 0.45f to Color(0x55000000), 1f to Color(0xAA000000))))

        if (state.title.isBlank()) {
            Text(stringResource(R.string.tv_now_playing), color = Color(0xFF888888), fontSize = 20.sp, modifier = Modifier.align(Alignment.Center))
            return@Box
        }

        TvClock(Modifier.align(Alignment.TopEnd).padding(end = 32.dp, top = 18.dp).graphicsLayer { alpha = chromeAlpha })

        Row(Modifier.fillMaxSize().padding(horizontal = 72.dp, vertical = 36.dp), horizontalArrangement = Arrangement.spacedBy(64.dp)) {
            Column(
                Modifier.width(380.dp).fillMaxHeight().graphicsLayer {
                    // Idle, the controls still hold their space: the group eases down a little so the
                    // cover and its words sit in the middle.
                    val s = 1f + 0.03f * idle
                    scaleX = s; scaleY = s
                    translationY = idle * 64f
                },
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Crossfade(state.coverUrl, animationSpec = tween(800), label = "cover") { url ->
                    TvCover(url, Modifier.size(260.dp), RoundedCornerShape(18.dp))
                }
                Spacer(Modifier.height(18.dp))
                TvMarquee(state.title, 26.sp, FontWeight.Bold, Color.White)
                // The artist opens its page (the first one of the credit on a TV, no chooser).
                Box(Modifier.fillMaxWidth().tvPill(RoundedCornerShape(8.dp), focusedFill = Color(0x1FFFFFFF), focusedScale = 1f, onClick = onArtist)) { TvMarquee(state.artist, 18.sp, FontWeight.Medium, TvAccent) }
                // Where the sound goes when it is not this TV (Spotify Connect).
                state.deviceName?.let { Text(it, color = TvSubtle, fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp)) }
                Spacer(Modifier.height(18.dp))
                TvTransport(state, actions, Modifier.graphicsLayer { alpha = chromeAlpha })
                Spacer(Modifier.height(16.dp))
                TvSeekBar(state, actions, Modifier.graphicsLayer { alpha = chromeAlpha })
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // Lyrics or queue, and where the music plays: chrome, they fade with the controls.
                Row(Modifier.align(Alignment.End).graphicsLayer { alpha = chromeAlpha }, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvIconButton(Icons.Default.Lyrics, stringResource(R.string.tv_lyrics), size = 44.dp,
                        tint = if (!queue) TvAccent else Color.White.copy(alpha = 0.6f)) { queue = false }
                    TvIconButton(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.tv_queue), size = 44.dp,
                        tint = if (queue) TvAccent else Color.White.copy(alpha = 0.6f)) { queue = true }
                    TvIconButton(Icons.Default.Devices, stringResource(R.string.listen_on), size = 44.dp,
                        tint = if (state.deviceName != null) TvAccent else Color.White.copy(alpha = 0.6f), onClick = onDevices)
                }
                // Lyrics are content, not chrome: they stay when the controls hide; the queue fades.
                panel(queue, Modifier.weight(1f).fillMaxWidth().graphicsLayer { alpha = if (queue) chromeAlpha else 1f })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvMarquee(text: String, size: androidx.compose.ui.unit.TextUnit, weight: FontWeight, color: Color) {
    Text(text, color = color, fontSize = size, fontWeight = weight, maxLines = 1, modifier = Modifier.fillMaxWidth().basicMarquee(),
        style = TextStyle(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
}

/** Shuffle, previous, play/pause, next, repeat and like; play/pause has the focus at first. */
@Composable
private fun TvTransport(state: TvPlayerState, actions: TvPlayerActions, modifier: Modifier) {
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { delay(80); playFocus.requestFocus() } }
    val dim = Color.White.copy(alpha = 0.6f)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        TvIconButton(Icons.Default.Shuffle,
            stringResource(if (state.shuffle) R.string.tv_shuffle_on else R.string.tv_shuffle_off),
            size = 44.dp, tint = if (state.shuffle) TvAccent else dim, onClick = actions.toggleShuffle)
        TvIconButton(Icons.Default.SkipPrevious, stringResource(R.string.tv_previous), size = 52.dp, onClick = actions.previous)
        TvIconButton(
            if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            stringResource(if (state.playing) R.string.tv_pause else R.string.tv_play),
            size = 68.dp, tint = Color.Black, base = Color.White, modifier = Modifier.focusRequester(playFocus), onClick = actions.playPause,
        )
        TvIconButton(Icons.Default.SkipNext, stringResource(R.string.tv_next), size = 52.dp, onClick = actions.next)
        val repeatOn = state.repeatMode != TvRepeat.OFF
        TvIconButton(
            if (state.repeatMode == TvRepeat.ONE || state.repeatMode == TvRepeat.ONCE) Icons.Default.RepeatOne else Icons.Default.Repeat,
            stringResource(when (state.repeatMode) {
                TvRepeat.ALL -> R.string.tv_repeat_all
                TvRepeat.ONE -> R.string.tv_repeat_one
                TvRepeat.ONCE -> R.string.tv_repeat_once
                else -> R.string.tv_repeat_off
            }),
            size = 44.dp, tint = if (repeatOn) TvAccent else dim, onClick = actions.cycleRepeat,
        )
        if (!state.isEpisode) TvIconButton(
            if (state.liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            stringResource(if (state.liked) R.string.tv_unlike else R.string.tv_like),
            size = 44.dp, tint = if (state.liked) TvAccent else dim, onClick = actions.toggleLike,
        )
    }
}

/**
 * The seek bar and its times. Focused, ← and → move a cursor by 10 s and OK seeks there; the
 * playhead is read every frame here only, not by the whole screen.
 */
@Composable
private fun TvSeekBar(state: TvPlayerState, actions: TvPlayerActions, modifier: Modifier) {
    var positionMs by remember { mutableLongStateOf(state.positionMs()) }
    LaunchedEffect(state.positionMs) { while (isActive) withFrameMillis { positionMs = state.positionMs() } }
    val duration = state.durationMs.coerceAtLeast(1L)
    var focused by remember { mutableStateOf(false) }
    // The cursor starts at the playhead each time the bar takes the focus.
    var scrubMs by remember(state.title) { mutableLongStateOf(positionMs) }
    val progress = (positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val scrub = (scrubMs.toFloat() / duration).coerceIn(0f, 1f)
    val shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f)
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().padding(vertical = 6.dp)
                .onFocusChanged { if (it.isFocused && !focused) scrubMs = positionMs; focused = it.isFocused }
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionLeft -> { scrubMs = (scrubMs - 10_000).coerceAtLeast(0); true }
                        Key.DirectionRight -> { scrubMs = (scrubMs + 10_000).coerceAtMost(duration); true }
                        else -> false
                    }
                }
                .focusable()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.seekTo(scrubMs); positionMs = scrubMs },
        ) {
            Box(Modifier.fillMaxWidth().height(if (focused) 8.dp else 4.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x44FFFFFF))) {
                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Color.White))
                if (focused) Box(Modifier.fillMaxWidth(scrub).fillMaxHeight().background(TvAccent.copy(alpha = 0.6f)))
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(formatMs(if (focused) scrubMs else positionMs), style = TextStyle(fontSize = 13.sp, color = if (focused) Color.White else Color(0xFFAAAAAA), shadow = shadow))
            Text(formatMs(state.durationMs), style = TextStyle(fontSize = 13.sp, color = Color(0xFFAAAAAA), shadow = shadow))
        }
    }
}

/** The time of day, top right, in the TV's own format. */
@Composable
private fun TvClock(modifier: Modifier) {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val fmt = DateFormat.getTimeInstance(DateFormat.SHORT)
        while (isActive) { text = fmt.format(Date()); delay(1_000) }
    }
    Text(text, modifier, style = TextStyle(fontSize = 17.sp, color = Color(0xCCFFFFFF), shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f)))
}
