package com.music.spotui.ui.screens

import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.power.EnergySettings
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.music.spotui.ai.AiDjSessionManager
import com.music.spotui.ai.AiDjSessionState
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.PreferredMediaMode
import com.music.spotui.data.repository.DoubleLikeRequest
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.Palette
import com.music.spotui.di.SleepTimerFormat
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.AddToPlaylistSheet
import com.music.spotui.ui.components.ArtistChooser
import com.music.spotui.ui.components.ArtworkBoundsGeometry
import com.music.spotui.ui.components.ArtworkSizeCache
import com.music.spotui.ui.components.CanvasPlayer
import com.music.spotui.ui.components.DoubleLikeHeartButton
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.HeartGlyph
import com.music.spotui.ui.components.OrpheusElapsedLabel
import com.music.spotui.ui.components.OrpheusMediaSwitchPill
import com.music.spotui.ui.components.OrpheusScaleScrubber
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.PlaybackSpeedNote
import com.music.spotui.ui.components.PortraitClipOverlay
import com.music.spotui.ui.components.QualitySheet
import com.music.spotui.ui.components.RepeatIcons
import com.music.spotui.ui.components.SavedInSheet
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.ShareCard
import com.music.spotui.ui.components.ShareTarget
import com.music.spotui.ui.components.SleepTimerSheet
import com.music.spotui.ui.components.SongBlendCover
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SpotifyCode
import com.music.spotui.ui.components.StatsForNerdsSheet
import com.music.spotui.ui.components.VideoFullscreenOverlay
import com.music.spotui.ui.components.VideoSurface
import com.music.spotui.ui.components.rememberClipScrubberState
import com.music.spotui.ui.components.activeDeviceIcon
import com.music.spotui.ui.components.activeDeviceLabel
import com.music.spotui.ui.components.drawMixZone
import com.music.spotui.ui.components.isPlayingDownloaded
import com.music.spotui.ui.components.mixBeat
import com.music.spotui.ui.components.mixSqueeze
import com.music.spotui.ui.components.mixWave
import com.music.spotui.ui.components.orpheusCoverBackdrop
import com.music.spotui.ui.components.playingSourceLabel
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.rememberArtistCredit
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.components.rememberMixCue
import com.music.spotui.ui.components.rememberMixPulse
import com.music.spotui.ui.components.rememberPullToDismiss
import com.music.spotui.ui.components.rememberSongBlend
import com.music.spotui.ui.components.savedSomewhere
import com.music.spotui.ui.components.shouldKeepClipScreenOn
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.components.zoneOn
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.LocalPageSettled
import com.music.spotui.ui.navigation.LocalPlayerReveal
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.confirmedTrackIdForDisplay
import com.music.spotui.ui.viewmodel.confirmedTrackIdFromUri
import com.music.spotui.video.ClipDisplayPhase
import com.music.spotui.video.ClipErrorKind
import com.music.spotui.video.MediaIntent
import com.music.spotui.video.MediaSessionState
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalGlideComposeApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(navController: NavController) {
    val playerViewModel: PlayerViewModel = viewModel()
    val np by SongPlayer.nowPlaying
    val songTitle = playerViewModel.currentSongTitle.value
    val songSinger = playerViewModel.currentSongSinger.value
    val rawSongCoverUri = playerViewModel.currentSongCoverUri.value
    // § 7.3: Single unified poster model shared by Audio, clip-loading, and clip-error states.
    val songPoster = remember(rawSongCoverUri, np.uri) {
        app.myspoti.api.resolveYtmFullPoster(
            candidates = app.myspoti.api.YtmPosterCatalog.candidatesFor(np.uri),
            fallbackCoverUri = rawSongCoverUri,
            uriOrUrl = np.uri,
        )
    }
    val songCoverUri = songPoster.primaryUrl
    // The swipe's side pages show the actual neighbours of the queue playing locally (real order and
    // repeat). Only online Spotify keeps the engine's own prev/next; the local player never sets them.
    val localActive = LocalPlayer.active.value
    val localNeighbours = if (localActive) LocalPlayer.neighbourTracks() else null to null
    val prevLocalNeighbour: LocalTrack? = if (localActive) localNeighbours.first else null
    val nextLocalNeighbour: LocalTrack? = if (localActive) localNeighbours.second else null
    val songPlayingState = playerViewModel.currentSongPlayingState.value
    val audioBuffering = SongPlayer.isBuffering
    val adPlaying = SongPlayer.adPlaying
    val songId = playerViewModel.currentSongId.value
    val context = LocalContext.current
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val aiDjState by AiDjSessionManager.state.collectAsStateWithLifecycle()
    val isLiked = playerViewModel.likeState
    val titleScope = rememberCoroutineScope()

    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var showAddToPlaylist by rememberSaveable { mutableStateOf(false) }
    var showOptionsSheet by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    val sleepEndsAt by SongPlayer.sleepEndsAt
    val sleepTimerLabel = rememberSleepTimerLabel(sleepEndsAt)

    val mv = MusicVideoController
    val session = mv.session
    val mediaState by session.state.collectAsStateWithLifecycle()
    BackHandler(enabled = showOptionsSheet) { showOptionsSheet = false }
    BackHandler(enabled = showAddToPlaylist && !showOptionsSheet) { showAddToPlaylist = false }
    BackHandler(enabled = showQueue && !showAddToPlaylist && !showOptionsSheet) { showQueue = false }
    BackHandler(enabled = showLyrics && !showQueue && !showAddToPlaylist && !showOptionsSheet) { showLyrics = false }
    BackHandler(enabled = mediaState.qualityMenuVisible && !mediaState.fullscreen && !showLyrics && !showQueue && !showAddToPlaylist && !showOptionsSheet) {
        session.dispatch(MediaIntent.DismissQualityMenu)
    }
    BackHandler(enabled = mediaState.canvasClean && !showLyrics && !showQueue && !showAddToPlaylist && !showOptionsSheet && !mediaState.fullscreen) {
        session.dispatch(MediaIntent.ExitCanvasClean)
    }

    // Cover-matched matte glow colors
    var coverColor by remember(songCoverUri) {
        mutableStateOf(Palette.cachedSecond(songCoverUri) ?: OrpheusColors.Background)
    }
    var tintColor by remember(songCoverUri) { mutableStateOf(Palette.cachedFirst(songCoverUri)) }
    LaunchedEffect(songCoverUri) {
        if (songCoverUri.isNotBlank()) Palette().extractCoverColors(context, songCoverUri) { tint, glow ->
            tintColor = tint
            coverColor = glow
        }
    }
    val dominantColor by animateColorAsState(coverColor, tween(450), label = "cover")
    val backdropColor by animateColorAsState(tintColor ?: coverColor, tween(450), label = "backdrop")

    val blend = rememberSongBlend()
    val outgoing = blend?.takeIf { it.outgoingWords }?.song
    val mixCue = rememberMixCue()
    val mixPulse = rememberMixPulse(mixCue)
    val outgoingBackdrop = remember(blend) { backdropColor }

    val shuffle = playerViewModel.shuffleState.value
    val queueSongs = playerViewModel.queue.value
    val isYtm = np.uri.startsWith("ytmusic:track:")
    val service = if (isYtm) ServiceSource.YTM else ServiceSource.SPOTIFY
    val ytmVideoId = remember(np.uri) {
        if (isYtm) np.uri.removePrefix("ytmusic:track:").substringBefore('|').trim() else ""
    }
    val currentTrack = queueSongs.firstOrNull { it.id == songId }
    val actualTrackId = confirmedTrackIdFromUri(np.uri)
    val displayedTrackId = confirmedTrackIdForDisplay(np.uri, songId)
    val activeVideoTrackKey = when {
        isYtm && ytmVideoId.isNotBlank() -> "ytm:$ytmVideoId"
        actualTrackId.isNotBlank() -> actualTrackId
        else -> ""
    }

    LaunchedEffect(displayedTrackId) {
        if (displayedTrackId.isNotBlank()) ArtistChooser.prefetch(displayedTrackId)
    }

    val frame = rememberFrameClock(
        running = (songPlayingState || mediaState.clipOn || com.music.spotui.di.LocalPlayer.active.value) &&
            !showLyrics && !showQueue && !mediaState.fullscreen,
        fps = if (songPlayingState && !audioBuffering) 60 else 4,
        allowHighFps = songPlayingState && !audioBuffering,
    )

    val artworkPagerState = rememberPagerState(initialPage = 1, pageCount = { 3 })
    LaunchedEffect(songId) {
        if (artworkPagerState.currentPage != 1) artworkPagerState.scrollToPage(1)
    }
    var artworkSwiped by remember { mutableStateOf(false) }
    LaunchedEffect(artworkPagerState) {
        artworkPagerState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) artworkSwiped = true
        }
    }
    LaunchedEffect(artworkPagerState) {
        snapshotFlow { artworkPagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page == 1) return@collect
                if (!artworkSwiped) { artworkPagerState.scrollToPage(1); return@collect }
                artworkSwiped = false
                when (page) {
                    2 -> SongPlayer.swipeNext()
                    0 -> SongPlayer.previous()
                }
            }
    }

    // Automatic Canvas resolution (Spotify tracks only when allowed)
    val canvasAllowed = energy.policy.allowCanvas && !com.music.spotui.data.DataSaver.active &&
        !(com.music.spotui.data.DataSaver.metered && com.music.spotui.data.preferences.isCanvasWifiOnly(context))
    val offlineCanvasUrl = remember(displayedTrackId) {
        if (displayedTrackId.isNotBlank()) {
            com.music.spotui.data.offline.OfflineStore.canvasFile(displayedTrackId)
                ?.takeIf { it.isFile && it.length() > 1_024L }
                ?.let { android.net.Uri.fromFile(it).toString() }
        } else null
    }
    LaunchedEffect(displayedTrackId, canvasAllowed, audioBuffering, offlineCanvasUrl) {
        playerViewModel.loadCanvas(
            if (canvasAllowed && offlineCanvasUrl == null) displayedTrackId else "",
            allowFetch = !audioBuffering,
        )
    }
    val canvas = playerViewModel.canvasState.value
    val knownCanvas = remember(displayedTrackId) {
        if (displayedTrackId.isNotBlank()) com.music.spotui.di.Graph.api.knownCanvas(displayedTrackId)?.getOrNull() else null
    }
    val canvasUrl = (offlineCanvasUrl ?: if (canvas.trackId == displayedTrackId) canvas.url else knownCanvas).takeIf {
        canvasAllowed && displayedTrackId.isNotBlank()
    }
    var canvasShown by remember(canvasUrl) {
        mutableStateOf(canvasUrl != null && CanvasPlayer.isReady(canvasUrl))
    }
    val canvasReadyOnScreen = canvasUrl != null && canvasShown

    // Music Video preparation (Spotify + YouTube Music)
    DisposableEffect(mv) {
        mv.attachPlayerScreen()
        SongPlayer.refreshLikedIfStale()
        onDispose { mv.detachPlayerScreen() }
    }
    LaunchedEffect(activeVideoTrackKey, songTitle, audioBuffering) {
        if (!audioBuffering && activeVideoTrackKey.isNotBlank() && com.music.spotui.data.preferences.MusicVideoPref.on) {
            mv.prepare(activeVideoTrackKey, songTitle, songSinger, SongPlayer.getDuration())
        }
    }

    val settled by LocalPageSettled.current
    var mediaReady by remember { mutableStateOf(settled) }
    LaunchedEffect(settled) { if (settled) mediaReady = true }

    val activeMediaKey = if (isYtm && ytmVideoId.isNotBlank()) "ytm:$ytmVideoId" else SongPlayer.currentTrackId
    val playbackFailure by LocalPlayer.ytmPlaybackFailure.collectAsStateWithLifecycle()
    val audioFailure = playbackFailure?.takeIf { localActive && isYtm && it.videoId == ytmVideoId }
    LaunchedEffect(audioFailure, mediaState.fullscreen) {
        if (audioFailure != null && mediaState.fullscreen) session.dispatch(MediaIntent.SetFullscreen(false))
    }

    val canvasKnown = remember(displayedTrackId, canvas) {
        if (displayedTrackId.isNotBlank()) com.music.spotui.di.Graph.api.knownCanvas(displayedTrackId) else null
    }
    val canvasLoading = canvasAllowed && displayedTrackId.isNotBlank() && canvasUrl == null && canvasKnown == null

    val updateTrackContext = MediaIntent.UpdateTrackContext(
        trackKey = activeVideoTrackKey,
        activeMediaTrackKey = activeMediaKey,
        displayedTrackId = displayedTrackId,
        actualTrackId = actualTrackId,
        isYtm = isYtm,
        title = songTitle,
        artist = songSinger,
        durationMs = SongPlayer.getDuration(),
        canvasUrl = canvasUrl,
        canvasFirstFrameShown = canvasShown,
        allowCanvas = canvasAllowed,
        canvasLoading = canvasLoading,
        queueIndex = if (isYtm) com.music.spotui.di.LocalPlayer.currentQueueIndex() else -1,
    )
    val updateUiFlags = MediaIntent.UpdateUiFlags(
        lyricsVisible = showLyrics,
        queueVisible = showQueue,
        pageSettled = mediaReady,
    )
    val updateEnvironment = MediaIntent.UpdateEnvironment(
        playing = songPlayingState || com.music.spotui.di.LocalPlayer.isClipStartHeld(),
        audioBuffering = audioBuffering,
        adPlaying = adPlaying,
        hasRemoteDevice = SongPlayer.activeDevice.value != null,
        dataSaverActive = com.music.spotui.data.DataSaver.active,
        meteredNetwork = com.music.spotui.data.DataSaver.metered,
        musicVideoEnabled = com.music.spotui.data.preferences.MusicVideoPref.on,
        allowBackgroundLookups = energy.policy.allowBackgroundLookups,
        policyMaxHeight = energy.policy.videoMaxHeight,
    )
    // A position tick alone must not trigger three new media-session updates.
    LaunchedEffect(session, updateTrackContext) { session.dispatch(updateTrackContext) }
    LaunchedEffect(session, updateUiFlags) { session.dispatch(updateUiFlags) }
    LaunchedEffect(session, updateEnvironment) { session.dispatch(updateEnvironment) }

    val showVideo = mediaState.showPortraitVideoSurface
    val clipTint = remember(mediaState.trackKey, mediaState.activeSurfaceGen, mediaState.effectiveIsClip) {
        mutableStateOf<Color?>(null)
    }
    val onClipColor = remember(clipTint) { { color: Color -> clipTint.value = color } }
    // Read the animated tint only while drawing. Animation must not recompose the player.
    val ambient = animateColorAsState(
        clipTint.value?.let { Palette.readableUnderWhite(it) } ?: coverColor,
        tween(260), label = "ambientClip",
    )

    // Canvas backdrop fade progress
    val canvasProgress = remember { Animatable(if (mediaState.effectiveIsCanvas) 1f else 0f) }
    LaunchedEffect(mediaState.effectiveIsCanvas) {
        val target = if (mediaState.effectiveIsCanvas) 1f else 0f
        val left = abs(target - canvasProgress.value)
        if (left > 0f) {
            canvasProgress.animateTo(
                target,
                tween((CANVAS_FADE_MS * left).toInt(), easing = FastOutSlowInEasing),
            )
        }
    }

    // Clean Canvas chrome fade
    val chromeAlpha by animateFloatAsState(
        targetValue = mediaState.chromeAlphaTarget,
        animationSpec = tween(240),
        label = "chromeAlpha",
    )
    val cleanTransition by animateFloatAsState(
        targetValue = if (mediaState.canvasClean) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f),
        label = "cleanTransition",
    )

    val pullToClose = rememberPullToDismiss { PlayerSheet.close() }
    pullToClose.enabled = !showLyrics && !showQueue && !mediaState.fullscreen && !mediaState.canvasClean
    val keepClipScreenOn = shouldKeepClipScreenOn(
        state = mediaState,
        playerOpen = PlayerSheet.open.value,
        lyricsOpen = showLyrics,
        queueOpen = showQueue,
    )

    BoxWithConstraints(
        modifier = Modifier
            .graphicsLayer { translationY = pullToClose.offset }
            .fillMaxSize()
            .then(if (keepClipScreenOn) Modifier.keepScreenOn() else Modifier)
            .orpheusCoverBackdrop(
                backdropColor = blend?.let { lerp(outgoingBackdrop, backdropColor, it.progress()) } ?: backdropColor,
                coverGlow = dominantColor,
                clipGlow = if (mediaState.effectiveIsClip) ({ ambient.value }) else null,
                washAlpha = { 1f - canvasProgress.value * 0.78f },
            )
            .then(
                if (mediaState.effectiveIsCanvas) {
                    Modifier.pointerInput(mediaState.effectiveIsCanvas) {
                        detectTapGestures {
                            session.dispatch(MediaIntent.ToggleCanvasClean)
                        }
                    }
                } else if (mediaState.qualityMenuVisible) {
                    Modifier.pointerInput(mediaState.qualityMenuVisible) {
                        detectTapGestures {
                            session.dispatch(MediaIntent.DismissQualityMenu)
                        }
                    }
                } else Modifier
            )
    ) {
        val fullHeight = maxHeight
        val isTwoPane = !mediaState.canvasClean && windowSize().twoPane

        // Fullscreen Canvas motion backdrop (100% height, smooth vertical scrim, no 62% cutoff)
        if (canvasUrl != null && !mediaState.effectiveIsClip) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = canvasProgress.value },
            ) {
                CanvasVideo(
                    url = canvasUrl,
                    onFirstFrame = { canvasShown = true },
                    playing = songPlayingState && !showLyrics && !showQueue && !audioBuffering,
                    modifier = Modifier.fillMaxSize(),
                )
                // Smooth full-height vertical scrim over video (no hard cutoff or contrast band)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - cleanTransition * 0.65f }
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0xBA080A0F),
                                0.14f to Color(0x7A080A0F),
                                0.26f to Color.Transparent,
                                0.46f to Color.Transparent,
                                0.62f to Color(0x8C080A0F),
                                0.78f to Color(0xBD080A0F),
                                1.0f to Color(0xE0080A0F),
                            )
                        )
                )
            }
        }

        // Subtle "Тап — показать кнопки" hint in Canvas Clean mode (14)
        if (mediaState.effectiveIsCanvas && cleanTransition > 0.05f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 18.dp)
                    .graphicsLayer { alpha = cleanTransition }
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color(0xAD0D1018))
                    .border(1.dp, Color(0xFF2D344A), RoundedCornerShape(13.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "Тап — показать кнопки",
                    color = Color(0xFFC7D0E6),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        val reveal = LocalPlayerReveal.current
        val revealShift = with(LocalDensity.current) { 24.dp.toPx() }
        val scrollState = rememberScrollState()

        val headerBlock: @Composable () -> Unit = {
            OrpheusPlayerHeader(
                navController = navController,
                np = np,
                service = service,
                fallbackName = playerViewModel.currentSongAlbum.value,
                overCanvas = mediaState.effectiveIsCanvas,
                aiDjState = aiDjState,
                enabled = !mediaState.canvasClean,
                sleepTimerActive = sleepTimerLabel != null,
                onMoreClick = { showOptionsSheet = true },
                modifier = Modifier.graphicsLayer { alpha = chromeAlpha },
            )
        }

        val showMediaSwitch = mediaState.showClipSwitch ||
            mediaState.showClipError ||
            mediaState.clipTimeoutPrompt ||
            (mediaState.preferredMode == PreferredMediaMode.CLIP && mediaState.displayPhase != ClipDisplayPhase.AUDIO)
        val mediaSwitchBlock: @Composable () -> Unit = {
            if (showMediaSwitch && audioFailure == null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 6.dp)
                        .graphicsLayer { alpha = chromeAlpha },
                ) {
                    OrpheusMediaSwitchPill(
                        isClip = mediaState.displayPhase != ClipDisplayPhase.AUDIO &&
                            !mediaState.showClipError && !mediaState.clipTimeoutPrompt,
                        clipFailed = mediaState.showClipError || mediaState.clipFailed,
                        onSelectAudio = { session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO)) },
                        onSelectClip = {
                            session.dispatch(
                                if (mediaState.canRetryClip) MediaIntent.RetryClip
                                else MediaIntent.SetPreferredMode(PreferredMediaMode.CLIP)
                            )
                        },
                    )
                }
            }
        }

        val mediaAreaBlock: @Composable (Modifier) -> Unit = { areaModifier ->
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier = areaModifier,
            ) {
                val maxW = maxWidth
                val maxH = maxHeight
                when {
                    audioFailure != null -> {
                        if (songCoverUri.isNotBlank()) {
                            GlideImage(
                                model = songCoverUri,
                                contentDescription = songTitle,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xF00D1018))
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                if (audioFailure.signInRequired) "YouTube просит подтвердить, что вы не робот"
                                else "Не удалось загрузить звук",
                                color = Color.White, fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp, textAlign = TextAlign.Center,
                            )
                        }
                    }
                    mediaState.effectiveIsClip || mediaState.displayPhase == ClipDisplayPhase.FETCHING -> {
                        PortraitClipOverlay(
                            onAmbient = onClipColor.takeUnless { showOptionsSheet || showAddToPlaylist ||
                                showLyrics || showQueue || mediaState.qualityMenuVisible || mediaState.fullscreen },
                            mediaState = mediaState,
                            showVideo = showVideo,
                            onIntent = session::dispatch,
                            isCurrentPage = true,
                            coverUri = songPoster.primaryUrl,
                            posterFallbackUrl = songPoster.fallbackUrl,
                            firstFrameRendered = mediaState.isFrameConfirmedForCurrentSurface,
                        )
                    }

                    mediaState.effectiveIsCanvas -> {
                        // Canvas mode: artwork box is transparent so the live Canvas backdrop shows cleanly
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(minOf(290.dp, maxH).coerceAtLeast(180.dp)),
                        )
                    }

                    else -> {
                        // Full artwork bounds: fit image inside available slot without cropping or stretching.
                        // Card radius, border, sheen, badges, and pill bind to the actual image bounds;
                        // pulse scales outside clip so edges are never trimmed; outer slot stays fixed so controls don't jump.
                        val slotW = maxW.value
                        val slotH = maxH.value
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    val threshold = 80.dp.toPx()
                                    val maxMs = 350L
                                    while (true) awaitPointerEventScope {
                                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                        var dx = 0f
                                        var dy = 0f
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            val d = change.positionChange()
                                            dx += d.x; dy += d.y
                                            if (!change.pressed) {
                                                val quick = change.uptimeMillis - down.uptimeMillis <= maxMs
                                                if (quick && -dy > threshold && -dy > abs(dx) * 2f) showLyrics = true
                                                break
                                            }
                                        }
                                    }
                                },
                        ) {
                            HorizontalPager(
                                state = artworkPagerState,
                                modifier = Modifier.fillMaxSize(),
                                userScrollEnabled = com.music.spotui.radio.RadioPlayer.current() == null,
                            ) { page ->
                                val pageNeighbor = when (page) {
                                    0 -> if (localActive) null else np.prev
                                    2 -> if (localActive) null else np.next
                                    else -> null
                                }
                                val localNeighbour: LocalTrack? = when (page) {
                                    0 -> prevLocalNeighbour
                                    2 -> nextLocalNeighbour
                                    else -> null
                                }
                                val pageNeighborTitle = localNeighbour?.title ?: pageNeighbor?.title.orEmpty()
                                val pagePoster = if (page == 1) songPoster else {
                                    val neighborUri = if (localNeighbour != null) {
                                        LocalPlayer.ytmVideoIdOf(localNeighbour)?.let { "ytmusic:track:$it" }.orEmpty()
                                    } else pageNeighbor?.let { it.url.ifBlank { it.spotifyTrackId } }.orEmpty()
                                    val neighborCover = localNeighbour?.artUri?.toString() ?: pageNeighbor?.coverUri.orEmpty()
                                    remember(neighborCover, neighborUri) {
                                        if (neighborUri.isBlank() && neighborCover.isBlank()) {
                                            app.myspoti.api.FullPosterModel(primaryUrl = "")
                                        } else app.myspoti.api.resolveYtmFullPoster(
                                            candidates = app.myspoti.api.YtmPosterCatalog.candidatesFor(neighborUri),
                                            fallbackCoverUri = neighborCover,
                                            uriOrUrl = neighborUri,
                                        )
                                    }
                                }
                                val cover = pagePoster.primaryUrl
                                val largeCover = remember(cover) {
                                    if (cover.isBlank()) "" else app.myspoti.host.android.Covers.large(cover)
                                }
                                val fallbackCover = remember(pagePoster.fallbackUrl, largeCover) {
                                    pagePoster.fallbackUrl.takeIf { it.isNotBlank() && it != largeCover }.orEmpty()
                                }
                                val fallbackDims = remember(pagePoster.width, pagePoster.height) {
                                    val w = pagePoster.width
                                    val h = pagePoster.height
                                    if (w != null && h != null && w > 0 && h > 0) w to h else null
                                }
                                var imageSize by remember(largeCover, pagePoster.cacheKeyVersion) {
                                    mutableStateOf(ArtworkSizeCache.get(largeCover) ?: fallbackDims)
                                }
                                val fitted = ArtworkBoundsGeometry.fit(
                                    maxWidth = slotW,
                                    maxHeight = slotH,
                                    contentWidth = imageSize?.first?.toFloat() ?: 1f,
                                    contentHeight = imageSize?.second?.toFloat() ?: 1f,
                                )
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = fitted.width.dp, height = fitted.height.dp)
                                            .graphicsLayer {
                                                val beat = if (page == 1) 1f + 0.025f * (mixPulse?.level() ?: 0f) else 1f
                                                scaleX = beat; scaleY = beat
                                            }
                                            .clip(RoundedCornerShape(24.dp))
                                            .background(OrpheusColors.Surface)
                                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(24.dp)),
                                    ) {
                                        if (largeCover.isNotBlank()) {
                                            GlideImage(
                                                transition = CrossFade,
                                                model = largeCover,
                                                requestBuilderTransform = { full ->
                                                    // The visible page wins over speculative neighbours.
                                                    val activePage = page == 1
                                                    val priority = if (activePage) com.bumptech.glide.Priority.HIGH
                                                    else com.bumptech.glide.Priority.LOW
                                                    val req = full.priority(priority)
                                                        .thumbnail(
                                                            com.bumptech.glide.Glide.with(context)
                                                                .load(cover).override(128).priority(priority)
                                                                .onlyRetrieveFromCache(true)
                                                        )
                                                    val withFallback = if (fallbackCover.isNotBlank()) {
                                                        req.error(
                                                            com.bumptech.glide.Glide.with(context)
                                                                .load(fallbackCover)
                                                                .priority(priority)
                                                        )
                                                    } else req
                                                    withFallback.addListener(object : RequestListener<android.graphics.drawable.Drawable> {
                                                            override fun onLoadFailed(
                                                                e: GlideException?,
                                                                model: Any?,
                                                                target: Target<android.graphics.drawable.Drawable>,
                                                                isFirstResource: Boolean,
                                                            ) = false

                                                            override fun onResourceReady(
                                                                resource: android.graphics.drawable.Drawable,
                                                                model: Any,
                                                                target: Target<android.graphics.drawable.Drawable>?,
                                                                dataSource: DataSource,
                                                                isFirstResource: Boolean,
                                                            ): Boolean {
                                                                val w = resource.intrinsicWidth
                                                                val h = resource.intrinsicHeight
                                                                if (w > 0 && h > 0) {
                                                                    ArtworkSizeCache.put(largeCover, w, h)
                                                                    if (imageSize != (w to h)) imageSize = w to h
                                                                }
                                                                return false
                                                            }
                                                        })
                                                },
                                                contentScale = ContentScale.Fit,
                                                contentDescription = songTitle,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            // Meaningful fallback when no poster URL exists (never blank frame).
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(
                                                        Brush.verticalGradient(listOf(Color(0xFF1A2033), Color(0xFF0E121E)))
                                                    )
                                                    .padding(horizontal = 24.dp),
                                            ) {
                                                if (pageNeighborTitle.isNotBlank()) {
                                                    Text(
                                                        text = pageNeighborTitle,
                                                        color = Color.White.copy(alpha = 0.9f),
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        textAlign = TextAlign.Center,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                        if (page == 1) {
                                            SongBlendCover(
                                                blend,
                                                Modifier.fillMaxSize().mixBeat(mixPulse),
                                            )
                                        }

                                        // Diagonal sheen overlay bound to actual image bounds
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            rotate(degrees = 22f, pivot = Offset(size.width * 0.55f, size.height * 0.4f)) {
                                                drawRect(
                                                    color = Color.White.copy(alpha = 0.035f),
                                                    topLeft = Offset(size.width * 0.38f, -size.height * 0.25f),
                                                    size = Size(size.width * 0.65f, size.height * 1.5f),
                                                )
                                            }
                                        }

                                        // § 6: Loading indicator over poster while resolving/waiting before a frame is confirmed.
                                        if (page == 1 &&
                                            mediaState.showPoster &&
                                            mediaState.showClipLoadingIndicator &&
                                            !mediaState.isFrameConfirmedForCurrentSurface
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .align(Alignment.Center)
                                                    .size(44.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xB80D1018))
                                                    .zIndex(4f),
                                            ) {
                                                CircularProgressIndicator(
                                                    color = Color.White,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }

                                        // § 6: Explicit Retry / Audio controls from every clip error/timeout state.
                                        if (page == 1 &&
                                            (mediaState.clipOn || mediaState.preferredMode == PreferredMediaMode.CLIP) &&
                                            (mediaState.showClipError || mediaState.clipFailed || mediaState.clipTimeoutPrompt) &&
                                            mediaState.canRetryClip
                                        ) {
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                                modifier = Modifier
                                                    .align(Alignment.Center)
                                                    .padding(horizontal = 16.dp)
                                                    .clip(RoundedCornerShape(16.dp))
                                                    .background(Color(0xE60D1018))
                                                    .border(1.dp, Color(0x40FF4F6D), RoundedCornerShape(16.dp))
                                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                                    .zIndex(4f),
                                            ) {
                                                Text(
                                                    text = clipErrorDisplayMessage(mediaState.clipErrorKind, mediaState.clipErrorReason),
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    textAlign = TextAlign.Center,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }

                                        // 28×28 dp service badge bound to bottom-left of actual image bounds
                                        PlayerServiceBadge(
                                            service = service,
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .padding(12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val controlsBlock: @Composable ColumnScope.() -> Unit = {
            val overCanvas = mediaState.effectiveIsCanvas
            // § 8.1: Like button is strictly bound to the currently displayed track (never an outgoing crossfade track).
            val displayedMatchesActive = outgoing == null && (isYtm || actualTrackId.isBlank() || displayedTrackId == actualTrackId)
            val displayedLiked = displayedMatchesActive && isLiked.value
            val displayedSongSnapshot = remember(displayedTrackId, songId, np.uri, songTitle, songSinger, songPoster.primaryUrl) {
                nowPlayingSong(playerViewModel)
            }
            // Track Title + Artist + open ♥ button; hides cleanly with chromeAlpha in pure Canvas mode
            Box(Modifier.graphicsLayer { alpha = chromeAlpha }) {
                OrpheusTrackInfoRow(
                    songTitle = outgoing?.title ?: songTitle,
                    songSinger = outgoing?.artist ?: songSinger,
                    wordsAlpha = { blend?.wordsAlpha() ?: 1f },
                    explicit = outgoing == null && (np.explicit || currentTrack?.explicit == true),
                    liked = displayedLiked,
                    onLikeClick = {
                        if (displayedMatchesActive) playerViewModel.updateLikeState(!isLiked.value)
                    },
                    doubleLikeRequestProvider = {
                        if (displayedMatchesActive) {
                            DualCatalogService.resolveNowPlayingRequest(displayedSongSnapshot, isLiked.value)
                        } else null
                    },
                    adPlaying = adPlaying,
                    service = service,
                    showCleanServiceBadge = false,
                    overCanvas = overCanvas,
                    heartAlpha = chromeAlpha,
                    onTitleClick = { if (chromeAlpha > 0.2f) openNowPlayingAlbum(playerViewModel, songSinger, titleScope) { navController.navigate(it) } },
                    onArtistClick = {
                        if (chromeAlpha > 0.2f) {
                            val trackKey = com.music.spotui.di.LocalPlayer.ytmVideoIdOf(com.music.spotui.di.LocalPlayer.current())
                                ?.let { "ytmusic:track:$it" } ?: SongPlayer.currentTrackId
                            playerViewModel.goToArtist(trackKey, songSinger) { route ->
                                navController.navigate(route)
                            }
                        }
                    },
                    artistCredit = rememberArtistCredit(
                        displayedTrackId,
                        outgoing?.artist ?: songSinger,
                        if (overCanvas) Color.White.copy(alpha = 0.80f) else OrpheusColors.TextSecondary,
                    ) { a ->
                        if (chromeAlpha > 0.2f) navController.navigate(ArtistChooser.routeOf(a))
                    },
                    qualityCaption = {
                        PlayerQualitySourceCaption(
                            overCanvas = overCanvas,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    },
                )
            }

            // Chrome controls hidden in Canvas Clean mode (14)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = chromeAlpha },
            ) {
                val duration = outgoing?.durationMs ?: mv.duration()
                val outgoingAt = blend?.takeIf { outgoing != null }
                val scrubberTrackKey = if (outgoing != null) {
                    "outgoing:${outgoing.title}:${outgoing.artist}:${outgoing.durationMs}"
                } else {
                    np.uri.ifBlank { displayedTrackId.ifBlank { songId.toString() } }
                }
                val scrubber = rememberClipScrubberState(
                    durationProvider = { if (outgoingAt != null) duration else mv.duration() },
                    positionProvider = { outgoingAt?.positionMs() ?: mv.position() },
                    onSeekTo = { target -> session.dispatch(MediaIntent.SeekClip(target)) },
                    trackKeyProvider = { scrubberTrackKey },
                )

                Spacer(Modifier.height(12.dp))

                OrpheusScaleScrubber(
                    fraction = {
                        frame.value
                        val d = if (outgoingAt != null) duration else mv.duration()
                        val at = outgoingAt?.positionMs() ?: mv.position()
                        scrubber.fraction(duration = d, position = at)
                    },
                    durationMs = { if (outgoingAt != null) duration else mv.duration() },
                    bufferedFraction = {
                        frame.value
                        val localAudio = com.music.spotui.di.LocalPlayer.active.value
                        val audioBuf = when {
                            !localAudio -> null
                            com.music.spotui.di.LocalPlayer.isLocalFile() -> 1f
                            else -> com.music.spotui.di.LocalPlayer.bufferedFraction()
                        }
                        val vidBuf = if (mediaState.clipOn) mv.bufferedFraction() else null
                        when {
                            outgoingAt != null -> null
                            mediaState.clipOn && localAudio && vidBuf != null ->
                                if (audioBuf != null) commonBufferedFraction(audioBuf, vidBuf) else vidBuf
                            mediaState.clipOn && vidBuf != null -> vidBuf
                            mediaState.clipOn && localAudio && !com.music.spotui.di.LocalPlayer.isLocalFile() -> audioBuf
                            mediaState.clipOn -> null
                            localAudio && !com.music.spotui.di.LocalPlayer.isLocalFile() -> audioBuf
                            else -> null
                        }
                    },
                    trackKey = scrubberTrackKey,
                    onDrag = { scrubber.onDrag(it, enabled = !mediaState.canvasClean) },
                    onRelease = { scrubber.onRelease(enabled = !mediaState.canvasClean) },
                    onCancel = { scrubber.onCancel(enabled = !mediaState.canvasClean) },
                    enabled = !mediaState.canvasClean,
                    playedColor = if (overCanvas) Color.White.copy(alpha = 0.94f) else OrpheusColors.AccentCoral,
                    bufferedColor = if (overCanvas) Color.White.copy(alpha = 0.56f) else Color(0xFFD6CEE0),
                    unplayedColor = if (overCanvas) Color.White.copy(alpha = 0.24f) else Color(0xFF3B3545),
                    mixZone = { mixCue?.zoneOn(duration, incomingShown = blend != null && outgoing == null) },
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    OrpheusElapsedLabel(
                        playing = songPlayingState,
                        clipOn = mediaState.clipOn,
                        override = scrubber.overrideMs(duration),
                        position = outgoingAt?.let { o -> { o.positionMs() } } ?: mv::position,
                        format = playerViewModel::formatDuration,
                        color = if (overCanvas) Color.White.copy(alpha = 0.85f) else OrpheusColors.AccentCoral,
                        scrubber = scrubber,
                    )
                    Text(
                        text = playerViewModel.formatDuration(duration.coerceAtLeast(0)),
                        color = if (overCanvas) Color.White.copy(alpha = 0.60f) else OrpheusColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                PlaybackSpeedNote(
                    tint = if (overCanvas) Color.White.copy(alpha = 0.72f) else OrpheusColors.TextSecondary,
                    accent = OrpheusColors.AccentCoral,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
                )

                Spacer(Modifier.height(10.dp))

                val isAiDj = aiDjState.active && !aiDjState.isStaticMix
                OrpheusTransportRow(
                    songPlayingState = songPlayingState || (localActive && mediaState.playIntent &&
                        mediaState.startBarrierState == com.music.spotui.video.StartBarrierState.WAITING),
                    playerViewModel = playerViewModel,
                    context = context,
                    shuffle = shuffle,
                    queueSongs = queueSongs,
                    enabled = !mediaState.canvasClean,
                    overCanvas = overCanvas,
                    isAiDj = isAiDj,
                    onQueueClick = { showQueue = true },
                )

                Spacer(Modifier.height(18.dp))

                // Frosted glass dock: Текст | Очередь (or Текст only in AI DJ where mini queue button sits in transport row)
                OrpheusUtilityDock(
                    enabled = !mediaState.canvasClean,
                    overCanvas = overCanvas,
                    showQueue = !isAiDj,
                    onLyricsClick = { showLyrics = true },
                    onQueueClick = { showQueue = true },
                )

                // Extension buttons if present
                val extTrack = remember(songTitle, songSinger) { com.music.spotui.extensions.Extensions.currentTrack() }
                com.music.spotui.extensions.MirrorIndicator()
                com.music.spotui.extensions.ExtensionPlayerButtons(extTrack)
            }
        }

        if (isTwoPane) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { val r = reveal(); alpha = r; translationY = (1f - r) * revealShift }
                    .mixSqueeze(mixPulse)
                    .mixWave(mixPulse, Color.White, Offset(0.5f, 0.3f))
                    .nestedScroll(pullToClose.connection)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                headerBlock()
                mediaSwitchBlock()
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(40.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) {
                    mediaAreaBlock(Modifier.weight(1f).fillMaxHeight())
                    Column(
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.weight(1f),
                    ) {
                        controlsBlock()
                    }
                }
            }
        } else {
            val compactScreen = fullHeight < 680.dp
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { val r = reveal(); alpha = r; translationY = (1f - r) * revealShift }
                    .mixSqueeze(mixPulse)
                    .mixWave(mixPulse, Color.White, Offset(0.5f, 0.3f))
                    .nestedScroll(pullToClose.connection)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .then(if (compactScreen) Modifier.verticalScroll(scrollState) else Modifier)
                    .padding(vertical = 8.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                    headerBlock()
                    mediaSwitchBlock()
                }
                val mediaWidth = Modifier.fillMaxWidth().padding(
                    horizontal = if (mediaState.effectiveIsClip) 0.dp else 20.dp,
                )
                if (compactScreen) {
                    Spacer(Modifier.height(8.dp))
                    mediaAreaBlock(mediaWidth.height(316.dp))
                    Spacer(Modifier.height(12.dp))
                } else {
                    mediaAreaBlock(
                        mediaWidth.weight(1f),
                    )
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) { controlsBlock() }
                Spacer(Modifier.height(10.dp))
            }
        }

        // Screen 15: Synced Lyrics Overlay
        LyricsOverlay(
            visible = showLyrics,
            title = songTitle,
            artist = songSinger,
            album = playerViewModel.currentSongAlbum.value,
            accentColor = dominantColor,
            onClose = { showLyrics = false },
            coverUri = songCoverUri,
        )

        // Screen 16: Unified Queue Overlay (Spotify + YT Music)
        QueueOverlay(
            visible = showQueue,
            onClose = { showQueue = false },
        )

        // Screen 13: Fullscreen Landscape Clip
        if (mediaState.showFullscreenOverlay) {
            VideoFullscreen(
                mediaState = mediaState,
                onIntent = session::dispatch,
                service = service,
                liked = isLiked.value,
                onToggleLike = { playerViewModel.updateLikeState(!isLiked.value) },
                doubleLikeRequestProvider = {
                    DualCatalogService.resolveNowPlayingRequest(nowPlayingSong(playerViewModel), isLiked.value)
                },
                onAddToPlaylist = { showAddToPlaylist = true },
                controlsLocked = showAddToPlaylist,
                posterUrl = songPoster.primaryUrl,
                posterFallbackUrl = songPoster.fallbackUrl,
                showVideo = showVideo,
                firstFrameRendered = mediaState.isFrameConfirmedForCurrentSurface,
            )
        }

        // Screen 04: Service-scoped Add to Playlist sheet (opened by + in portrait header or landscape)
        if (showAddToPlaylist) {
            val currentSong = nowPlayingSong(playerViewModel)
            AddToPlaylistSheet(
                song = currentSong,
                context = context,
                onDismiss = { showAddToPlaylist = false },
            )
        }

        if (showOptionsSheet) {
            PlayerOptionsSheet(
                navController = navController,
                playerViewModel = playerViewModel,
                context = context,
                onDismiss = { showOptionsSheet = false },
                onOpenQueue = {
                    showOptionsSheet = false
                    showQueue = true
                },
            )
        }
    }
}

@Composable
internal fun OrpheusPlayerHeader(
    navController: NavController,
    np: SongPlayer.NowPlaying,
    service: ServiceSource,
    fallbackName: String,
    overCanvas: Boolean,
    aiDjState: AiDjSessionState = AiDjSessionState(),
    enabled: Boolean = true,
    sleepTimerActive: Boolean = false,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isAiDj = shouldShowPlayerAiDjBadge(aiDjState)
    val openAiDj: () -> Unit = {
        PlayerSheet.close()
        navController.navigate(Routes.AiDj.route) {
            launchSingleTop = true
        }
    }
    val (kicker, title) = if (isAiDj) {
        val prov = aiDjState.providerLabel.ifBlank { "AI" }
        "ИИ DJ · $prov" to aiDjState.sessionTitle.ifBlank { "Живая сессия" }
    } else {
        orpheusContextHeader(np, fallbackName, service)
    }
    val route = if (isAiDj) null else contextRoute(np)
    val dotColor = when {
        isAiDj -> Color(0xFF4ADE80)
        service == ServiceSource.YTM -> OrpheusColors.YouTubeMusicBrand
        else -> OrpheusColors.SpotifyBrand
    }
    val kickerColor = if (isAiDj) OrpheusColors.AccentCoral else if (overCanvas) Color.White.copy(alpha = 0.85f) else OrpheusColors.TextSecondary
    val iconTint = if (overCanvas) Color.White.copy(alpha = 0.90f) else OrpheusColors.TextPrimary

    Box(modifier = modifier.fillMaxWidth()) {
        // Symmetric 48dp side slots keep the center header centered relative to the whole screen.
        val sideWidth = 48.dp
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.width(sideWidth),
            ) {
                HeaderIconButton(
                    enabled = enabled,
                    onClick = { PlayerSheet.close() },
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        tint = iconTint,
                        contentDescription = stringResource(R.string.a11y_close_player),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            if (isAiDj) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                ) {
                    PlayerAiDjReturnBadge(
                        enabled = enabled,
                        onClick = openAiDj,
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                        .clickable(
                            enabled = enabled && route != null,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { route?.let { navController.navigate(it) } },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = kicker,
                            color = kickerColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = title,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.width(sideWidth),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    HeaderIconButton(
                        enabled = enabled,
                        onClick = onMoreClick,
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreHoriz,
                            tint = iconTint,
                            contentDescription = stringResource(R.string.content_description_context_menu),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    if (sleepTimerActive) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 10.dp, end = 10.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(OrpheusColors.AccentCoral),
                        )
                    }
                }
            }
        }
    }
}

internal fun shouldShowPlayerAiDjBadge(aiDjState: AiDjSessionState): Boolean =
    aiDjState.active && !aiDjState.isStaticMix

@Composable
internal fun PlayerAiDjReturnBadge(
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val badgeFg = Color(0xFF280811)
    val badgeBrush = Brush.horizontalGradient(
        listOf(Color(0xFFFF4F6D), Color(0xFFFF7A8C)),
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .widthIn(min = 80.dp)
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(badgeBrush)
            .border(1.dp, Color(0x66FFB3BF), RoundedCornerShape(20.dp))
            .semantics(mergeDescendants = true) {
                contentDescription = "Открыть ИИ DJ"
                role = androidx.compose.ui.semantics.Role.Button
            }
            .pressable(0.94f, enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val sx = size.width / 24f
            val sy = size.height / 24f
            val strokeW = (2.2f * minOf(sx, sy)).coerceAtLeast(1.8f)
            val bars = listOf(
                Triple(3f, 10f, 14f),
                Triple(7f, 6f, 18f),
                Triple(12f, 3f, 21f),
                Triple(17f, 7f, 17f),
                Triple(21f, 10f, 14f),
            )
            bars.forEach { (x, y1, y2) ->
                drawLine(
                    color = badgeFg,
                    start = Offset(x * sx, y1 * sy),
                    end = Offset(x * sx, y2 * sy),
                    strokeWidth = strokeW,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
        }
        Text(
            text = "DJ",
            color = badgeFg,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun HeaderIconButton(
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressable(0.90f, enabled = enabled, onClick = onClick),
    ) {
        content()
    }
}

/**
 * 28×28 dp service badge placed at bottom-left of cover or portrait clip.
 */
@Composable
private fun PlayerServiceBadge(
    service: ServiceSource,
    size: Dp = 28.dp,
    cornerRadius: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(Color(0xEB0A0C12)),
    ) {
        ServiceInlineIcon(service = service, size = size * 0.58f)
    }
}

@Composable
private fun OrpheusTrackInfoRow(
    songTitle: String,
    songSinger: String,
    explicit: Boolean,
    liked: Boolean,
    onLikeClick: () -> Unit,
    doubleLikeRequestProvider: () -> DoubleLikeRequest?,
    adPlaying: Boolean,
    service: ServiceSource,
    showCleanServiceBadge: Boolean,
    overCanvas: Boolean,
    heartAlpha: Float,
    onArtistClick: (() -> Unit)?,
    artistCredit: AnnotatedString?,
    onTitleClick: (() -> Unit)?,
    wordsAlpha: () -> Float = { 1f },
    qualityCaption: @Composable () -> Unit = {},
) {
    val textAlpha = remember { Animatable(1f) }
    var shownTitle by remember { mutableStateOf(songTitle) }
    LaunchedEffect(songTitle) {
        if (songTitle == shownTitle) return@LaunchedEffect
        shownTitle = songTitle
        textAlpha.snapTo(0f)
        textAlpha.animateTo(1f, tween(200))
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (showCleanServiceBadge) {
            PlayerServiceBadge(
                service = service,
                size = 24.dp,
                cornerRadius = 7.dp,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { alpha = textAlpha.value * wordsAlpha() },
        ) {
            val hasMusicalTrack = songTitle.isNotBlank()
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onTitleClick != null && !adPlaying) Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onTitleClick() } else Modifier
                    )
                    .titleMarquee(iterations = Int.MAX_VALUE)
                    // Keep 2dp breathing room inside basicMarquee clip rect so bold first letters never clip when static.
                    .padding(horizontal = 2.dp),
                text = if (adPlaying && !hasMusicalTrack) stringResource(R.string.ad_playing) else songTitle,
                color = OrpheusColors.TextPrimary,
                fontSize = 22.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            if (!adPlaying || hasMusicalTrack) {
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (adPlaying) {
                        Text(
                            text = stringResource(R.string.ad_playing),
                            color = OrpheusColors.AccentCoral,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier
                                .background(
                                    color = OrpheusColors.AccentCoral.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (explicit) {
                        ExplicitBadge()
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = artistCredit ?: AnnotatedString(songSinger),
                        color = if (overCanvas) Color.White.copy(alpha = 0.80f) else OrpheusColors.TextSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = (if (onArtistClick != null && !adPlaying) Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onArtistClick() } else Modifier)
                            .titleMarquee(iterations = Int.MAX_VALUE)
                            .padding(horizontal = 2.dp),
                    )
                }
                if (!adPlaying) qualityCaption()
            }
        }

        if (!adPlaying && SongPlayer.canLike && heartAlpha > 0.01f) {
            DoubleLikeHeartButton(
                liked = liked,
                requestProvider = doubleLikeRequestProvider,
                onSingleTap = onLikeClick,
                hitSize = 48.dp,
                heartSize = 20.dp,
                likedTint = OrpheusColors.AccentCoral,
                unlikedTint = Color.White.copy(alpha = if (overCanvas) 0.65f else 0.45f),
                modifier = Modifier.graphicsLayer { alpha = heartAlpha },
            )
        }
    }
}

/**
 * Maps a [ClipErrorKind] and optional backend reason into a concise user-facing error message.
 */
internal fun clipErrorDisplayMessage(kind: ClipErrorKind, reason: String?): String {
    val clean = reason?.trim()?.takeIf { it.isNotBlank() }
    if (clean != null) return clean
    return when (kind) {
        ClipErrorKind.UNAVAILABLE -> "Клип недоступен"
        ClipErrorKind.SIGN_IN_REQUIRED -> "YouTube просит подтвердить, что вы не робот"
        ClipErrorKind.RESOLVE_FAILED -> "Не удалось найти клип"
        ClipErrorKind.STREAM_EXPIRED -> "Ссылка на клип устарела"
        ClipErrorKind.DECODER -> "Ошибка декодирования видео"
        ClipErrorKind.NETWORK -> "Ожидаем подключения"
        ClipErrorKind.TIMEOUT -> "Клип не отвечает"
        ClipErrorKind.PLAYBACK -> "Ошибка воспроизведения клипа"
        ClipErrorKind.NONE -> "Клип не отвечает"
    }
}

private val CATALOG_SERVICE_TOKENS = setOf(
    "spotify",
    "sp",
    "yt music",
    "youtube music",
    "youtube",
    "yt",
    "ym",
)
private val SAMPLE_RATE_DECIMAL_REGEX = Regex("(\\d+/\\d+)\\.(\\d+)")

/**
 * Separates playback delivery mode from the actual audio codec without mixing the catalog
 * service name (`Spotify`, `YT Music`, `SP`, `YM`) into the codec line.
 * Example (Russian downloaded FLAC): `Скачано · FLAC 16/44,1`.
 */
internal fun formatSeparatedQualityCaption(
    rawSource: String,
    isDownloaded: Boolean,
    downloadedLabel: String,
    isRussianLocale: Boolean,
): String {
    val parts = rawSource.split("·").map { it.trim() }.filter { it.isNotBlank() }
    if (parts.isEmpty()) return ""
    val localizeCodec: (String) -> String = { codec ->
        if (!isRussianLocale) codec
        else codec
            .replace(SAMPLE_RATE_DECIMAL_REGEX, "$1,$2")
            .replace("kbit/s", "кбит/с", ignoreCase = true)
            .replace("kbps", "кбит/с", ignoreCase = true)
    }
    val modeDownloaded = downloadedLabel.trim().ifBlank { if (isRussianLocale) "Скачано" else "Downloaded" }
    val modeStream = if (isRussianLocale) "Поток" else "Stream"

    if (isDownloaded) {
        val codecParts = parts.filterNot { token ->
            val lower = token.lowercase()
            lower == modeDownloaded.lowercase() ||
                lower == "downloaded" ||
                lower == "скачано" ||
                lower in CATALOG_SERVICE_TOKENS
        }.map(localizeCodec)
        return (listOf(modeDownloaded) + codecParts).joinToString(" · ")
    }

    val first = parts.first()
    val rest = parts.drop(1).map(localizeCodec)
    return if (first.lowercase() in CATALOG_SERVICE_TOKENS) {
        (listOf(modeStream) + rest).joinToString(" · ")
    } else if (rest.isNotEmpty()) {
        (listOf(modeStream, first) + rest).joinToString(" · ")
    } else {
        "$modeStream · ${localizeCodec(first)}"
    }
}

/** Reserved height (dp) of the process/codec caption row; stable before the source label arrives. */
internal fun qualityCaptionRowHeightDp(
    fontScale: Float,
    prefShown: Boolean,
    hasSource: Boolean,
): Float {
    if (!prefShown) return 0f
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val baseLineHeightDp = 14f
    // Same height whether or not the label is known yet; only the preference toggles the row.
    return baseLineHeightDp * safeScale
}

/**
 * Subtle, non-interactive playback mode + codec caption shown under the artist
 * (e.g. `Скачано · FLAC 16/44,1`, `Поток · AAC 256 кбит/с`), never mixing catalog
 * service names with delivery/codec.
 */
@Composable
private fun PlayerQualitySourceCaption(
    overCanvas: Boolean,
    modifier: Modifier = Modifier,
) {
    val rawSource = playingSourceLabel()
    val isDownloaded = isPlayingDownloaded()
    val downloadedLabel = stringResource(R.string.player_source_downloaded)
    val isRussianLocale = remember { java.util.Locale.getDefault().language.equals("ru", ignoreCase = true) }
    val source = remember(rawSource, isDownloaded, downloadedLabel, isRussianLocale) {
        formatSeparatedQualityCaption(
            rawSource = rawSource,
            isDownloaded = isDownloaded,
            downloadedLabel = downloadedLabel,
            isRussianLocale = isRussianLocale,
        )
    }

    val prefShown = com.music.spotui.data.preferences.PlayerSourceLinePref.shown
    if (!prefShown) return

    val fontScale = LocalDensity.current.fontScale
    val rowHeight = qualityCaptionRowHeightDp(
        fontScale = fontScale,
        prefShown = prefShown,
        hasSource = source.isNotBlank(),
    ).dp

    val textColor = if (overCanvas) Color.White.copy(alpha = 0.62f) else OrpheusColors.TextSecondary.copy(alpha = 0.72f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .height(rowHeight)
            .semantics(mergeDescendants = true) {},
    ) {
        if (source.isNotBlank()) {
            if (isDownloaded) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E9150)),
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowDownward,
                        contentDescription = stringResource(R.string.download_badge_downloaded_content_description),
                        tint = Color.White,
                        modifier = Modifier.size(7.dp),
                    )
                }
            }
            Text(
                text = source,
                color = textColor,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OrpheusTransportRow(
    songPlayingState: Boolean,
    playerViewModel: PlayerViewModel,
    context: Context,
    shuffle: Boolean,
    queueSongs: List<SongsModel>,
    enabled: Boolean,
    overCanvas: Boolean = false,
    isAiDj: Boolean = false,
    onQueueClick: () -> Unit = {},
) {
    val smartOn = SmartShuffle.on.value != null && SmartShuffle.on.value == SongPlayer.nowPlaying.value.contextUri
    val smartScope = rememberCoroutineScope()
    val inactiveTint = Color.White.copy(alpha = if (overCanvas) 0.65f else 0.42f)
    val skipTint = Color.White.copy(alpha = if (overCanvas) 1f else 0.92f)
    val playBg = if (overCanvas) Color.White.copy(alpha = 0.95f) else Color(0xFFF4F6FA)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
    ) {
        Icon(
            painter = painterResource(id = if (smartOn) R.drawable.ic_shuffle_smart_active else R.drawable.ic_player_shuffle),
            contentDescription = stringResource(
                when {
                    smartOn -> R.string.notif_shuffle_disable_smart
                    shuffle -> R.string.notif_shuffle_disable
                    else -> R.string.notif_shuffle_enable
                }
            ),
            tint = if (shuffle || smartOn) OrpheusColors.AccentCoral else inactiveTint,
            modifier = Modifier
                .size(22.dp)
                .drawWithContent {
                    drawContent()
                    if (shuffle || smartOn) {
                        drawCircle(
                            OrpheusColors.AccentCoral,
                            radius = 2.dp.toPx(),
                            center = Offset(size.width / 2f, size.height + 6.dp.toPx()),
                        )
                    }
                }
                .pressable {
                    if (!enabled) return@pressable
                    val ctx = SongPlayer.nowPlaying.value.contextUri
                    when {
                        smartOn -> {
                            SmartShuffle.on.value = null
                            playerViewModel.updateShuffleState(false)
                        }
                        shuffle && SmartShuffle.canPlay(ctx) -> {
                            SmartShuffle.on.value = ctx
                            android.widget.Toast.makeText(context, context.getString(R.string.smart_shuffle_on), android.widget.Toast.LENGTH_SHORT).show()
                            smartScope.launch {
                                if (!SmartShuffle.startFor(ctx, SongPlayer.currentTrackId)) {
                                    SmartShuffle.on.value = null
                                    android.widget.Toast.makeText(context, context.getString(R.string.page_load_failed), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        else -> playerViewModel.updateShuffleState(!shuffle)
                    }
                },
        )

        // Prev (Editorial Minimal open button)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .pressable(0.90f) {
                    if (enabled) playerViewModel.playPreviousSong(queueSongs, context)
                },
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_player_back),
                contentDescription = stringResource(R.string.np_content_desc_prev),
                tint = skipTint,
                modifier = Modifier.size(24.dp),
            )
        }

        // Play / Pause Circle (Editorial Minimal 66 dp)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .requiredSize(66.dp)
                .clip(CircleShape)
                .background(playBg)
                .pressable(pressedScale = 0.94f) {
                    if (!enabled) return@pressable
                    if (songPlayingState) {
                        SongPlayer.pause()
                        playerViewModel.updateSongState(
                            playerViewModel.currentSongCoverUri.value,
                            playerViewModel.currentSongTitle.value,
                            playerViewModel.currentSongSinger.value,
                            false,
                            playerViewModel.currentSongId.value,
                            playerViewModel.currentSongIndex.value,
                            playerViewModel.currentSongAlbum.value,
                        )
                    } else {
                        SongPlayer.play()
                        playerViewModel.updateSongState(
                            playerViewModel.currentSongCoverUri.value,
                            playerViewModel.currentSongTitle.value,
                            playerViewModel.currentSongSinger.value,
                            true,
                            playerViewModel.currentSongId.value,
                            playerViewModel.currentSongIndex.value,
                            playerViewModel.currentSongAlbum.value,
                        )
                    }
                },
        ) {
            PlayPauseIcon(
                modifier = Modifier.size(26.dp),
                tint = OrpheusColors.Background,
                playing = songPlayingState,
                contentDescription = stringResource(if (songPlayingState) R.string.notif_action_pause else R.string.notif_action_play),
            )
        }

        // Next (Editorial Minimal open button)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .pressable(0.90f) {
                    if (enabled) playerViewModel.playNextSongs(queueSongs, context)
                },
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_player_skip),
                contentDescription = stringResource(R.string.np_content_desc_next),
                tint = skipTint,
                modifier = Modifier.size(24.dp),
            )
        }

        if (isAiDj) {
            Icon(
                imageVector = PlayerIcons.queue,
                contentDescription = stringResource(R.string.action_queue_label),
                tint = if (overCanvas) Color.White.copy(alpha = 0.85f) else OrpheusColors.TextSecondary,
                modifier = Modifier
                    .size(22.dp)
                    .pressable {
                        if (enabled) onQueueClick()
                    },
            )
        } else {
            val mode = SongPlayer.repeatMode.value
            Icon(
                imageVector = when (mode) {
                    2 -> PlayerIcons.repeatOne
                    3 -> RepeatIcons.once
                    else -> PlayerIcons.repeat
                },
                contentDescription = when (mode) {
                    1 -> stringResource(R.string.repeat_on)
                    2 -> stringResource(R.string.repeat_one)
                    3 -> stringResource(R.string.repeat_once)
                    else -> stringResource(R.string.repeat_off)
                },
                tint = if (mode != 0) OrpheusColors.AccentCoral else inactiveTint,
                modifier = Modifier
                    .size(22.dp)
                    .pressable {
                        if (enabled) SongPlayer.cycleRepeat()
                    },
            )
        }
    }
}

