package com.music.spotui.ui.components

import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.ui.draw.alpha
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bumptech.glide.Priority
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import app.myspoti.engine.R
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.preferences.MiniPlayerStyle
import com.music.spotui.data.preferences.MiniPlayerStylePref
import com.music.spotui.di.COVER_DECODE_PX
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Loading placeholder, as in the official app: static grey shapes of the page to
 * come, no spinner. Shown only if loading lasts (cached pages appear without it),
 * with a short fade in, then still (no frames spent while waiting).
 */
@Composable
fun Loader(kind: SkeletonKind = SkeletonKind.List) {
    if (kind == SkeletonKind.Header && AppModePref.mode == AppMode.HUB) {
        HubHeaderSkeletonB()
        return
    }
    val shown = placeholderAlpha()
    Column(
        Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (shown.value == 0f) return@Column
        val tile = tone(0xFF242424)
        val line = tone(0xFF2A2A2A)
        // The shapes fade in, the page's background stays opaque under them.
        Column(Modifier.fillMaxWidth().graphicsLayer { alpha = shown.value }) {
            when (kind) {
                SkeletonKind.Home -> {
                    repeat(4) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(2) { Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(4.dp)).background(tile)) }
                        }
                    }
                    repeat(2) {
                        Box(Modifier.padding(top = 24.dp, bottom = 12.dp).width(180.dp).height(18.dp).clip(RoundedCornerShape(4.dp)).background(line))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            repeat(3) { Box(Modifier.size(140.dp).clip(RoundedCornerShape(4.dp)).background(tile)) }
                        }
                    }
                }
                SkeletonKind.Header -> {
                    Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 24.dp, bottom = 20.dp).size(220.dp).clip(RoundedCornerShape(4.dp)).background(tile))
                    Box(Modifier.width(200.dp).height(22.dp).clip(RoundedCornerShape(4.dp)).background(line))
                    Box(Modifier.padding(top = 10.dp, bottom = 20.dp).width(120.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(line))
                    SkeletonRows(tile, line, 6)
                }
                SkeletonKind.List -> SkeletonRows(tile, line, 9)
            }
        }
    }
}

/**
 * Hub Playlist / Context loading Skeleton Variant B ("Centered Cover Shimmer", Frame 10):
 * soft tonal backdrop, top Back circle + Service pill, centered 196 dp rounded square shimmer,
 * title/meta bars, compact action bar (`[▶] [↓] [🔍] ... [Онлайн | Офлайн]`), and rounded track rows.
 */
@Composable
private fun HubHeaderSkeletonB() {
    val shown = placeholderAlpha()
    val reduceMotion = com.music.spotui.ui.look.rememberReduceMotion()
    val shimmerShift = if (reduceMotion) {
        0.5f
    } else {
        val transition = rememberInfiniteTransition(label = "hubSkeletonShimmer")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1250, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "hubSkeletonShift",
        ).value
    }

    val baseSurface = OrpheusColors.Surface
    val raisedSurface = OrpheusColors.SurfaceRaised
    val shimmerBrush = if (reduceMotion) {
        Brush.linearGradient(listOf(raisedSurface, raisedSurface))
    } else {
        val xStart = -220f + shimmerShift * 880f
        Brush.linearGradient(
            colors = listOf(baseSurface, raisedSurface, OrpheusColors.SurfaceMuted, raisedSurface, baseSurface),
            start = Offset(xStart, 0f),
            end = Offset(xStart + 260f, 260f),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to OrpheusColors.SurfaceElevated,
                        0.42f to OrpheusColors.Background,
                        1.0f to OrpheusColors.Background,
                    ),
                )
            },
    ) {
        if (shown.value == 0f) return@Box
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value }
                .statusBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(top = 10.dp),
        ) {
            // Top bar: Back circle + Service pill placeholder
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(raisedSurface),
                )
                Box(
                    modifier = Modifier
                        .width(114.dp)
                        .height(26.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(raisedSurface),
                )
            }

            Spacer(Modifier.height(18.dp))

            // Centered 196 x 196 dp square shimmer cover
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(196.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(shimmerBrush),
            )

            Spacer(Modifier.height(20.dp))

            // Title & single-line metadata bars
            Box(
                modifier = Modifier
                    .width(214.dp)
                    .height(24.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(shimmerBrush),
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .width(148.dp)
                    .height(13.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(raisedSurface),
            )

            Spacer(Modifier.height(16.dp))

            // Compact action bar skeleton: [ ▶ ] [ ↓ ] [ 🔍 ] ... [ Онлайн | Офлайн ]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(OrpheusColors.AccentCoral.copy(alpha = 0.28f)),
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(raisedSurface),
                )
                Spacer(Modifier.width(5.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(raisedSurface),
                )
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .width(118.dp)
                        .height(30.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(raisedSurface),
                )
            }

            Spacer(Modifier.height(18.dp))

            // Track rows with rounded covers
            repeat(6) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(shimmerBrush),
                    )
                    Column(modifier = Modifier.padding(start = 12.dp)) {
                        Box(
                            modifier = Modifier
                                .width(172.dp)
                                .height(14.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(raisedSurface),
                        )
                        Spacer(Modifier.height(7.dp))
                        Box(
                            modifier = Modifier
                                .width(114.dp)
                                .height(11.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(baseSurface),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The opacity of a loading placeholder: 0 for its first 200 ms (a quick load shows nothing),
 * then a short fade in instead of a pop. At once under "Remove animations".
 */
@Composable
private fun placeholderAlpha(): androidx.compose.runtime.State<Float> {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(200); visible = true }
    val reduce = com.music.spotui.ui.look.rememberReduceMotion()
    return androidx.compose.animation.core.animateFloatAsState(
        if (visible) 1f else 0f,
        if (reduce) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(Motion.FADE_MS),
        label = "placeholder",
    )
}

enum class SkeletonKind { List, Home, Header }

/**
 * Rows of grey shapes for a list that is loading, inside a page already drawn (a search, a
 * profile's lists): the same static placeholder as [Loader], without taking the whole screen.
 * [round] draws circles (people) instead of covers.
 */
@Composable
fun SkeletonList(count: Int = 6, round: Boolean = false, modifier: Modifier = Modifier) {
    val shown = placeholderAlpha()
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = shown.value }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (shown.value == 0f) return@Column
        if (round) repeat(count) {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(androidx.compose.foundation.shape.CircleShape).background(tone(0xFF242424)))
                Box(Modifier.padding(start = 12.dp).width(150.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(tone(0xFF2A2A2A)))
            }
        } else SkeletonRows(tone(0xFF242424), tone(0xFF2A2A2A), count)
    }
}

