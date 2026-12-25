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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import androidx.media3.common.VideoSize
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
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.AccountStatus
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
import com.music.spotui.ui.components.SampleVideoGeometry
import com.music.spotui.ui.components.ServiceInlineIcon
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
    var playback by remember { mutableStateOf(SamplePlaybackState()) }
    val accountKey = samplesAccountIdentity(account)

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
                playWhenReady = false
            }
    }

    val controller = remember(exoPlayer) {
        SamplePlaybackController(
            sink = object : SamplePlaybackSink {
                override fun stopAndClear() {
                    exoPlayer.playWhenReady = false
                    exoPlayer.stop()
                    exoPlayer.clearMediaItems()
                }

                override fun setPlayWhenReady(playing: Boolean) {
                    exoPlayer.playWhenReady = playing
                }

                override fun pauseMainAudio() {
                    when (sampleMainAudioTarget(SongPlayer.isPlaying(), LocalPlayer.active.value)) {
                        SampleMainAudioTarget.SONG_PLAYER -> SongPlayer.pause(by = "samples")
                        SampleMainAudioTarget.LOCAL_PLAYER -> LocalPlayer.pause()
                        SampleMainAudioTarget.NONE -> Unit
                    }
                }
            },
            onState = { playback = it },
        )
    }

    // Track first frame for smooth poster-to-video crossfade; a frame binds only to its own source.
    DisposableEffect(exoPlayer, controller) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                controller.onRenderedFirstFrame(exoPlayer.currentMediaItem?.mediaId)
            }
        }
        exoPlayer.addListener(listener)
        controller.onEnterFeed()
        onDispose {
            exoPlayer.removeListener(listener)
            controller.onLeaveFeed()
            exoPlayer.release()
        }
    }

    // Pause on app background / restore on resume through the same autoplay gate.
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> controller.onPause()
                Lifecycle.Event.ON_RESUME -> controller.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            controller.onResume()
        } else {
            controller.onPause()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val playerSheetOpen = PlayerSheet.open.value
    LaunchedEffect(playerSheetOpen, controller) {
        controller.onSheetChanged(playerSheetOpen)
    }

    LaunchedEffect(muted) {
        exoPlayer.volume = if (muted) 0f else 1f
    }

    LaunchedEffect(account.ytmConnected, accountKey, controller) {
        controller.onAccountChanged(accountKey)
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
    val showBackButton = AppModePref.mode == AppMode.HUB && navController.previousBackStackEntry != null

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
                SamplesTopBar(
                    muted = muted,
                    showMute = false,
                    showBack = showBackButton,
                    onBack = { navController.popBackStack() },
                    onToggleMute = {},
                )
            }

            samplesState.items.isEmpty() -> {
                SamplesTopBar(
                    muted = muted,
                    showMute = false,
                    showBack = showBackButton,
                    onBack = { navController.popBackStack() },
                    onToggleMute = {},
                )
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
                var automatic by remember(currentVideoId, accountKey) { mutableStateOf(false) }

                // Load & auto-play active clip; keyed on page+videoId so continuation appends never restart playback.
                LaunchedEffect(pagerState.currentPage, currentVideoId, accountKey, controller) {
                    val sample = currentSample
                    if (sample == null) {
                        controller.onPageSelected(null, accountKey)
                        return@LaunchedEffect
                    }
                    val token = controller.onPageSelected(sample.videoId, accountKey)

                    val source = withContext(Dispatchers.IO) {
                        runCatching { buildSampleMediaSource(sample) }.getOrNull()
                    }
                    controller.onSourceLoaded(token, sample.videoId, source != null) {
                        if (source != null) {
                            automatic = source.second
                            exoPlayer.setMediaSource(source.first)
                            exoPlayer.prepare()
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
                    val showVideo = isCurrent && playback.firstFrameVideoId == sample.videoId
                    val liked = rememberSaved("ytmusic:track:${sample.videoId}")

                    SamplePageItem(
                        sample = sample,
                        exoPlayer = exoPlayer,
                        isCurrent = isCurrent,
                        showVideo = showVideo,
                        isBuffering = isCurrent && playback.loadingVideoId == sample.videoId && !showVideo,
                        isPaused = isCurrent && playback.userPaused,
                        liked = liked,
                        bottomInset = bottomInset,
                        onTogglePlayPause = {
                            if (isCurrent) {
                                controller.onTogglePlayPause()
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
                            controller.onPlayFull()
                            YtmPlayback.playVideo(YtmNativeLogic.sampleToVideoClip(sample))
                            PlayerSheet.show()
                        },
                    )
                }

                SamplesTopBar(
                    muted = muted,
                    showMute = true,
                    previewLabel = if (automatic || samplesState.isFallback) "Фрагмент Orpheus" else null,
                    showBack = showBackButton,
                    onBack = { navController.popBackStack() },
                    onToggleMute = { muted = !muted },
                )
            }
        }
    }
}

@Composable
private fun SamplesTopBar(
    previewLabel: String? = null,
    muted: Boolean,
    showMute: Boolean,
    showBack: Boolean = false,
    onBack: () -> Unit = {},
    onToggleMute: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xA60B0914), Color.Transparent),
                ),
            )
            .statusBarsPadding()
            .padding(start = if (showBack) 6.dp else 20.dp, end = 20.dp, top = 8.dp, bottom = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showBack) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onBack)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Вернуться в Обзор"
                        },
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column {
                Text(
                    text = stringResource(R.string.nav_samples),
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                )
                previewLabel?.let { Text(it, color = Color.White, fontSize = 11.sp) }
            }
            if (showBack) {
                ServiceInlineIcon(service = ServiceSource.YTM, size = 16.dp)
            }
        }
        if (showMute) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleMute)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (muted) "Включить звук" else "Выключить звук"
                    },
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0x990B0B0E))
                        .border(1.dp, Color(0x24FFFFFF), CircleShape),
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
    var videoAspect by remember(sample.videoId) { mutableStateOf<Float?>(null) }

    DisposableEffect(exoPlayer, sample.videoId, isCurrent) {
        if (!isCurrent) {
            onDispose {}
        } else {
            fun update(videoSize: VideoSize) {
                videoAspect = SampleVideoGeometry.aspectRatio(
                    width = videoSize.width,
                    height = videoSize.height,
                    pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
                )
            }
            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) = update(videoSize)
            }
            exoPlayer.addListener(listener)
            update(exoPlayer.videoSize)
            onDispose { exoPlayer.removeListener(listener) }
        }
    }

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
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                val aspect = videoAspect
                val videoModifier = if (aspect != null) {
                    val fit = SampleVideoGeometry.fitContain(
                        maxWidth = maxWidth.value,
                        maxHeight = maxHeight.value,
                        aspectRatio = aspect,
                    )
                    Modifier.size(fit.width.dp, fit.height.dp)
                } else {
                    Modifier.fillMaxSize()
                }
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { textureView = it }
                    },
                    onRelease = { tv ->
                        if (textureView === tv) textureView = null
                        exoPlayer.clearVideoTextureView(tv)
                    },
                    modifier = videoModifier,
                )
            }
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
private fun buildSampleMediaSource(sample: YtmParse.YtmSampleItem): Pair<MediaSource, Boolean>? {
    val videoId = sample.videoId
    val url = "https://www.youtube.com/watch?v=$videoId"
    val info = YouTubeSource.info(url)
    val duration = info.duration.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000)
        ?: YtmParse.lengthMs(sample.durationText)
    fun preview(source: MediaSource): Pair<MediaSource, Boolean> {
        val window = YtmNativeLogic.samplePreviewClip(sample, duration) ?: return source to false
        if (window.endMs > Long.MAX_VALUE / 1000) return source to false
        return androidx.media3.exoplayer.source.ClippingMediaSource.Builder(source)
            .setStartPositionMs(window.startMs)
            .setEndPositionMs(window.endMs)
            .build() to window.autoSelected
    }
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
        val vItem = MediaItem.fromUri(pickedVideo.content).buildUpon().setMediaId(videoId).build()
        val vSource = if (vItag != null) {
            val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(pickedVideo.content, vItag, info.duration)
            DashMediaSource.Factory(vFactory).createMediaSource(DashManifestParser().parse(pickedVideo.content.toUri(), mpd.byteInputStream()), vItem)
        } else {
            ProgressiveMediaSource.Factory(vFactory).createMediaSource(vItem)
        }

        val aFactory = httpFactory(pickedAudio.content)
        val aItag = pickedAudio.itagItem
        val aItem = MediaItem.fromUri(pickedAudio.content).buildUpon().setMediaId(videoId).build()
        val aSource = if (aItag != null) {
            val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(pickedAudio.content, aItag, info.duration)
            DashMediaSource.Factory(aFactory).createMediaSource(DashManifestParser().parse(pickedAudio.content.toUri(), mpd.byteInputStream()), aItem)
        } else {
            ProgressiveMediaSource.Factory(aFactory).createMediaSource(aItem)
        }
        return preview(MergingMediaSource(true, vSource, aSource))
    }

    // Fallback to muxed video+audio stream if separate streams are unavailable.
    val muxed = info.videoStreams.filter { it.height in 1..1080 }
        .let { list -> list.filter { it.height <= maxHeight }.ifEmpty { list } }
        .maxByOrNull { it.height }
        ?: return null
    val muxedItem = MediaItem.fromUri(muxed.content).buildUpon().setMediaId(videoId).build()
    return preview(ProgressiveMediaSource.Factory(httpFactory(muxed.content))
        .createMediaSource(muxedItem))
}