/**
 * Tracks the active sleep timer deadline and emits a compact countdown badge label
 * (`14м`, `45с`, `до конца`) or `null` when inactive.
 */
@Composable
internal fun rememberSleepTimerLabel(
    sleepEndsAt: Long?,
    nowElapsedProvider: () -> Long = { SystemClock.elapsedRealtime() },
): String? {
    var nowElapsedMs by remember(sleepEndsAt) { mutableLongStateOf(nowElapsedProvider()) }
    LaunchedEffect(sleepEndsAt) {
        val target = sleepEndsAt ?: return@LaunchedEffect
        if (target < 0L) return@LaunchedEffect
        while (true) {
            val now = nowElapsedProvider()
            nowElapsedMs = now
            val remaining = target - now
            if (remaining <= 0L) break
            delay(1_000L.coerceAtMost(remaining.coerceAtLeast(250L)))
        }
    }
    return SleepTimerFormat.formatChipLabel(sleepEndsAt, nowElapsedMs)
}

/**
 * Centered frosted glass utility dock: `Текст | Очередь` (or `Текст` when
 * [showQueue] is false, e.g. in AI DJ mode where queue lives in the transport row).
 * Sleep timer lives inside the top-right `⋯` options menu ([PlayerOptionsSheet]).
 */
@Composable
internal fun OrpheusUtilityDock(
    enabled: Boolean,
    overCanvas: Boolean,
    showQueue: Boolean = true,
    onLyricsClick: () -> Unit,
    onQueueClick: () -> Unit = {},
) {
    val tint = Color.White.copy(alpha = 0.90f)
    val glassBg = if (overCanvas) Color(0x7A141822) else Color(0x8A141822)
    val borderColor = Color.White.copy(alpha = 0.14f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(glassBg)
            .border(1.dp, borderColor, RoundedCornerShape(24.dp)),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .semantics(mergeDescendants = true) { role = Role.Button }
                .clickable(enabled = enabled) { onLyricsClick() },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = PlayerIcons.lyrics,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Текст",
                    color = tint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showQueue) {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(22.dp)
                    .background(Color.White.copy(alpha = 0.15f)),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .clickable(enabled = enabled) { onQueueClick() },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = PlayerIcons.queue,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Очередь",
                        color = tint,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** The clip filling the screen, landscape while it shows; back or the exit button leaves. */
@Composable
private fun VideoFullscreen(
    mediaState: MediaSessionState,
    onIntent: (MediaIntent) -> Unit,
    service: ServiceSource,
    liked: Boolean,
    onToggleLike: () -> Unit,
    doubleLikeRequestProvider: () -> DoubleLikeRequest?,
    onAddToPlaylist: () -> Unit,
    controlsLocked: Boolean,
    posterUrl: String,
    posterFallbackUrl: String,
    showVideo: Boolean,
    firstFrameRendered: Boolean,
) {
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(activity) {
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = before ?: android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        VideoSurface(fitHeight = true)
        VideoFullscreenOverlay(
            mediaState = mediaState,
            onIntent = onIntent,
            service = service,
            liked = liked,
            onToggleLike = onToggleLike,
            doubleLikeRequestProvider = doubleLikeRequestProvider,
            onAddToPlaylist = onAddToPlaylist,
            controlsLocked = controlsLocked,
            posterUrl = posterUrl,
            posterFallbackUrl = posterFallbackUrl,
            showVideo = showVideo,
            firstFrameRendered = firstFrameRendered,
        )
    }
}

private fun orpheusContextHeader(
    np: SongPlayer.NowPlaying,
    fallbackName: String,
    service: ServiceSource,
): Pair<String, String> {
    val svcLabel = if (service == ServiceSource.YTM) "YOUTUBE MUSIC" else "SPOTIFY"
    val typeLabel = when {
        np.provider == "queue" -> "ОЧЕРЕДЬ"
        isLikedContext(np.contextUri) || np.contextUri.endsWith(":playlist:LM") ||
            np.contextUri == "ytmusic:liked" || np.contextUri == "ytmusic:collection:liked" -> "ЛЮБИМЫЕ"
        np.contextUri.contains(":playlist:") -> "ПЛЕЙЛИСТ"
        np.contextUri.contains(":album:") -> "АЛЬБОМ"
        np.contextUri.contains(":artist:") -> "ИСПОЛНИТЕЛЬ"
        np.contextUri.contains(":station:") -> "РАДИО"
        fallbackName.isNotBlank() -> "АЛЬБОМ"
        else -> "ТРЕК"
    }
    val title = contextDisplayName(np, fallbackName).ifBlank { "Сейчас играет" }
    return "$svcLabel · $typeLabel" to title
}

/** B26: the list the music plays from — the page's own label, else the name the app knows, else the album's name. */
private fun contextDisplayName(np: SongPlayer.NowPlaying, fallbackName: String): String =
    np.contextName.ifBlank { SongPlayer.knownContextName(np.contextUri) }.ifBlank { fallbackName }

/** The list name both the header and the queue sheet show (B26). */
private fun playerContextName(playerViewModel: PlayerViewModel): String =
    contextDisplayName(SongPlayer.nowPlaying.value, playerViewModel.currentSongAlbum.value)

/** Spotify's uri of the user's Liked Songs. */
private val LIKED_CONTEXT = Regex("spotify:(collection(:tracks)?|user:[^:]+:collection(:artist:[^:]+)?)")

private fun isLikedContext(uri: String) = LIKED_CONTEXT.matches(uri)

private fun contextRoute(np: SongPlayer.NowPlaying): String? {
    val uri = np.contextUri
    val name = contextDisplayName(np, "")
    if (uri.startsWith("ytmusic:")) {
        val parts = uri.split(":")
        val kind = parts.getOrNull(1).orEmpty()
        val id = parts.getOrNull(2).orEmpty()
        return when {
            uri == "ytmusic:liked" || uri == "ytmusic:collection:liked" ||
                (kind == "collection" && id == "liked") ||
                (kind == "playlist" && id.removePrefix("VL") == "LM") -> Routes.LikedYtm.route
            kind == "playlist" && id.isNotBlank() -> playlistRoute("ytmusic:playlist:${id.removePrefix("VL")}", name)
            kind == "album" && id.isNotBlank() -> albumRoute(name, "", "ytmusic:album:$id")
            kind == "artist" && id.isNotBlank() -> artistRoute(name, "ytmusic:artist:$id")
            else -> null
        }
    }
    val parts = uri.split(":")
    val id = parts.getOrNull(2).orEmpty()
    return when {
        isLikedContext(uri) -> Routes.Liked.route
        parts.getOrNull(1) == "station" -> null
        parts.getOrNull(1) == "user" && parts.getOrNull(3) == "playlist" && parts.getOrNull(4).orEmpty().isNotBlank() ->
            playlistRoute(parts[4], name)
        parts.getOrNull(1) == "playlist" && id.isNotBlank() -> playlistRoute(id, name)
        parts.getOrNull(1) == "album" && id.isNotBlank() -> albumRoute(name, "", id)
        parts.getOrNull(1) == "artist" && id.isNotBlank() -> artistRoute(name, id)
        else -> null
    }
}

/** Small grey "E" badge for explicit tracks. */
@Composable
fun ExplicitBadge(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(16.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.65f)),
    ) {
        Text(
            stringResource(R.string.explicit_badge),
            color = Color.Black,
            fontWeight = FontWeight.Bold,
            style = TextStyle(
                fontSize = 10.sp,
                lineHeight = 10.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                ),
            ),
        )
    }
}

