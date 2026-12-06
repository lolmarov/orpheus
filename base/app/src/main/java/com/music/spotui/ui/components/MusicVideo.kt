package com.music.spotui.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.music.spotui.data.repository.DoubleLikeRequest
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PlayerPreferences
import com.music.spotui.data.preferences.PreferredMediaMode
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.screens.OrpheusWaveformScrubber
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * The music video (YouTube, synced to Spotify/YTM by [MusicVideoController]) rendered by
 * ExoPlayer into a TextureView: a normal view, so it scrolls, clips and animates with
 * the rest of the UI. Only the [active] surface receives the frames.
 */
@Composable
fun VideoSurface(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    fitHeight: Boolean = false,
    pip: Boolean = false,
    onTap: (() -> Unit)? = null,
) {
    val ratio = MusicVideoController.aspect.floatValue.coerceIn(0.4f, 3f)
    var view by remember { mutableStateOf<android.view.TextureView?>(null) }
    val player = MusicVideoController.player
    // In the picture-in-picture window only its own surface shows the clip; outside it, never that one.
    val mine = pip == MusicVideoController.inPip.value
    DisposableEffect(player, view, active, mine) {
        val v = view
        val attached = player != null && v != null && active && mine
        if (attached) {
            player.setVideoTextureView(v)
            MusicVideoController.surfaces++
        }
        onDispose {
            if (attached) MusicVideoController.surfaces--
            if (player != null && v != null) player.clearVideoTextureView(v)
        }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { ctx -> android.view.TextureView(ctx).also { view = it } },
        modifier = modifier
            .then(
                if (fitHeight) Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true)
                else Modifier.fillMaxWidth().aspectRatio(ratio)
            )
            .background(Color.Black)
            .then(
                if (onTap != null) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTap,
                ) else Modifier
            ),
    )
}

/**
 * 2-position segmented switch `Аудио | Клип` (only shown when the current track has a video).
 */
@Composable
fun OrpheusMediaSwitchPill(
    isClip: Boolean,
    onSelectAudio: () -> Unit,
    onSelectClip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(Color(0xE00D1018))
            .border(1.dp, Color(0xFF2D3347), RoundedCornerShape(15.dp))
            .padding(3.dp),
    ) {
        MediaSwitchSegment(
            label = "Аудио",
            active = !isClip,
            onClick = onSelectAudio,
        )
        MediaSwitchSegment(
            label = "Клип",
            active = isClip,
            onClick = onSelectClip,
        )
    }
}

