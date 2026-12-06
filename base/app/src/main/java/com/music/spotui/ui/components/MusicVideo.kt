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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
 * Screen 13: Fullscreen landscape clip controls with top metadata + `Аудио | Клип` + `♥` + `+`,
 * central squircle transport, and wide acoustic waveform scrubber.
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
    BackHandler { MusicVideoController.fullscreen.value = false }
    val context = LocalContext.current
    var controls by remember { mutableStateOf(true) }
    var touch by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(controls, touch, dragging, controlsLocked) {
        if (controls && !dragging && !controlsLocked) {
            delay(4000)
            controls = false
        }
    }

    val state = Graph.currentSongState
    val playing = state.playingState.value
    val frame = rememberFrameClock(playing && controls, fps = 60, allowHighFps = true)
    val qualityLabel = MusicVideoController.currentQualityLabel()

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { controls = !controls } },
    ) {
        AnimatedVisibility(visible = controls, enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xBD080A10),
                                Color.Transparent,
                                Color(0xD1080A10),
                            )
                        )
                    )
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                // Top bar
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    ) {
                        OverlaySquareButton(
                            onClick = { MusicVideoController.fullscreen.value = false },
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.video_fullscreen_exit),
                                tint = OrpheusColors.TextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        ServiceInlineIcon(service = service, size = 24.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.title.value,
                                color = OrpheusColors.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${state.singer.value} · $qualityLabel HD",
                                color = Color(0xFFB4BDD0),
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OrpheusMediaSwitchPill(
                            isClip = true,
                            onSelectAudio = {
                                touch++
                                PlayerPreferences.setPreferredMode(context, PreferredMediaMode.AUDIO)
                                MusicVideoController.fullscreen.value = false
                            },
                            onSelectClip = { touch++ },
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xDB0D1018))
                                .border(1.dp, Color(0xFF31394F), RoundedCornerShape(12.dp))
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
                        OverlaySquareButton(
                            onClick = {
                                touch++
                                onAddToPlaylist()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(R.string.context_menu_add_to_another_playlist),
                                tint = OrpheusColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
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
                            .size(46.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xDB0D1018))
                            .border(1.dp, Color(0xFF31394F), RoundedCornerShape(16.dp))
                            .pressable(0.92f) {
                                touch++
                                SongPlayer.previous()
                            },
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_player_skip),
                            contentDescription = stringResource(R.string.np_content_desc_prev),
                            tint = OrpheusColors.TextPrimary,
                            modifier = Modifier.size(20.dp).graphicsLayer { scaleX = -1f },
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 82.dp, height = 60.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(OrpheusColors.TextPrimary)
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
                            modifier = Modifier.size(28.dp),
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xDB0D1018))
                            .border(1.dp, Color(0xFF31394F), RoundedCornerShape(16.dp))
                            .pressable(0.92f) {
                                touch++
                                SongPlayer.next()
                            },
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_player_skip),
                            contentDescription = stringResource(R.string.np_content_desc_next),
                            tint = OrpheusColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Bottom wide waveform scrubber row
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
                        fontWeight = FontWeight.SemiBold,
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
                        color = Color(0xFFB4BDD0),
                        fontSize = 11.5.sp,
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF171B28))
                            .border(1.dp, Color(0xFF2B334B), RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = qualityLabel,
                            color = Color(0xFFDCE2F0),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF171B28))
                            .border(1.dp, Color(0xFF2B334B), RoundedCornerShape(12.dp))
                            .clickable { MusicVideoController.fullscreen.value = false },
                    ) {
                        Icon(
                            Icons.Default.FullscreenExit,
                            contentDescription = stringResource(R.string.video_fullscreen_exit),
                            tint = OrpheusColors.TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlaySquareButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xDB0D1018))
            .border(1.dp, Color(0xFF31394F), RoundedCornerShape(12.dp))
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