/** Liked = coral/accent disc with a check; not liked = outlined plus (shared with list rows). */
@Composable
fun LikeButton(liked: Boolean, size: Dp = 28.dp, onClick: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val firstShown = remember { booleanArrayOf(true) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(liked) {
        if (firstShown[0]) { firstShown[0] = false; return@LaunchedEffect }
        if (reduce) return@LaunchedEffect
        scale.snapTo(0.6f)
        scale.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = 600f))
    }
    val mod = Modifier
        .size(size)
        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) { onClick() }
    val disc by animateColorAsState(
        if (liked) AppAccent else Color.Transparent,
        if (reduce) snap() else tween(180),
        label = "likeDisc",
    )
    Box(contentAlignment = Alignment.Center, modifier = mod.background(disc, CircleShape)) {
        androidx.compose.animation.Crossfade(
            liked,
            animationSpec = if (reduce) snap() else tween(180),
            label = "likeGlyph",
        ) { on ->
            if (on) {
                Icon(PlayerIcons.check, contentDescription = stringResource(R.string.remove_from_liked), tint = Color.Black, modifier = Modifier.size(size * 0.7f))
            } else {
                Icon(painterResource(id = R.drawable.ic_add), contentDescription = stringResource(R.string.aligned_curation_context_menu_item_add_to_liked_songs), tint = Color.White, modifier = Modifier.size(size))
            }
        }
    }
}