/** Lyrics loading: lines of grey bars of varied widths, in the lyrics' own colour. */
@Composable
fun SkeletonLyrics(color: Color, modifier: Modifier = Modifier) {
    val shown = placeholderAlpha()
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = shown.value }.padding(horizontal = 24.dp, vertical = 16.dp)) {
        if (shown.value == 0f) return@Column
        for (w in floatArrayOf(0.85f, 0.6f, 0.75f, 0.5f, 0.9f, 0.65f, 0.7f, 0.45f)) {
            Box(Modifier.padding(vertical = 9.dp).fillMaxWidth(w).height(22.dp).clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.18f)))
        }
    }
}

@Composable
private fun SkeletonRows(tile: Color, line: Color, count: Int) {
    repeat(count) {
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)).background(tile))
            Column(Modifier.padding(start = 12.dp)) {
                Box(Modifier.width(170.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(line))
                Box(Modifier.padding(top = 8.dp).width(110.dp).height(12.dp).clip(RoundedCornerShape(4.dp)).background(line))
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun MiniPlayer() {
    val vm : PlayerViewModel = viewModel()
    val songTitle = vm.currentSongTitle.value
    val songSinger = vm.currentSongSinger.value
    val rawSongCoverUri = vm.currentSongCoverUri.value
    val songPlayingState = vm.currentSongPlayingState.value
    val songId = vm.currentSongId.value
    val liked = vm.likeState.value
    val np by SongPlayer.nowPlaying
    val songCoverUri = remember(rawSongCoverUri, np.uri) {
        app.myspoti.api.resolveYtmCoverUri(rawSongCoverUri, np.uri)
    }
    val context = LocalContext.current
    // A29: where the sound goes when it is not this phone's speaker. rememberAudioRoute
    // follows devices coming and going, so plugging a headset or getting in the car
    // updates the label without the screen reopening.
    val route = rememberAudioRoute()
    val routeLabel = when (route.kind) {
        AudioRoute.Kind.SPEAKER -> null
        AudioRoute.Kind.BLUETOOTH -> route.name.ifBlank { stringResource(R.string.label_bluetooth) }
        AudioRoute.Kind.WIRED -> stringResource(R.string.headphones)
    }

    // Card tint from the cover — extracted once per cover, not on every recomposition.
    var tint by remember(songCoverUri) { mutableStateOf(Palette.cachedFirst(songCoverUri) ?: Color(0xFF2A2A2A)) }
    LaunchedEffect(songCoverUri) {
        if (songCoverUri.isNotBlank()) {
            Palette().extractCoverColors(context, songCoverUri) { first, _ -> tint = first }
        }
    }

    // Bounded 128 px current cue, so the player's cache-only thumbnail hits it.
    LaunchedEffect(songCoverUri) {
        if (songCoverUri.isBlank()) return@LaunchedEffect
        com.bumptech.glide.Glide.with(context).load(songCoverUri)
            .override(COVER_DECODE_PX, COVER_DECODE_PX)
            .preload()
    }

    // A new song cross-fades the card's colour instead of snapping to it.
    val animatedTint by androidx.compose.animation.animateColorAsState(tint, androidx.compose.animation.core.tween(400), label = "miniTint")
    // A real crossfade (see SongBlend): cover and colour go from the outgoing song to this one with
    // the fade's progress; the words and the progress line switch once, half way.
    val blend = rememberSongBlend()
    val outgoing = blend?.takeIf { it.outgoingWords }?.song
    val outgoingTint = remember(blend) { animatedTint }

    // The Canvas of the song playing is looked up and loaded now, so the full player
    // opens on it directly instead of showing the cover first.
    val energy by app.myspoti.power.EnergySettings.state.collectAsStateWithLifecycle()
    LaunchedEffect(np.uri, energy.policy.allowCanvas, com.music.spotui.data.DataSaver.active) {
        val id = np.uri.removePrefix("spotify:track:").takeIf { np.uri.startsWith("spotify:track:") } ?: return@LaunchedEffect
        if (!energy.policy.allowCanvas || com.music.spotui.data.DataSaver.active) return@LaunchedEffect
        val url = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.music.spotui.di.Graph.api.getCanvasUrl(id) }.getOrNull()
        } ?: return@LaunchedEffect
        CanvasPlayer.preload(context, url)
    }

    // Warm prev and next covers (online or LocalPlayer/YTM). Never spend mobile data on speculative artwork.
    val localActive by com.music.spotui.di.LocalPlayer.active
    val (prevSong, nextSong) = np.prev to np.next
    val neighborCovers = remember(localActive, np.uri, prevSong?.coverUri, prevSong?.url, prevSong?.spotifyTrackId, nextSong?.coverUri, nextSong?.url, nextSong?.spotifyTrackId) {
        val (prevRaw, prevKey, nextRaw, nextKey) = if (localActive) {
            val (lp, ln) = com.music.spotui.di.LocalPlayer.neighbourTracks()
            arrayOf(
                lp?.artUri?.toString().orEmpty(),
                lp?.catalogKey.orEmpty(),
                ln?.artUri?.toString().orEmpty(),
                ln?.catalogKey.orEmpty(),
            )
        } else {
            arrayOf(
                prevSong?.coverUri.orEmpty(),
                prevSong?.url.orEmpty().ifBlank { prevSong?.spotifyTrackId.orEmpty() },
                nextSong?.coverUri.orEmpty(),
                nextSong?.url.orEmpty().ifBlank { nextSong?.spotifyTrackId.orEmpty() },
            )
        }
        val prevResolved = if (prevRaw.isBlank()) "" else app.myspoti.api.resolveYtmCoverUri(prevRaw, prevKey)
        val nextResolved = if (nextRaw.isBlank()) "" else app.myspoti.api.resolveYtmCoverUri(nextRaw, nextKey)
        listOf(nextResolved, prevResolved).filter { it.isNotBlank() }.distinct()
    }
    val nextCover = neighborCovers.firstOrNull().orEmpty()
    val warmScope = rememberCoroutineScope()
    DisposableEffect(
        neighborCovers,
        com.music.spotui.data.DataSaver.active,
        com.music.spotui.data.DataSaver.metered,
    ) {
        if (neighborCovers.isEmpty() || com.music.spotui.data.DataSaver.active ||
            com.music.spotui.data.DataSaver.metered ||
            !com.music.spotui.data.offline.NetworkMonitor.online.value) return@DisposableEffect onDispose {}
        val targets = mutableListOf<com.bumptech.glide.request.target.Target<*>>()
        val job = warmScope.launch {
            delay(1_200)
            if (com.music.spotui.data.DataSaver.active || com.music.spotui.data.DataSaver.metered ||
                !com.music.spotui.data.offline.NetworkMonitor.online.value) return@launch
            neighborCovers.forEachIndexed { idx, cover ->
                val thumb = com.bumptech.glide.Glide.with(context).load(cover)
                    .override(COVER_DECODE_PX, COVER_DECODE_PX)
                    .priority(Priority.LOW)
                    .into(object : CustomTarget<Drawable>() {
                        override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                            if (idx == 0) Palette().extractCoverColors(context, cover) { _, _ -> }
                        }
                        override fun onLoadCleared(placeholder: Drawable?) {}
                        override fun onLoadFailed(errorDrawable: Drawable?) {}
                    })
                targets += thumb
                val large = app.myspoti.host.android.Covers.large(cover)
                if (large != cover && large.startsWith("http")) {
                    val largeTarget = com.bumptech.glide.Glide.with(context).downloadOnly().load(large)
                        .priority(Priority.LOW)
                        .submit()
                    targets += largeTarget
                }
            }
        }
        onDispose {
            job.cancel()
            val glide = com.bumptech.glide.Glide.with(context)
            targets.forEach { runCatching { glide.clear(it) } }
            targets.clear()
        }
    }

    LaunchedEffect(nextSong?.spotifyTrackId, energy.policy.allowCanvas, com.music.spotui.data.DataSaver.active) {
        val next = nextSong ?: return@LaunchedEffect
        kotlinx.coroutines.delay(2_500)
        if (next.spotifyTrackId.isBlank() || !energy.policy.allowCanvas || com.music.spotui.data.DataSaver.active) return@LaunchedEffect
        val url = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.music.spotui.di.Graph.api.getCanvasUrl(next.spotifyTrackId) }.getOrNull()
        } ?: return@LaunchedEffect
        if (!com.music.spotui.data.DataSaver.metered) CanvasPlayer.warm(context, url)
    }

    // The thin bar moves ~2 px/s: 4 ticks a second look identical to 20.
    // Covered by the full player: no ticks (they redrew the whole window under it).
    val frame = rememberFrameClock(songPlayingState && !com.music.spotui.ui.navigation.PlayerSheet.open.value, fps = 4)

    // Swipe the track info left/right to change track: [previous, current, next].
    // Only commit a skip after a real user drag so resets/recompositions never fire extra actions.
    val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = 1, pageCount = { 3 })
    LaunchedEffect(songId) { if (pager.currentPage != 1) pager.scrollToPage(1) }
    var userSwiped by remember { mutableStateOf(false) }
    LaunchedEffect(pager) {
        pager.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) userSwiped = true
        }
    }
    LaunchedEffect(pager) {
        androidx.compose.runtime.snapshotFlow { pager.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page == 1) return@collect
                if (!userSwiped) {
                    pager.scrollToPage(1)
                    return@collect
                }
                userSwiped = false
                when (page) {
                    2 -> SongPlayer.swipeNext()
                    0 -> SongPlayer.previous()
                }
            }
    }

    if (AppModePref.mode == AppMode.HUB) {
        HubMiniPlayer(
            vm = vm,
            songTitle = songTitle,
            songSinger = songSinger,
            songCoverUri = songCoverUri,
            songPlayingState = songPlayingState,
            songId = songId,
            liked = liked,
            np = np,
            blend = blend,
            outgoing = outgoing,
            frame = frame,
            pager = pager,
            style = MiniPlayerStylePref.style,
        )
        return
    }

    Column(
        modifier = Modifier.pressable(0.96f) { com.music.spotui.ui.navigation.PlayerSheet.show() }
            // Where the full player rises from and sinks back to.
            .onGloballyPositioned { com.music.spotui.ui.navigation.PlayerSheet.miniTop = it.boundsInWindow().top }
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            // Drawn: the colour follows a crossfade frame by frame without recomposing the card.
            .drawBehind { drawRect(blend?.let { lerp(outgoingTint, animatedTint, it.progress()) } ?: animatedTint) }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(start = 8.dp, end = 12.dp)
        ) {
            androidx.compose.foundation.pager.HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
            ) { page ->
                val s = when (page) { 0 -> np.prev; 2 -> np.next; else -> null }
                val adPlaying = SongPlayer.adPlaying
                val pageCover = app.myspoti.api.resolveYtmCoverUri(
                    s?.coverUri ?: songCoverUri,
                    s?.let { it.url.ifBlank { it.spotifyTrackId } } ?: np.uri,
                )
                val shown = MiniSong(s?.title ?: outgoing?.title ?: songTitle, s?.singer ?: outgoing?.artist ?: songSinger, pageCover)
                androidx.compose.animation.Crossfade(
                    targetState = shown,
                    animationSpec = androidx.compose.animation.core.tween(if (page == 1 && pager.currentPage == 1 && blend == null) 220 else 0),
                    label = "miniSong",
                ) { m ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(4.dp))) {
                        GlideImage(
                            transition = CrossFade,
                            modifier = Modifier.size(40.dp),
                            model = m.cover,
                            contentScale = ContentScale.Crop,
                            failure = placeholder(R.drawable.placeholder),
                            loading = placeholder(R.drawable.placeholder),
                            contentDescription = ""
                        )
                        if (page == 1) SongBlendCover(blend, Modifier.size(40.dp))
                    }
                    Column(modifier = Modifier.padding(start = 12.dp, end = 8.dp)
                        .graphicsLayer { alpha = if (page == 1) blend?.wordsAlpha() ?: 1f else 1f }) {
                        val hasMusicalTrack = m.title.isNotBlank()
                        val showAdIndicator = adPlaying && page == 1
                        Text(
                            text = if (showAdIndicator && !hasMusicalTrack) stringResource(R.string.ad_playing) else (m.title), color = Color.White, fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().titleMarquee(iterations = Int.MAX_VALUE),
                        )
                        if (!showAdIndicator || hasMusicalTrack) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            if (showAdIndicator) {
                                Text(
                                    text = stringResource(R.string.ad_playing),
                                    color = OrpheusColors.AccentCoral,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .background(
                                            color = OrpheusColors.AccentCoral.copy(alpha = 0.18f),
                                            shape = RoundedCornerShape(4.dp),
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                text = m.singer, color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, lineHeight = 15.sp,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false).titleMarquee(iterations = Int.MAX_VALUE),
                            )
                            playingExtensionName()?.let { name ->
                                Text(
                                    text = " · $name", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp,
                                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 110.dp),
                                )
                            }
                            if (routeLabel != null) {
                                Icon(
                                    imageVector = if (route.kind == AudioRoute.Kind.BLUETOOTH) Icons.Filled.BluetoothAudio else Icons.Filled.Headphones,
                                    contentDescription = stringResource(R.string.playing_on),
                                    tint = Color.White.copy(alpha = 0.55f),
                                    modifier = Modifier.padding(start = 6.dp).size(12.dp),
                                )
                                Text(
                                    text = routeLabel, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp,
                                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 3.dp).widthIn(max = 110.dp),
                                )
                            }
                        }
                    }
                }
                }
            }
            if (SongPlayer.canLike) {
                val npSong = com.music.spotui.ui.screens.nowPlayingSong(vm)
                DoubleLikeHeartButton(
                    liked = liked,
                    requestProvider = {
                        com.music.spotui.data.repository.DualCatalogService.resolveNowPlayingRequest(npSong, liked)
                    },
                    onSingleTap = { vm.updateLikeState(!liked) },
                    hitSize = 36.dp,
                    heartSize = 18.dp,
                    likedTint = OrpheusColors.AccentCoral,
                    unlikedTint = Color.White.copy(alpha = 0.72f),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            com.music.spotui.ui.components.PlayPauseIcon(
                playing = songPlayingState,
                contentDescription = if (songPlayingState) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                tint = Color.White,
                modifier = Modifier.pressable(0.96f) {
                        if (songPlayingState) {
                            SongPlayer.pause()
                            vm.updateSongState(songCoverUri, songTitle, songSinger, false, songId, vm.currentSongIndex.value, vm.currentSongAlbum.value)
                        } else {
                            SongPlayer.play()
                            vm.updateSongState(songCoverUri, songTitle, songSinger, true, songId, vm.currentSongIndex.value, vm.currentSongAlbum.value)
                        }
                    }
                    .size(26.dp)
            )
        }
        // Thin progress line at the bottom of the card.
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .graphicsLayer()
        ) {
            frame.value
            val o = blend?.takeIf { it.outgoingWords }
            val dur = (o?.song?.durationMs ?: SongPlayer.getDuration()).toFloat()
            val p = if (dur > 0f) ((o?.positionMs() ?: SongPlayer.getCurrentPosition()) / dur).coerceIn(0f, 1f) else 0f
            drawRect(Color.White.copy(alpha = 0.25f))
            drawRect(Color.White, size = size.copy(width = size.width * p))
        }
    }
}