@Composable
private fun MediaSwitchSegment(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(24.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) OrpheusColors.AccentCoral else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = label,
            color = if (active) Color.White else Color(0xFFA4AEBF),
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** Full-screen icon button shown in the bottom-right corner of portrait clips. */
@Composable
fun VideoFullscreenButton(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .padding(10.dp)
            .size(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xE00D1018))
            .border(1.dp, Color(0xFF343C54), RoundedCornerShape(10.dp))
            .clickable { MusicVideoController.fullscreen.value = true },
    ) {
        Icon(
            Icons.Default.Fullscreen,
            contentDescription = stringResource(R.string.video_fullscreen_enter),
            tint = OrpheusColors.TextPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Shared floating video quality selector popover triggered from the gear icon (`⚙`)
 * in both vertical clip mode and fullscreen clip mode.
 */
@Composable
fun ClipQualityPopover(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val selected = MusicVideoController.selectedQuality.value
    val activeLabel = MusicVideoController.currentQualityLabel()
    val available = MusicVideoController.availableHeights.value

    Column(
        modifier = modifier
            .width(214.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFA111622))
            .border(1.dp, Color(0xFF2E3650), RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {}
            .padding(vertical = 10.dp, horizontal = 8.dp),
    ) {
        Text(
            text = "КАЧЕСТВО ВИДЕО",
            color = OrpheusColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
        ClipQuality.entries.forEach { option ->
            val enabled = option.maxHeight == null || available.isEmpty() || available.any { it <= option.maxHeight }
            if (!enabled) return@forEach
            val active = option == selected
            val display = if (option == ClipQuality.AUTO) "Авто ($activeLabel)" else option.label
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) OrpheusColors.AccentCoral.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable {
                        MusicVideoController.setQuality(context, option)
                        onDismiss()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (active) OrpheusColors.AccentCoral else Color(0xFF2B3246)),
                )
                Text(
                    text = display,
                    color = if (active) OrpheusColors.TextPrimary else Color(0xFFB4BCD0),
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Screen 02 & 03 (v0.3.0): Fullscreen landscape clip overlay in strict Fit geometry.
 * Side controls sit inside black side pillars cleanly separated from video edges,
 * top/bottom scrims sit underneath all chrome so `Аудио | Клип` stays bright,
 * and a gear icon opens [ClipQualityPopover].
 */
@Composable
fun VideoFullscreenOverlay(
    service: ServiceSource = ServiceSource.SPOTIFY,
    liked: Boolean = false,
    onToggleLike: () -> Unit = { SongPlayer.setLiked(!liked) },
    doubleLikeRequestProvider: () -> DoubleLikeRequest? = { null },
    onAddToPlaylist: () -> Unit = {},
    controlsLocked: Boolean = false,
) {
    val context = LocalContext.current
    var controls by remember { mutableStateOf(true) }
    var touch by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var showQualityMenu by remember { mutableStateOf(false) }

    BackHandler {
        if (showQualityMenu) showQualityMenu = false
        else MusicVideoController.fullscreen.value = false
    }

    LaunchedEffect(controls, touch, dragging, controlsLocked, showQualityMenu) {
        if (controls && !dragging && !controlsLocked && !showQualityMenu) {
            delay(4000)
            controls = false
        }
    }

    val state = Graph.currentSongState
    val playing = state.playingState.value
    val frame = rememberFrameClock(playing && controls, fps = 60, allowHighFps = true)
    val qualityLabel = MusicVideoController.currentQualityLabel()
    val videoRatio = MusicVideoController.aspect.floatValue.coerceIn(0.8f, 2.5f)
    val svcLabel = if (service == ServiceSource.YTM) "YouTube Music" else "Spotify"

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures {
                    if (showQualityMenu) {
                        showQualityMenu = false
                        touch++
                    } else {
                        controls = !controls
                    }
                }
            },
    ) {
        AnimatedVisibility(visible = controls, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                // Scrims drawn FIRST beneath all buttons & pills so nothing is dimmed
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(listOf(Color(0xD905070C), Color.Transparent))
                        )
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, Color(0xE605070C)))
                        )
                )

                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        .displayCutoutPadding()
                        .systemBarsPadding(),
                ) {
                    val renderedVideoW = minOf(maxWidth, maxHeight * videoRatio)
                    val sideZoneW = ((maxWidth - renderedVideoW) / 2f).coerceIn(58.dp, 120.dp)

                    // Left black pillar: [v] Exit fullscreen
                    Box(
                        contentAlignment = Alignment.TopCenter,
                        modifier = Modifier
                            .width(sideZoneW)
                            .fillMaxHeight()
                            .align(Alignment.CenterStart)
                            .padding(top = 16.dp),
                    ) {
                        OverlayCircleButton(
                            onClick = { MusicVideoController.fullscreen.value = false },
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.video_fullscreen_exit),
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // Right black pillar: [+], [♥] top stack; [⚙], [⛶] bottom stack
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .width(sideZoneW)
                            .fillMaxHeight()
                            .align(Alignment.CenterEnd)
                            .padding(vertical = 16.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OverlayCircleButton(
                                onClick = {
                                    touch++
                                    onAddToPlaylist()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = stringResource(R.string.context_menu_add_to_another_playlist),
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xEB121622))
                                    .border(1.dp, Color(0x2AFFFFFF), CircleShape)
                                    .doubleLikeHold(
                                        requestProvider = {
                                            touch++
                                            doubleLikeRequestProvider()
                                        },
                                        onSingleTap = {
                                            touch++
                                            onToggleLike()
                                        },
                                    ),
                            ) {
                                HeartGlyph(
                                    color = if (liked) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OverlaySquareButton(
                                selected = showQualityMenu,
                                onClick = {
                                    touch++
                                    showQualityMenu = !showQualityMenu
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Качество видео",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            OverlaySquareButton(
                                onClick = { MusicVideoController.fullscreen.value = false },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FullscreenExit,
                                    contentDescription = stringResource(R.string.video_fullscreen_exit),
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // Video safe content area (20dp inset inside rendered video boundaries)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                start = sideZoneW + 20.dp,
                                end = sideZoneW + 20.dp,
                                top = 16.dp,
                                bottom = 16.dp,
                            ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 14.dp)) {
                                Text(
                                    text = state.title.value,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "$svcLabel · ${state.singer.value} · $qualityLabel",
                                    color = Color(0xFFCFD6E6),
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OrpheusMediaSwitchPill(
                                isClip = true,
                                onSelectAudio = {
                                    touch++
                                    PlayerPreferences.setPreferredMode(context, PreferredMediaMode.AUDIO)
                                    MusicVideoController.fullscreen.value = false
                                },
                                onSelectClip = { touch++ },
                            )
                        }

                        // Center transport
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(26.dp),
                            modifier = Modifier.align(Alignment.Center),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xD80D1018))
                                    .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(16.dp))
                                    .pressable(0.92f) {
                                        touch++
                                        SongPlayer.previous()
                                    },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_player_skip),
                                    contentDescription = stringResource(R.string.np_content_desc_prev),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp).graphicsLayer { scaleX = -1f },
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color.White)
                                    .pressable(0.94f) {
                                        touch++
                                        if (playing) SongPlayer.pause() else SongPlayer.play()
                                    },
                            ) {
                                PlayPauseIcon(
                                    playing = playing,
                                    contentDescription = if (playing) stringResource(R.string.content_description_pause_button)
                                    else stringResource(R.string.content_description_play_button),
                                    tint = OrpheusColors.Background,
                                    modifier = Modifier.size(24.dp),
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xD80D1018))
                                    .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(16.dp))
                                    .pressable(0.92f) {
                                        touch++
                                        SongPlayer.next()
                                    },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_player_skip),
                                    contentDescription = stringResource(R.string.np_content_desc_next),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        // Bottom scrubber strictly inside video boundaries (no 1080p text duplicate!)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                        ) {
                            val totalDur = MusicVideoController.duration().coerceAtLeast(0L)
                            val shownCur = if (dragging) (dragValue * totalDur).toLong() else MusicVideoController.position().coerceAtLeast(0L)
                            Text(
                                text = formatClipTime(shownCur),
                                color = OrpheusColors.AccentCoral,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            OrpheusWaveformScrubber(
                                fraction = {
                                    frame.value
                                    if (dragging) dragValue else {
                                        val d = MusicVideoController.duration()
                                        if (d > 0) (MusicVideoController.position().toFloat() / d).coerceIn(0f, 1f) else 0f
                                    }
                                },
                                onDrag = {
                                    touch++
                                    dragging = true
                                    dragValue = it
                                },
                                onRelease = {
                                    MusicVideoController.seekTo((dragValue * MusicVideoController.duration()).toLong())
                                    dragging = false
                                },
                                unplayedColor = Color(0xFF343C54),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatClipTime(totalDur),
                                color = Color(0xFFCFD6E6),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    if (showQualityMenu) {
                        ClipQualityPopover(
                            onDismiss = {
                                showQualityMenu = false
                                touch++
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = sideZoneW + 12.dp, bottom = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayCircleButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color(0xEB121622))
            .border(1.dp, Color(0x2AFFFFFF), CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        content()
    }
}

@Composable
private fun OverlaySquareButton(
    selected: Boolean = false,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) OrpheusColors.AccentCoral else Color(0xEB121622))
            .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        content()
    }
}

private fun formatClipTime(durationMs: Long): String {
    val safe = durationMs.coerceAtLeast(0L)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(safe)
    val seconds = TimeUnit.MILLISECONDS.toSeconds(safe) - TimeUnit.MINUTES.toSeconds(minutes)
    return String.format(java.util.Locale.ROOT, "%d:%02d", minutes, seconds)
}

/** What the picture-in-picture window shows: the clip alone, centred on black. */
@Composable
fun PipVideo() {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        VideoSurface(fitHeight = true, pip = true)
    }
}