/** Thin Spotify-style seek bar (kept for PodcastPlayerScreen compatibility). */
@Composable
fun SpotifySeekBar(
    fraction: () -> Float,
    onDrag: (Float) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
    mixZone: () -> ClosedFloatingPointRange<Float>? = { null },
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val seekDescription = stringResource(R.string.playback_seek_description)
    val semanticProgress = remember(fraction) {
        derivedStateOf {
            val value = fraction()
            if (value.isFinite()) (value.coerceIn(0f, 1f) * 100f).roundToInt() / 100f else 0f
        }
    }
    Canvas(
        modifier = modifier
            .height(24.dp)
            .graphicsLayer()
            .semantics {
                contentDescription = seekDescription
                progressBarRangeInfo = ProgressBarRangeInfo(semanticProgress.value, 0f..1f)
                setProgress { requested ->
                    if (!requested.isFinite()) return@setProgress false
                    onDrag(requested.coerceIn(0f, 1f))
                    onRelease()
                    true
                }
            }
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures { o -> onDrag((o.x / widthPx).coerceIn(0f, 1f)); onRelease() }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> onDrag((o.x / widthPx).coerceIn(0f, 1f)) },
                    onDragEnd = { onRelease() },
                    onDragCancel = { onRelease() },
                ) { change, _ ->
                    change.consume()
                    onDrag((change.position.x / widthPx).coerceIn(0f, 1f))
                }
            }
    ) {
        val y = size.height / 2
        val track = 2.dp.toPx()
        val f = fraction().coerceIn(0f, 1f)
        drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), track, StrokeCap.Round)
        drawLine(Color.White, Offset(0f, y), Offset(size.width * f, y), track, StrokeCap.Round)
        mixZone()?.let { drawMixZone(it, f, y, track * 1.5f, AppAccent) }
        drawCircle(Color.White, radius = 5.dp.toPx(), center = Offset(size.width * f, y))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlayerConnectRow(
    context: Context,
    title: String,
    artist: String,
    coverUri: String,
    onQueue: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = activeDeviceIcon(),
                tint = AppAccent,
                modifier = Modifier.size(24.dp),
                contentDescription = null,
            )
            Column(modifier = Modifier.padding(start = 6.dp).widthIn(max = 220.dp)) {
                Text(
                    text = activeDeviceLabel(),
                    color = AppAccent,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val source = playingSourceLabel()
                val isDownloadedSource = isPlayingDownloaded()
                var quality by remember { mutableStateOf(false) }
                var nerd by remember { mutableStateOf(false) }
                if (quality) QualitySheet { quality = false }
                if (nerd) StatsForNerdsSheet { nerd = false }
                if (source.isNotBlank() && com.music.spotui.data.preferences.PlayerSourceLinePref.shown) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .widthIn(max = 220.dp)
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onLongClick = { nerd = true },
                        ) { quality = true },
                ) {
                    if (isDownloadedSource) {
                        DownloadBadge(
                            status = com.music.spotui.data.offline.OfflineStatus.Done,
                            size = 12.dp,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = source,
                        color = AppMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            var shareMenu by remember { mutableStateOf(false) }
            val shareScope = rememberCoroutineScope()
            Box {
                Icon(
                    painter = painterResource(id = R.drawable.ic_share),
                    tint = Color.White,
                    modifier = Modifier
                        .size(24.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { shareMenu = true },
                    contentDescription = stringResource(R.string.action_share_label),
                )
                DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_link)) },
                        onClick = {
                            shareMenu = false
                            val npUri = SongPlayer.nowPlaying.value.uri
                            val targetUri = when {
                                npUri.startsWith("spotify:") && npUri.split(':').size >= 3 -> npUri
                                npUri.startsWith("ytmusic:") -> npUri
                                SongPlayer.currentTrackId.isNotBlank() && !SongPlayer.currentTrackId.startsWith("ytm:") ->
                                    "spotify:track:${SongPlayer.currentTrackId}"
                                else -> null
                            }
                            if (targetUri != null) {
                                SpotifyCode.shareOrShowCode(
                                    context,
                                    ShareTarget(targetUri, title, artist, coverUri),
                                )
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_as_image)) },
                        onClick = {
                            shareMenu = false
                            shareScope.launch {
                                ShareCard.share(
                                    context, title, artist, coverUri, context.getString(R.string.action_share_label)
                                )
                            }
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.width(28.dp))
            Icon(
                imageVector = PlayerIcons.queue,
                tint = Color.White,
                modifier = Modifier
                    .size(24.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onQueue() },
                contentDescription = stringResource(R.string.action_queue_label),
            )
        }
    }
}