internal val HUB_MINI_PLAYER_BASE = Color(0xFF0F1016)

/**
 * Derives 3 dark-harmonized glow colors from the cover's extracted palette, blended toward
 * [HUB_MINI_PLAYER_BASE] so white typography stays crisp across bright and dark covers alike.
 */
internal fun miniPlayerGlowColors(
    extracted: List<Color>,
    hasCover: Boolean,
    base: Color = HUB_MINI_PLAYER_BASE,
): Triple<Color, Color, Color> {
    if (!hasCover || extracted.isEmpty()) {
        return Triple(Color(0xFF1D1928), Color(0xFF241E30), Color(0xFF16141F))
    }
    val c0 = lerp(base, extracted[0], 0.56f)
    val c1 = lerp(base, extracted.getOrElse(1) { extracted[0] }, 0.50f)
    val c2 = lerp(base, extracted.getOrElse(2) { extracted.getOrElse(1) { extracted[0] } }, 0.46f)
    return Triple(c0, c1, c2)
}

/**
 * Vivid stage palette for [MiniPlayerStyle.GLASS_STAGE] (FigCraft `06_MiniPlayer_B_GlassStage`),
 * preserving saturated primary/secondary artwork tones beneath the `0.38` dark glass veil.
 */
internal fun glassStageGlowColors(
    extracted: List<Color>,
    hasCover: Boolean,
): Pair<Color, Color> {
    if (!hasCover || extracted.isEmpty()) {
        return Pair(Color(0xFF3E2448), Color(0xFF1F2642))
    }
    val c0 = extracted[0]
    val c1 = extracted.getOrElse(1) { extracted[0] }
    return Pair(c0, c1)
}