/** The single Samples autoplay rule: start only when every condition holds. */
internal fun canAutoplay(
    resumed: Boolean,
    readyVideoId: String?,
    currentVideoId: String?,
    userPaused: Boolean,
    sheetOpen: Boolean,
    attachedAccountKey: String?,
    accountKey: String?,
): Boolean = resumed &&
    readyVideoId != null &&
    readyVideoId == currentVideoId &&
    !userPaused &&
    !sheetOpen &&
    attachedAccountKey != null &&
    attachedAccountKey == accountKey

/** Groups the main players so Samples never pauses the same player twice or touches it off-screen. */
internal enum class SampleMainAudioTarget { NONE, SONG_PLAYER, LOCAL_PLAYER }

internal fun sampleMainAudioTarget(songPlaying: Boolean, localActive: Boolean): SampleMainAudioTarget = when {
    // SongPlayer.pause already pauses LocalPlayer when it is the active owner.
    songPlaying -> SampleMainAudioTarget.SONG_PLAYER
    localActive -> SampleMainAudioTarget.LOCAL_PLAYER
    else -> SampleMainAudioTarget.NONE
}

/** Identity of the connected YTM profile, part of every autoplay decision. */
internal fun samplesAccountIdentity(account: AccountStatus): String =
    listOf(account.ytmAccountKey.orEmpty(), account.ytmUser.orEmpty(), account.ytmConnected.toString())
        .joinToString("|")