@Composable
fun PlayerOptionsSheet(
    navController: NavController,
    playerViewModel: PlayerViewModel,
    context: Context,
    onDismiss: () -> Unit,
    onOpenQueue: (() -> Unit)? = null,
) {
    val song = nowPlayingSong(playerViewModel)
    SongOptionsSheet(
        song = song,
        navController = navController,
        context = context,
        onDismiss = onDismiss,
        nowPlaying = true,
        onOpenQueue = onOpenQueue,
    )
}

fun openNowPlayingAlbum(playerViewModel: PlayerViewModel, singer: String, scope: kotlinx.coroutines.CoroutineScope, navigate: (String) -> Unit) {
    val song = nowPlayingSong(playerViewModel)
    val albumId = song.albumId
    val albumName = playerViewModel.currentSongAlbum.value.ifBlank { song.album }
    @Suppress("NAME_SHADOWING") val singer = singer.ifBlank { song.singer }
    if (albumId.isNotBlank()) { navigate(albumRoute(albumName, singer, albumId)); return }
    val trackId = SongPlayer.currentTrackId
    val ytmVideoId = com.music.spotui.di.LocalPlayer.ytmVideoIdOf(com.music.spotui.di.LocalPlayer.current())
        ?: song.url.takeIf { it.startsWith("ytmusic:track:") }?.removePrefix("ytmusic:track:")?.substringBefore('|')
    scope.launch {
        val resolved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (!ytmVideoId.isNullOrBlank()) {
                val trackAlbum = runCatching {
                    com.music.spotui.di.YtmSessionManager.metadata.track("ytmusic:track:$ytmVideoId").album?.uri
                }.getOrNull().orEmpty()
                if (trackAlbum.isNotBlank()) trackAlbum
                else if (albumName.isNotBlank()) runCatching {
                    val q = if (singer.isNotBlank()) "$albumName $singer" else albumName
                    val hits = com.music.spotui.di.YtmSessionManager.metadata.albums(q, 0, 5).items
                    hits.firstOrNull { it.name.equals(albumName, ignoreCase = true) }?.uri ?: hits.firstOrNull()?.uri
                }.getOrNull().orEmpty()
                else ""
            } else if (trackId.isNotBlank()) {
                runCatching { app.myspoti.host.android.MyspotiRuntime.api.catalog.track("spotify:track:$trackId").album?.uri }
                    .getOrNull()?.substringAfterLast(":").orEmpty()
            } else ""
        }
        if (resolved.isNotBlank() || albumName.isNotBlank()) navigate(albumRoute(albumName, singer, resolved))
    }
}

