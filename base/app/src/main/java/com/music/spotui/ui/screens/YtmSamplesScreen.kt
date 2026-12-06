package com.music.spotui.ui.screens

import android.content.Intent
import android.view.TextureView
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.power.EnergySettings
import app.myspoti.ytmusic.YtmParse
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DoubleLikeRequest
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.di.rememberSaved
import com.music.spotui.ui.components.AddToPlaylistSheet
import com.music.spotui.ui.components.DualCoverBox
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.doubleLikeHold
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.video.MusicVideoController
import com.music.spotui.video.YouTubeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator

/**
 * Native YouTube Music `Samples` screen (FigCraft `09_Ytm_Native_Samples`).
 *
 * Full-screen vertical pager of short music video clips with:
 * - Auto-play of the active clip and lifecycle-safe ExoPlayer release when leaving the tab
 * - Right action rail: Like (short-tap single YTM like + hold-to-Double-Like), Add to playlist,
 *   Share, Play full track
 * - Bottom scrim, album art, title/artist, and `"Слушать полностью"` pill
 * - Automatic `continuation` pagination near the end of the feed
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun YtmSamplesScreen(navController: NavController) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val account by AccountRepository.status.collectAsState()
    val samplesState by DualHomeRepository.samplesState.collectAsState()

    var showYtmLogin by remember { mutableStateOf(false) }
    var addToPlaylistSong by remember { mutableStateOf<SongsModel?>(null) }
    var muted by remember { mutableStateOf(false) }
    var userPaused by remember { mutableStateOf(false) }
    var activeVideoId by remember { mutableStateOf<String?>(null) }
    var firstFrameVideoId by remember { mutableStateOf<String?>(null) }
    var loadingStreamForId by remember { mutableStateOf<String?>(null) }

    val exoPlayer = remember(context) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(3_000, 15_000, 350, 800)
            .build()
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        ExoPlayer.Builder(context.applicationContext)
            .setLoadControl(loadControl)
            .build().apply {
                setAudioAttributes(attrs, true)
                repeatMode = Player.REPEAT_MODE_ONE
                playWhenReady = true
            }
    }

    // Track first frame for smooth poster-to-video crossfade.
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameVideoId = activeVideoId
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.stop()
            exoPlayer.release()
        }
    }

    // Pause on app background / restore on resume.
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> exoPlayer.pause()
                Lifecycle.Event.ON_RESUME -> {
                    if (!PlayerSheet.open.value && !userPaused && activeVideoId != null) {
                        if (SongPlayer.isPlaying()) SongPlayer.pause(by = "samples")
                        if (LocalPlayer.active.value) LocalPlayer.pause()
                        exoPlayer.play()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val playerSheetOpen = PlayerSheet.open.value
    LaunchedEffect(playerSheetOpen, exoPlayer) {
        if (playerSheetOpen) {
            userPaused = true
            exoPlayer.pause()
        }
    }

    LaunchedEffect(muted) {
        exoPlayer.volume = if (muted) 0f else 1f
    }

    LaunchedEffect(account.ytmConnected) {
        if (account.ytmConnected) {
            DualHomeRepository.loadSamples()
        }
    }

    if (showYtmLogin) {
        YtmSignInDialog(onDismiss = { showYtmLogin = false })
    }
    addToPlaylistSong?.let { song ->
        AddToPlaylistSheet(
            song = song,
            context = context,
            onDismiss = { addToPlaylistSong = null },
        )
    }

    val hasMiniPlayer = Graph.currentSongState.title.value.isNotBlank()
    val bottomInset = (if (hasMiniPlayer) 144.dp else 82.dp) +
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground),
    ) {
        when {
            !account.ytmConnected -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(top = 12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.nav_samples),
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    YtmNativeConnectCard { showYtmLogin = true }
                }
            }

            samplesState.loading && samplesState.items.isEmpty() -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                }
                SamplesTopBar(muted = muted, showMute = false, onToggleMute = {})
            }

            samplesState.items.isEmpty() -> {
                SamplesTopBar(muted = muted, showMute = false, onToggleMute = {})
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
                ) {
                    Text(
                        text = "Не удалось загрузить клипы Samples",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Проверьте подключение и обновите ленту.",
                        color = Color(0xFFAAAAAA),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    Button(
                        onClick = { scope.launch { DualHomeRepository.loadSamples(force = true) } },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF030303)),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("Обновить", fontWeight = FontWeight.Bold)
                    }
                }
            }

            else -> {
                val items = samplesState.items
                val pagerState = rememberPagerState(pageCount = { items.size })
                val currentSample = items.getOrNull(pagerState.currentPage)
                val currentVideoId = currentSample?.videoId
                val nextVideoId = items.getOrNull(pagerState.currentPage + 1)?.videoId

                // Load & auto-play active clip; keyed on page+videoId so continuation appends never restart playback.
                LaunchedEffect(pagerState.currentPage, currentVideoId) {
                    val sample = currentSample ?: return@LaunchedEffect
                    userPaused = false
                    activeVideoId = sample.videoId
                    if (firstFrameVideoId != sample.videoId) {
                        firstFrameVideoId = null
                    }
                    loadingStreamForId = sample.videoId

                    if (!PlayerSheet.open.value) {
                        // Pause background audio so sample clip has clean audio focus.
                        if (SongPlayer.isPlaying()) SongPlayer.pause(by = "samples")
                        if (LocalPlayer.active.value) LocalPlayer.pause()
                    }

                    val source = withContext(Dispatchers.IO) {
                        runCatching { buildSampleMediaSource(sample.videoId) }.getOrNull()
                    }
                    if (activeVideoId == sample.videoId) {
                        loadingStreamForId = null
                        if (source != null) {
                            exoPlayer.setMediaSource(source)
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = !userPaused && !PlayerSheet.open.value
                        } else {
                            exoPlayer.stop()
                        }
                    }
                }

                // Prefetch next item info in background without disturbing active playback.
                LaunchedEffect(pagerState.currentPage, nextVideoId) {
                    val nextId = nextVideoId ?: return@LaunchedEffect
                    withContext(Dispatchers.IO) {
                        runCatching {
                            YouTubeSource.info("https://www.youtube.com/watch?v=$nextId")
                        }
                    }
                }

                LaunchedEffect(pagerState.currentPage, items.size, samplesState.continuation, samplesState.loadingMore) {
                    if (YtmNativeLogic.shouldLoadMoreSamples(
                            currentPage = pagerState.currentPage,
                            totalPages = items.size,
                            continuation = samplesState.continuation,
                            loadingMore = samplesState.loadingMore,
                        )
                    ) {
                        DualHomeRepository.loadMoreSamples()
                    }
                }

                VerticalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    key = { idx -> items.getOrNull(idx)?.videoId ?: idx },
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val sample = items[page]
                    val isCurrent = page == pagerState.currentPage
                    val showVideo = isCurrent && firstFrameVideoId == sample.videoId
                    val liked = rememberSaved("ytmusic:track:${sample.videoId}")

                    SamplePageItem(
                        sample = sample,
                        exoPlayer = exoPlayer,
                        isCurrent = isCurrent,
                        showVideo = showVideo,
                        isBuffering = isCurrent && loadingStreamForId == sample.videoId && !showVideo,
                        isPaused = isCurrent && userPaused,
                        liked = liked,
                        bottomInset = bottomInset,
                        onTogglePlayPause = {
                            if (isCurrent) {
                                userPaused = !userPaused
                                exoPlayer.playWhenReady = !userPaused
                            }
                        },
                        onSingleLike = {
                            val durMs = YtmParse.lengthMs(sample.durationText) ?: 0L
                            DualCatalogService.toggleSingleLike(
                                service = ServiceSource.YTM,
                                id = sample.videoId,
                                title = sample.title,
                                artist = sample.artist,
                                durationMs = durMs,
                                liked = !liked,
                            )
                        },
                        onAddToPlaylist = {
                            addToPlaylistSong = YtmNativeLogic.sampleToSongsModel(sample)
                        },
                        onShare = {
                            val shareText = YtmNativeLogic.sampleShareText(sample)
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, sample.title)
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            context.startActivity(Intent.createChooser(send, context.getString(R.string.context_menu_share)))
                        },
                        onPlayFull = {
                            userPaused = true
                            exoPlayer.pause()
                            YtmPlayback.playVideo(YtmNativeLogic.sampleToVideoClip(sample))
                            PlayerSheet.show()
                        },
                    )
                }

                SamplesTopBar(
                    muted = muted,
                    showMute = true,
                    onToggleMute = { muted = !muted },
                )
            }
        }
    }
}

@Composable
private fun SamplesTopBar(
    muted: Boolean,
    showMute: Boolean,
    onToggleMute: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(R.string.nav_samples),
            color = Color.White,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
        )
        if (showMute) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color(0x990B0B0E))
                    .border(1.dp, Color(0x24FFFFFF), CircleShape)
                    .clickable(onClick = onToggleMute),
            ) {
                Icon(
                    imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SamplePageItem(
    sample: YtmParse.YtmSampleItem,
    exoPlayer: ExoPlayer,
    isCurrent: Boolean,
    showVideo: Boolean,
    isBuffering: Boolean,
    isPaused: Boolean,
    liked: Boolean,
    bottomInset: androidx.compose.ui.unit.Dp,
    onTogglePlayPause: () -> Unit,
    onSingleLike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onShare: () -> Unit,
    onPlayFull: () -> Unit,
) {
    var textureView by remember { mutableStateOf<TextureView?>(null) }

    DisposableEffect(exoPlayer, textureView, isCurrent) {
        val tv = textureView
        if (isCurrent && tv != null) {
            exoPlayer.setVideoTextureView(tv)
        }
        onDispose {
            if (tv != null) {
                exoPlayer.clearVideoTextureView(tv)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.YtmBackground)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTogglePlayPause,
            ),
    ) {
        if (isCurrent) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { textureView = it }
                },
                onRelease = { tv ->
                    if (textureView === tv) textureView = null
                    exoPlayer.clearVideoTextureView(tv)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Poster cover behind/until the first video frame renders.
        AnimatedVisibility(
            visible = !showVideo,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (sample.thumbnailUrl.isNotBlank()) {
                    GlideImage(
                        transition = CrossFade,
                        model = sample.thumbnailUrl,
                        contentDescription = sample.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x55030303)),
                )
            }
        }

        // Top subtle scrim for "Samples" title readability.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x99030303),
                        1f to Color.Transparent,
                    ),
                ),
        )

        // Bottom scrim matching FigCraft `BottomScrim`.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.50f to Color(0xB3030303),
                        1.0f to Color(0xF5030303),
                    ),
                ),
        )

        if (isPaused) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color(0xAA0B0B0E)),
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
        } else if (isBuffering) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.85f),
                strokeWidth = 2.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp),
            )
        }

        // Bottom track metadata + "Слушать полностью" CTA (left) and action rail (right).
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(start = 18.dp, end = 12.dp, bottom = bottomInset),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp, bottom = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DualCoverBox(
                        coverUri = sample.thumbnailUrl,
                        fallbackColorArgb = 0xFF212121L,
                        fallbackTitle = sample.title,
                        cornerRadius = 6.dp,
                        modifier = Modifier.size(48.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = sample.title,
                            color = Color.White,
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (sample.artist.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = sample.artist,
                                color = Color(0xFFD4D4D8),
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .pressable(0.95f, onClick = onPlayFull)
                        .padding(horizontal = 18.dp),
                ) {
                    Text(
                        text = "Слушать полностью",
                        color = Color(0xFF030303),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            // Right Action Rail (Like with hold-to-Double-Like, Add to playlist, Share, Play)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SampleLikeRailButton(
                    liked = liked,
                    sample = sample,
                    onSingleTap = onSingleLike,
                )
                SampleRailButton(
                    icon = Icons.Default.Add,
                    label = "В список",
                    onClick = onAddToPlaylist,
                )
                SampleRailButton(
                    icon = Icons.Outlined.Share,
                    label = "Поделиться",
                    onClick = onShare,
                )
                SampleRailButton(
                    icon = Icons.Default.PlayArrow,
                    label = "Слушать",
                    onClick = onPlayFull,
                )
            }
        }
    }
}

@Composable
private fun SampleLikeRailButton(
    liked: Boolean,
    sample: YtmParse.YtmSampleItem,
    onSingleTap: () -> Unit,
) {
    val durMs = remember(sample.durationText) { YtmParse.lengthMs(sample.durationText) ?: 0L }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.width(68.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(0x990B0B0E))
                .border(
                    width = 1.dp,
                    color = if (liked) OrpheusColors.YtmAccent.copy(alpha = 0.65f) else Color(0x24FFFFFF),
                    shape = CircleShape,
                )
                .doubleLikeHold(
                    requestProvider = {
                        DoubleLikeRequest(
                            service = ServiceSource.YTM,
                            trackId = sample.videoId,
                            title = sample.title,
                            artist = sample.artist,
                            album = sample.albumTitle,
                            durationMs = durMs,
                            currentlyLiked = liked,
                        )
                    },
                    onSingleTap = onSingleTap,
                ),
        ) {
            Icon(
                imageVector = if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = "Лайк",
                tint = if (liked) OrpheusColors.YtmAccent else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = "Лайк",
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun SampleRailButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .width(68.dp)
            .pressable(0.92f, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(0x990B0B0E))
                .border(1.dp, Color(0x24FFFFFF), CircleShape),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildSampleMediaSource(videoId: String): MediaSource? {
    val url = "https://www.youtube.com/watch?v=$videoId"
    val info = YouTubeSource.info(url)
    val maxHeight = minOf(if (DataSaver.metered) 480 else 720, EnergySettings.state.value.policy.videoMaxHeight)

    fun httpFactory(streamUrl: String): DefaultHttpDataSource.Factory {
        val headers = MusicVideoController.streamHeaders(streamUrl)
        return DefaultHttpDataSource.Factory()
            .apply { headers["User-Agent"]?.let { setUserAgent(it) } }
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
    }

    val videoOnly = info.videoOnlyStreams.filter { it.height in 1..1080 }
    val pickedVideo = (videoOnly.filter { it.height <= maxHeight }.ifEmpty { videoOnly })
        .maxWithOrNull(
            compareBy<org.schabi.newpipe.extractor.stream.VideoStream> { it.height }
                .thenBy { if (it.format == MediaFormat.MPEG_4) 1 else 0 },
        )
    val pickedAudio = info.audioStreams.filter { it.format == MediaFormat.M4A }
        .ifEmpty { info.audioStreams }
        .filter { it.averageBitrate in 1..160 }
        .maxByOrNull { it.averageBitrate }
        ?: info.audioStreams.minByOrNull { it.averageBitrate }

    if (pickedVideo != null && pickedAudio != null) {
        val vFactory = httpFactory(pickedVideo.content)
        val vItag = pickedVideo.itagItem
        val vSource = if (vItag != null) {
            val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(pickedVideo.content, vItag, info.duration)
            DashMediaSource.Factory(vFactory).createMediaSource(DashManifestParser().parse(pickedVideo.content.toUri(), mpd.byteInputStream()), MediaItem.fromUri(pickedVideo.content))
        } else {
            ProgressiveMediaSource.Factory(vFactory).createMediaSource(MediaItem.fromUri(pickedVideo.content))
        }

        val aFactory = httpFactory(pickedAudio.content)
        val aItag = pickedAudio.itagItem
        val aSource = if (aItag != null) {
            val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(pickedAudio.content, aItag, info.duration)
            DashMediaSource.Factory(aFactory).createMediaSource(DashManifestParser().parse(pickedAudio.content.toUri(), mpd.byteInputStream()), MediaItem.fromUri(pickedAudio.content))
        } else {
            ProgressiveMediaSource.Factory(aFactory).createMediaSource(MediaItem.fromUri(pickedAudio.content))
        }
        return MergingMediaSource(true, vSource, aSource)
    }

    // Fallback to muxed video+audio stream if separate streams are unavailable.
    val muxed = info.videoStreams.filter { it.height in 1..1080 }
        .let { list -> list.filter { it.height <= maxHeight }.ifEmpty { list } }
        .maxByOrNull { it.height }
        ?: return null
    return ProgressiveMediaSource.Factory(httpFactory(muxed.content))
        .createMediaSource(MediaItem.fromUri(muxed.content))
}