internal data class SamplePlaybackState(
    val userPaused: Boolean = false,
    val activeVideoId: String? = null,
    val readyVideoId: String? = null,
    val loadingVideoId: String? = null,
    val firstFrameVideoId: String? = null,
    val accountKey: String? = null,
)

/** Thin interface over the ExoPlayer instance so the controller rules stay testable on the JVM. */
internal interface SamplePlaybackSink {
    /** Silence, stop and clear the attached source; the next attach starts from a clean player. */
    fun stopAndClear()

    fun setPlayWhenReady(playing: Boolean)

    /** Pauses whichever main player owns audio; a no-op when neither is active. */
    fun pauseMainAudio()
}

/**
 * Owns every Samples playback decision: which clip is active, whether its source may attach,
 * which clip gets a frame, and the single autoplay check on every trigger (load, resume,
 * sheet close, pause toggle). Leaving the feed or switching accounts stops and clears the
 * previous source and invalidates loads still in flight.
 */
internal class SamplePlaybackController(
    private val sink: SamplePlaybackSink,
    private val onState: (SamplePlaybackState) -> Unit,
) {
    private var state = SamplePlaybackState()
    private var generation = 0L
    private var inFeed = false
    private var resumed = false
    private var sheetOpen = false
    private var accountKey: String? = null

    fun onEnterFeed() {
        inFeed = true
        onState(state)
    }

    fun onLeaveFeed() {
        inFeed = false
        generation += 1
        sink.stopAndClear()
        state = state.copy(
            activeVideoId = null,
            readyVideoId = null,
            loadingVideoId = null,
            firstFrameVideoId = null,
        )
        onState(state)
    }

    fun onPageSelected(videoId: String?, accountKey: String?): Long {
        generation += 1
        this.accountKey = accountKey
        sink.stopAndClear()
        state = SamplePlaybackState(
            userPaused = false,
            activeVideoId = videoId,
            loadingVideoId = videoId,
            firstFrameVideoId = null,
            accountKey = accountKey,
        )
        onState(state)
        // Off-screen or while the sheet is open nothing may touch the main players.
        if (inFeed && !sheetOpen && videoId != null) sink.pauseMainAudio()
        return generation
    }

    fun onAccountChanged(accountKey: String?) {
        if (this.accountKey == accountKey) return
        generation += 1
        sink.stopAndClear()
        this.accountKey = accountKey
        state = state.copy(
            activeVideoId = null,
            readyVideoId = null,
            loadingVideoId = null,
            firstFrameVideoId = null,
            accountKey = accountKey,
        )
        onState(state)
    }

    /** Returns whether the load is still current; an accepted source is attached from here. */
    fun onSourceLoaded(
        token: Long,
        videoId: String,
        hasSource: Boolean,
        attach: () -> Unit,
    ): Boolean {
        if (token != generation || !inFeed) return false
        if (state.activeVideoId != videoId) return false
        if (!hasSource) {
            sink.stopAndClear()
            state = state.copy(readyVideoId = null, loadingVideoId = null)
            onState(state)
            return false
        }
        state = state.copy(readyVideoId = videoId, loadingVideoId = null)
        attach()
        onState(state)
        maybeAutoplay()
        return true
    }

    fun onRenderedFirstFrame(mediaId: String?) {
        val current = state.activeVideoId ?: return
        if (state.readyVideoId != current) return
        if (mediaId != current) return
        if (state.firstFrameVideoId == current) return
        state = state.copy(firstFrameVideoId = current)
        onState(state)
    }

    fun onResume() {
        resumed = true
        if (!inFeed) return
        if (accountKey == null) return
        maybeAutoplay()
    }

    fun onPause() {
        resumed = false
        if (!inFeed) return
        sink.setPlayWhenReady(false)
    }

    fun onSheetChanged(open: Boolean) {
        sheetOpen = open
        if (!inFeed) return
        if (open) {
            if (!state.userPaused) state = state.copy(userPaused = true)
            sink.setPlayWhenReady(false)
            onState(state)
            return
        }
        // Closing the sheet only resumes when nothing else forbids it and audio was not
        // explicitly held by the user or by the "play full" handoff.
        if (state.userPaused) return
        maybeAutoplay()
    }

    fun onTogglePlayPause() {
        if (!inFeed) return
        val next = !state.userPaused
        state = state.copy(userPaused = next)
        if (next) sink.setPlayWhenReady(false) else maybeAutoplay()
        onState(state)
    }

    fun onPlayFull() {
        state = state.copy(userPaused = true, readyVideoId = null)
        sink.setPlayWhenReady(false)
        onState(state)
        generation += 1
    }

    private fun maybeAutoplay() {
        val allowed = canAutoplay(
            resumed = resumed,
            readyVideoId = state.readyVideoId,
            currentVideoId = state.activeVideoId,
            userPaused = state.userPaused,
            sheetOpen = sheetOpen,
            attachedAccountKey = accountKey,
            accountKey = state.accountKey,
        )
        if (allowed && inFeed) sink.setPlayWhenReady(true)
    }
}