/**
 * Orpheus Hub MiniPlayer (`AppMode.HUB` only) supporting both visual styles from `Настройки → Оформление`:
 * - [MiniPlayerStyle.FROSTED_PILL] (Variant A, default): 62 dp floating capsule with 18 dp radius,
 *   subtle top specular highlight, and an inset bottom progress bar.
 * - [MiniPlayerStyle.GLASS_STAGE] (Variant B): 64 dp wide glass panel (radii 18/18/12/12) with
 *   a top-edge progress bar and minimalist controls.
 *
 * Both variants align the 44 dp (10 dp radius) cover strictly inside the bar, omit `SP`/`YT` badges
 * and "Listen on" labels, and paint an animated multi-color blurred glow extracted from the cover.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HubMiniPlayer(
    vm: PlayerViewModel,
    songTitle: String,
    songSinger: String,
    songCoverUri: String,
    songPlayingState: Boolean,
    songId: Int,
    liked: Boolean,
    np: SongPlayer.NowPlaying,
    blend: SongBlend?,
    outgoing: SongPlayer.FadingSong?,
    frame: androidx.compose.runtime.State<Long>,
    pager: androidx.compose.foundation.pager.PagerState,
    style: MiniPlayerStyle,
) {
    val activePage = pager.currentPage
    val pageSong = when (activePage) { 0 -> np.prev; 2 -> np.next; else -> null }
    val activeCover = app.myspoti.api.resolveYtmCoverUri(
        pageSong?.coverUri ?: songCoverUri,
        pageSong?.let { it.url.ifBlank { it.spotifyTrackId } } ?: np.uri,
    )

    val artworkPalette = rememberArtworkColors(activeCover.ifBlank { null })
    val (targetGlow0, targetGlow1, targetGlow2) = remember(artworkPalette, activeCover) {
        miniPlayerGlowColors(artworkPalette.colors, hasCover = activeCover.isNotBlank())
    }
    val glow0 by animateColorAsState(targetGlow0, tween(520), label = "hubMiniGlow0")
    val glow1 by animateColorAsState(targetGlow1, tween(520), label = "hubMiniGlow1")
    val glow2 by animateColorAsState(targetGlow2, tween(520), label = "hubMiniGlow2")
    val (targetStage0, targetStage1) = remember(artworkPalette, activeCover) {
        glassStageGlowColors(artworkPalette.colors, hasCover = activeCover.isNotBlank())
    }
    val stage0 by animateColorAsState(targetStage0, tween(520), label = "hubStageGlow0")
    val stage1 by animateColorAsState(targetStage1, tween(520), label = "hubStageGlow1")

    val isFrostedPill = style == MiniPlayerStyle.FROSTED_PILL
    val shape = if (isFrostedPill) {
        RoundedCornerShape(18.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
    }
    val barHeight = if (isFrostedPill) 62.dp else 64.dp
    val horizontalMargin = if (isFrostedPill) 10.dp else 8.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalMargin)
            .height(barHeight)
            .clipToBounds()
            .onGloballyPositioned { com.music.spotui.ui.navigation.PlayerSheet.miniTop = it.boundsInWindow().top }
            .shadow(if (isFrostedPill) 12.dp else 10.dp, shape)
            .clip(shape)
            .pressable(0.97f) {
                if (!pager.isScrollInProgress) com.music.spotui.ui.navigation.PlayerSheet.show()
            },
    ) {
        if (isFrostedPill) {
            // Variant A (FROSTED_PILL): multi-color blurred radial + diagonal cover glow over #0F1016
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        scaleX = 1.18f
                        scaleY = 1.18f
                    }
                    .blur(18.dp),
            ) {
                drawRect(HUB_MINI_PLAYER_BASE)
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            glow0.copy(alpha = 0.56f),
                            HUB_MINI_PLAYER_BASE,
                            glow1.copy(alpha = 0.46f),
                        ),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    ),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glow0.copy(alpha = 0.65f), Color.Transparent),
                        center = Offset(size.width * 0.14f, size.height * 0.35f),
                        radius = size.width * 0.52f,
                    ),
                    radius = size.width * 0.52f,
                    center = Offset(size.width * 0.14f, size.height * 0.35f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glow1.copy(alpha = 0.50f), Color.Transparent),
                        center = Offset(size.width * 0.62f, size.height * 0.25f),
                        radius = size.width * 0.50f,
                    ),
                    radius = size.width * 0.50f,
                    center = Offset(size.width * 0.62f, size.height * 0.25f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glow2.copy(alpha = 0.44f), Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.85f),
                        radius = size.width * 0.48f,
                    ),
                    radius = size.width * 0.48f,
                    center = Offset(size.width * 0.88f, size.height * 0.85f),
                )
            }

            // Subtle dark readability veil + top specular highlight border for Frosted Pill
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.08f),
                                HUB_MINI_PLAYER_BASE.copy(alpha = 0.22f),
                                HUB_MINI_PLAYER_BASE.copy(alpha = 0.36f),
                            ),
                        ),
                    )
                    .border(
                        width = 0.75.dp,
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.White.copy(alpha = 0.065f), Color.White.copy(alpha = 0.04f)),
                        ),
                        shape = shape,
                    ),
            )
        } else {
            // Variant B (GLASS_STAGE, FigCraft 06_MiniPlayer_B_GlassStage):
            // 1) Base obsidian stage + full-bleed blurred cover artwork
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Color(0xFF101219)),
            ) {
                if (activeCover.isNotBlank()) {
                    val blurMod = if (Build.VERSION.SDK_INT >= 31) Modifier.blur(26.dp) else Modifier
                    GlideImage(
                        transition = CrossFade,
                        model = activeCover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .matchParentSize()
                            .graphicsLayer {
                                scaleX = 1.24f
                                scaleY = 1.24f
                            }
                            .alpha(if (Build.VERSION.SDK_INT >= 31) 0.52f else 0.28f)
                            .then(blurMod),
                    )
                }
            }
            // 2) Diagonal color gradient + two soft radial bokeh spots + 0.38 dark translucent veil
            Canvas(modifier = Modifier.matchParentSize()) {
                drawRect(
                    brush = Brush.linearGradient(
                        colorStops = arrayOf(
                            0.0f to stage0.copy(alpha = 0.52f),
                            0.42f to stage1.copy(alpha = 0.36f),
                            1.0f to Color(0xF5101219),
                        ),
                        start = Offset(0f, size.height * 0.15f),
                        end = Offset(size.width, size.height * 0.85f),
                    ),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to stage0.copy(alpha = 0.58f),
                            0.60f to stage1.copy(alpha = 0.25f),
                            1.0f to Color.Transparent,
                        ),
                        center = Offset(size.width * 0.22f, size.height * 0.54f),
                        radius = size.width * 0.34f,
                    ),
                    radius = size.width * 0.34f,
                    center = Offset(size.width * 0.22f, size.height * 0.54f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to stage1.copy(alpha = 0.22f),
                            1.0f to Color.Transparent,
                        ),
                        center = Offset(size.width * 0.70f, size.height * 0.86f),
                        radius = size.width * 0.34f,
                    ),
                    radius = size.width * 0.34f,
                    center = Offset(size.width * 0.70f, size.height * 0.86f),
                )
                drawRect(Color(0xFF0A0B10).copy(alpha = 0.38f))
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = 0.06f),
                        shape = shape,
                    ),
            )
        }

        if (!isFrostedPill) {
            // Variant B (GLASS_STAGE): top-edge progress bar (White -> Coral #FF4F6D)
            Canvas(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(2.2.dp)
                    .graphicsLayer(),
            ) {
                frame.value
                val o = blend?.takeIf { it.outgoingWords }
                val dur = (o?.song?.durationMs ?: SongPlayer.getDuration()).toFloat()
                val p = if (dur > 0f) ((o?.positionMs() ?: SongPlayer.getCurrentPosition()) / dur).coerceIn(0f, 1f) else 0f
                drawRect(Color.White.copy(alpha = 0.14f))
                val fillW = size.width * p
                if (fillW > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.White.copy(alpha = 0.90f), OrpheusColors.AccentCoral),
                            startX = 0f,
                            endX = fillW.coerceAtLeast(1f),
                        ),
                        size = size.copy(width = fillW),
                    )
                }
            }
        }

        // Main aligned content row: 44 dp cover (9-10 dp radius) + pager + controls (>=48 dp hit targets)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = 10.dp,
                    end = 6.dp,
                    top = if (isFrostedPill) 0.dp else 2.dp,
                    bottom = if (isFrostedPill) 3.dp else 0.dp,
                ),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(if (isFrostedPill) 10.dp else 9.dp))
                    .background(OrpheusColors.SurfaceRaised),
            ) {
                androidx.compose.animation.Crossfade(
                    targetState = activeCover,
                    animationSpec = tween(if (activePage == 1 && blend == null) 220 else 0),
                    label = "hubMiniCover",
                ) { url ->
                    GlideImage(
                        transition = CrossFade,
                        modifier = Modifier.fillMaxSize(),
                        model = url,
                        contentScale = ContentScale.Crop,
                        failure = placeholder(R.drawable.placeholder),
                        loading = placeholder(R.drawable.placeholder),
                        contentDescription = songTitle,
                    )
                }
                if (activePage == 1) SongBlendCover(blend, Modifier.fillMaxSize())
            }

            Spacer(Modifier.width(11.dp))

            val showScrollingTitle = !com.music.spotui.ui.navigation.PlayerSheet.open.value
            androidx.compose.foundation.pager.HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
            ) { page ->
                val s = when (page) { 0 -> np.prev; 2 -> np.next; else -> null }
                val adPlaying = SongPlayer.adPlaying
                val shownTitle = s?.title ?: outgoing?.title ?: songTitle
                val shownArtist = s?.singer ?: outgoing?.artist ?: songSinger
                val hasMusicalTrack = shownTitle.isNotBlank()
                val showAdIndicator = adPlaying && page == 1
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 6.dp)
                        .graphicsLayer { alpha = if (page == 1) blend?.wordsAlpha() ?: 1f else 1f },
                ) {
                    Text(
                        text = if (showAdIndicator && !hasMusicalTrack) stringResource(R.string.ad_playing) else shownTitle,
                        color = OrpheusColors.TextPrimary,
                        fontSize = if (isFrostedPill) 13.5.sp else 14.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .titleMarquee(enabled = showScrollingTitle && page == activePage, iterations = Int.MAX_VALUE)
                            .padding(horizontal = 1.dp),
                    )
                    if (!showAdIndicator || hasMusicalTrack) {
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            if (showAdIndicator) {
                                Text(
                                    text = stringResource(R.string.ad_playing),
                                    color = OrpheusColors.AccentCoral,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .background(
                                            color = OrpheusColors.AccentCoral.copy(alpha = 0.18f),
                                            shape = RoundedCornerShape(4.dp),
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                text = shownArtist,
                                color = if (isFrostedPill) Color.White.copy(alpha = 0.72f) else Color(0xFFD0D4E2).copy(alpha = 0.82f),
                                fontSize = if (isFrostedPill) 12.sp else 11.5.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .titleMarquee(enabled = showScrollingTitle && page == activePage, iterations = Int.MAX_VALUE)
                                    .padding(horizontal = 1.dp),
                            )
                        }
                    }
                }
            }

            val canLikeDisplayed = pager.currentPage == 1 && !pager.isScrollInProgress && outgoing == null
            if (SongPlayer.canLike) {
                val npSong = remember(songId, np.uri, songTitle, songSinger, songCoverUri) {
                    com.music.spotui.ui.screens.nowPlayingSong(vm)
                }
                DoubleLikeHeartButton(
                    liked = canLikeDisplayed && liked,
                    requestProvider = {
                        if (canLikeDisplayed) {
                            com.music.spotui.data.repository.DualCatalogService.resolveNowPlayingRequest(npSong, liked)
                        } else null
                    },
                    onSingleTap = {
                        if (canLikeDisplayed) vm.updateLikeState(!liked)
                    },
                    hitSize = 48.dp,
                    heartSize = 18.dp,
                    likedTint = OrpheusColors.AccentCoral,
                    unlikedTint = Color.White.copy(alpha = 0.76f),
                )
            }

            val togglePlayback = {
                if (!pager.isScrollInProgress) {
                    if (songPlayingState) {
                        SongPlayer.pause()
                        vm.updateSongState(songCoverUri, songTitle, songSinger, false, songId, vm.currentSongIndex.value, vm.currentSongAlbum.value)
                    } else {
                        SongPlayer.play()
                        vm.updateSongState(songCoverUri, songTitle, songSinger, true, songId, vm.currentSongIndex.value, vm.currentSongAlbum.value)
                    }
                }
            }

            if (isFrostedPill) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .pressable(0.92f, onClick = togglePlayback),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f)),
                    ) {
                        PlayPauseIcon(
                            playing = songPlayingState,
                            contentDescription = if (songPlayingState) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .pressable(0.92f, onClick = togglePlayback),
                ) {
                    PlayPauseIcon(
                        playing = songPlayingState,
                        contentDescription = if (songPlayingState) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        if (isFrostedPill) {
            // Variant A (FROSTED_PILL): inset progress bar at the bottom
            Canvas(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 3.dp)
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .graphicsLayer(),
            ) {
                frame.value
                val o = blend?.takeIf { it.outgoingWords }
                val dur = (o?.song?.durationMs ?: SongPlayer.getDuration()).toFloat()
                val p = if (dur > 0f) ((o?.positionMs() ?: SongPlayer.getCurrentPosition()) / dur).coerceIn(0f, 1f) else 0f
                drawRect(Color.White.copy(alpha = 0.16f))
                drawRect(Color.White.copy(alpha = 0.92f), size = size.copy(width = size.width * p))
            }
        }
    }
}


@Composable
fun Snackbar(showMessage : String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(AppText),
        contentAlignment = Alignment.Center
    ){
        Text(
            fontWeight = FontWeight.W500,
            fontSize = 14.sp,
            color = com.music.spotui.ui.theme.AppBackground,
            text = showMessage
        )
    }
}


/** What the mini player shows of a song: the crossfade's key, so the old one fades with its own text. */
private data class MiniSong(val title: String, val singer: String, val cover: String)