fun nowPlayingSong(playerViewModel: PlayerViewModel): SongsModel {
    val np = SongPlayer.nowPlaying.value
    val songId = playerViewModel.currentSongId.value
    val known = playerViewModel.queue.value.firstOrNull { it.id == songId }
    val resolvedUrl = known?.url?.ifBlank { np.uri } ?: np.uri
    return SongsModel(
        id = songId,
        title = playerViewModel.currentSongTitle.value,
        album = known?.album?.ifBlank { null } ?: playerViewModel.currentSongAlbum.value,
        singer = playerViewModel.currentSongSinger.value,
        coverUri = app.myspoti.api.resolveYtmCoverUri(playerViewModel.currentSongCoverUri.value, resolvedUrl),
        url = resolvedUrl,
        spotifyTrackId = SongPlayer.currentTrackId,
        explicit = np.explicit,
        albumId = np.albumUri.substringAfterLast(":", "").ifBlank { known?.albumId.orEmpty() },
    )
}

@Composable
fun AddButton(song: () -> SongsModel, liked: Boolean, size: Dp = 28.dp, onLike: () -> Unit) {
    val context = LocalContext.current
    var savedIn by remember { mutableStateOf<SongsModel?>(null) }
    savedIn?.let { s ->
        SavedInSheet(song = s, context = context, onDismiss = { savedIn = null })
    }
    val current = song()
    if (current.url.startsWith("ytmusic:track:")) {
        LikeButton(liked = liked, size = size, onClick = onLike)
        return
    }
    val contextUri = SongPlayer.nowPlaying.value.contextUri
    val inOwnList by produceState(false, contextUri) {
        value = contextUri.startsWith("spotify:playlist:") &&
            contextUri.substringAfterLast(':') in com.music.spotui.data.api.EditablePlaylists.ids()
    }
    val fromList = SongPlayer.nowPlaying.value.provider.let { it.isBlank() || it == "context" }
    val saved = savedSomewhere(
        liked = liked,
        isRecommendation = SmartShuffle.isRecommendation(current.spotifyTrackId),
        isPlayingTrack = current.spotifyTrackId.isNotBlank() && current.spotifyTrackId == SongPlayer.currentTrackId,
        playingFromOwnList = inOwnList,
        fromList = fromList,
    )
    if (SmartShuffle.isRecommendation(current.spotifyTrackId)) {
        Icon(
            Icons.Outlined.AddCircleOutline,
            contentDescription = stringResource(R.string.smart_shuffle_add),
            tint = Color.White,
            modifier = Modifier.size(size).clip(CircleShape).clickable { SmartShuffle.keep(context, current) },
        )
        return
    }
    LikeButton(liked = saved, size = size) {
        if (saved) savedIn = song() else {
            onLike()
            android.widget.Toast.makeText(context, context.getString(R.string.snackbar_added_to_liked_songs), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun CanvasVideo(url: String, playing: Boolean, onFirstFrame: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val exo = remember(url) { CanvasPlayer.get(context, url) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val requested by rememberUpdatedState(playing)
    val shown by rememberUpdatedState(onFirstFrame)
    LaunchedEffect(exo, playing, lifecycle) {
        exo.playWhenReady = playing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
    DisposableEffect(exo, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            exo.playWhenReady = requested && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        val removeFrame = CanvasPlayer.onFirstFrame { shown() }
        onDispose {
            lifecycle.removeObserver(observer)
            removeFrame()
            exo.playWhenReady = false
        }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        update = { it.player = exo },
        onRelease = { it.player = null },
        factory = { ctx ->
            (android.view.LayoutInflater.from(ctx).inflate(R.layout.canvas_player_view, null) as androidx.media3.ui.PlayerView).apply {
                setArtworkDisplayMode(androidx.media3.ui.PlayerView.ARTWORK_DISPLAY_MODE_OFF)
                setDefaultArtwork(null)
                player = exo
            }
        },
    )
}

private const val CANVAS_FADE_MS = 680

private object PlayerIcons {
    private fun stroked(name: String, w: Float = 2f, build: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = androidx.compose.ui.graphics.SolidColor(Color.Black),
                strokeLineWidth = w,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = build,
            )
        }.build()

    val check: ImageVector = stroked("check", 3f) {
        moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f)
    }
    private fun PathBuilder.loop() {
        moveTo(3f, 12f); verticalLineTo(9f); arcTo(4f, 4f, 0f, false, true, 7f, 5f)
        horizontalLineTo(17f); arcTo(4f, 4f, 0f, false, true, 21f, 9f)
        verticalLineTo(12f); arcTo(4f, 4f, 0f, false, true, 17f, 16f)
        horizontalLineTo(8f)
        moveTo(11f, 12.5f); lineTo(7.5f, 16f); lineTo(11f, 19.5f)
    }
    val repeat: ImageVector = stroked("repeat") { loop() }
    val repeatOne: ImageVector = stroked("repeatOne") {
        loop()
        moveTo(10.5f, 8.8f); lineTo(12.5f, 7.8f); verticalLineTo(13f)
    }
    val lyrics: ImageVector = stroked("lyrics", 2f) {
        moveTo(4f, 6.5f); horizontalLineTo(20f)
        moveTo(4f, 12f); horizontalLineTo(16f)
        moveTo(4f, 17.5f); horizontalLineTo(12f)
    }
    val queue: ImageVector = stroked("queue", 1.8f) {
        moveTo(8.5f, 5f); horizontalLineTo(15.5f)
        moveTo(4.5f, 10f); horizontalLineTo(19.5f)
        moveTo(4.5f, 14.5f); horizontalLineTo(19.5f)
        moveTo(4.5f, 19f); horizontalLineTo(19.5f)
    }
}

/** In dual playback a long video buffer alone cannot guarantee audible playback. */
internal fun commonBufferedFraction(audio: Float?, video: Float?): Float? =
    if (audio == null || video == null) null else minOf(audio, video).coerceIn(0f, 1f)
