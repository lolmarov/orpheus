package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.GeniusMeaning
import com.music.spotui.data.api.LyricTranslate
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.data.preferences.isLyricsAiTranslate
import com.music.spotui.data.preferences.isLyricsHumanTranslate
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.OutputLag
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.AboutSheet
import com.music.spotui.ui.components.LyricsSourceSheet
import com.music.spotui.ui.components.NoteSheet
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.SkeletonLyrics
import com.music.spotui.ui.components.notesByLine
import com.music.spotui.ui.components.orpheusCoverBackdrop
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.readerLanguage
import com.music.spotui.ui.components.rememberCoverBackdropColor
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.components.secondaryClick
import com.music.spotui.ui.components.shareLyricCard
import com.music.spotui.ui.components.shareLyricLines
import com.music.spotui.ui.look.lastPress
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.look.tapTime
import com.music.spotui.ui.look.toSwept
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.viewmodel.LyricsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private data class LyricsPalette(
    val background: Color,
    val pastText: Color,
    val upcomingText: Color,
    val highlight: Color,
    val translationActive: Color,
    val translationUpcoming: Color,
    val translationPast: Color,
)

private fun orpheusLyricsPalette(): LyricsPalette = LyricsPalette(
    background = OrpheusColors.Background,
    pastText = Color(0xFF4D566B),
    upcomingText = OrpheusColors.TextSecondary,
    highlight = OrpheusColors.TextPrimary,
    translationActive = OrpheusColors.AccentCoral,
    translationUpcoming = Color(0xFF5E677D),
    translationPast = Color(0xFF3E4658),
)

private fun cardPaletteFor(lyrics: Lyrics?, accent: Color): LyricsPalette {
    lyrics?.colors?.let { c ->
        val hi = Color(c.highlight)
        var bg = Color(c.background)
        var step = 0
        while (contrast(hi, bg) < MIN_CONTRAST && step < 8) {
            bg = lerp(bg, if (hi.luminance() > 0.5f) Color.Black else Color.White, 0.12f)
            step++
        }
        val text = Color(c.text).let { t -> if (contrast(t.copy(alpha = 1f), bg) < 1.8f) hi.copy(alpha = 0.55f) else t }
        return LyricsPalette(
            background = bg,
            pastText = hi.copy(alpha = 0.6f),
            upcomingText = text,
            highlight = hi,
            translationActive = hi.copy(alpha = 0.78f),
            translationUpcoming = text.copy(alpha = 0.7f),
            translationPast = hi.copy(alpha = 0.45f),
        )
    }
    val bg = lerp(accent, Color.Black, 0.15f)
    val text = if (bg.luminance() > 0.35f) Color.Black.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.72f)
    return LyricsPalette(
        background = bg,
        pastText = Color.White.copy(alpha = 0.55f),
        upcomingText = text,
        highlight = Color.White,
        translationActive = OrpheusColors.AccentCoral,
        translationUpcoming = text.copy(alpha = 0.7f),
        translationPast = Color.White.copy(alpha = 0.4f),
    )
}

private fun contrast(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

private const val MIN_CONTRAST = 3.2f

@Composable
private fun rememberPosition(running: Boolean): () -> Long {
    val frame = rememberFrameClock(running, fps = 30)
    return remember(frame) {
        { frame.value; (SongPlayer.getCurrentPosition() - OutputLag.ms()).coerceAtLeast(0L) }
    }
}

private const val LINE_LEAD_MS = 150L

private fun activeIndexFor(lyrics: Lyrics, positionMs: Long): Int {
    if (!lyrics.synced) return -1
    var lo = 0
    var hi = lyrics.lines.size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lyrics.lines[mid].timeMs <= positionMs + LINE_LEAD_MS) {
            found = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return found
}

private fun sungChars(words: List<LyricWord>, starts: List<Int>, p: Long): Float {
    var out = 0f
    for (i in words.indices) {
        if (p < words[i].startMs) break
        out = (starts[i] + words[i].text.length).toFloat()
    }
    return out
}

private fun jumpTo(timeMs: Long) {
    Haptics.click()
    SongPlayer.logLyricJump(timeMs)
    SongPlayer.seekTo(timeMs)
    if (!SongPlayer.isPlaying()) SongPlayer.play()
}

private fun shareLyrics(context: Context, title: String, artist: String, line: String?) {
    val id = SongPlayer.currentTrackId
    val npUri = SongPlayer.nowPlaying.value.uri
    val text = buildString {
        if (!line.isNullOrBlank() && line != "♪") append("« ").append(line).append(" »\n")
        append(title).append(" · ").append(artist)
        when {
            id.isNotBlank() -> append("\nhttps://open.spotify.com/track/").append(id)
            npUri.startsWith("ytmusic:track:") -> {
                val vid = npUri.removePrefix("ytmusic:track:").substringBefore('|').trim()
                if (vid.isNotBlank()) append("\nhttps://music.youtube.com/watch?v=").append(vid)
            }
        }
    }
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.lyrics_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun rememberLyricsState(vm: LyricsViewModel, title: String, artist: String, hold: Boolean = false): LyricsViewModel.State {
    val playingUri = SongPlayer.nowPlaying.value.uri
    val sources by LyricsApi.sourcesTick.collectAsState()
    var seen by remember { mutableStateOf(sources) }
    LaunchedEffect(title, artist, playingUri, SongPlayer.currentTrackId, sources, hold) {
        if (hold) return@LaunchedEffect
        val again = seen != sources
        seen = sources
        SongPlayer.currentLyricsTrack()?.let { vm.load(it, force = again) }
    }
    return vm.state.collectAsState().value
}

/**
 * Keeps the screen awake while synced lyrics are active and [LyricsKeepAwakePref] is enabled.
 * Uses Compose's reference-counted [Modifier.keepScreenOn] so disposing lyrics never clears
 * another owner's keep-screen-on request (e.g. an active music video clip).
 */
@Composable
internal fun KeepScreenOnForLyrics(active: Boolean) {
    val on = active && LyricsKeepAwakePref.on
    if (on) {
        Box(modifier = Modifier.size(0.dp).keepScreenOn())
    }
}

@Composable
private fun AutoFollow(
    listState: LazyListState,
    activeIndex: Int,
    offsetPx: Int,
    enabled: Boolean,
    autoFollow: Boolean,
    onManualScroll: () -> Unit,
) {
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) onManualScroll()
        }
    }
    var placed by remember(listState) { mutableStateOf(false) }
    LaunchedEffect(activeIndex, enabled, autoFollow) {
        if (!enabled || !autoFollow || activeIndex < 0) return@LaunchedEffect
        if (!placed) {
            placed = true
            listState.scrollToItem(activeIndex, -offsetPx)
        } else {
            listState.animateScrollToItem(activeIndex, -offsetPx)
        }
    }
}

@Composable
private fun LyricLineText(
    line: LyricLine,
    state: Int, // -1 sung, 0 current, 1 upcoming, 2 unsynced
    palette: LyricsPalette,
    baseFontSize: TextUnit,
    position: () -> Long,
    translation: String?,
    onTap: ((Long) -> Unit)?,
    modifier: Modifier = Modifier,
    romanization: String? = null,
    duet: Boolean = false,
    annotated: Boolean = false,
    onHold: (() -> Unit)? = null,
    selected: Boolean = false,
    showActiveCoralBar: Boolean = true,
) {
    val isCurrent = state == 0
    val targetColor = when (state) {
        -1 -> palette.pastText
        0 -> palette.highlight
        else -> palette.upcomingText
    }
    val color by animateColorAsState(targetColor, tween(200), label = "lyricColor")
    val barProgress by animateFloatAsState(if (isCurrent && showActiveCoralBar) 1f else 0f, tween(180), label = "lyricBar")
    val fontSize = if (isCurrent) (baseFontSize.value + 3.5f).sp else baseFontSize
    val fontWeight = if (isCurrent || state == 2) FontWeight.Bold else FontWeight.SemiBold

    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var pressAt by remember { mutableStateOf(Offset.Zero) }
    val swept = remember(line) { line.toSwept() }
    val picked by animateFloatAsState(if (selected) 1f else 0f, tween(180), label = "lyricPicked")
    val align = if (duet && line.voice == 2) TextAlign.End else TextAlign.Start

    val lineModifier = modifier
        .fillMaxWidth()
        .drawBehind {
            if (picked > 0f) {
                drawRoundRect(
                    OrpheusColors.AccentCoral.copy(alpha = 0.20f * picked),
                    Offset(-10.dp.toPx(), -5.dp.toPx()),
                    Size(size.width + 20.dp.toPx(), size.height + 10.dp.toPx()),
                    CornerRadius(12.dp.toPx()),
                )
            }
            if (barProgress > 0.01f) {
                val barWidth = 3.dp.toPx()
                drawRoundRect(
                    color = OrpheusColors.AccentCoral.copy(alpha = barProgress),
                    topLeft = Offset(0f, 3.dp.toPx()),
                    size = Size(barWidth, (size.height - 6.dp.toPx()).coerceAtLeast(12.dp.toPx())),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                )
            }
        }
        .padding(start = (12f * barProgress).dp)
        .then(
            if (onTap != null || onHold != null) {
                Modifier
                    .secondaryClick(onHold)
                    .lastPress { at, _ -> pressAt = at }
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = onHold,
                        onClick = { onTap?.invoke(layout?.let { tapTime(swept, it, pressAt) } ?: line.timeMs) },
                    )
            } else Modifier
        )

    val underline = if (!annotated) Modifier else Modifier.drawBehind {
        val t = layout ?: return@drawBehind
        val dot = 2.dp.toPx()
        val effect = PathEffect.dashPathEffect(floatArrayOf(0.01f, dot * 2.5f))
        for (r in 0 until t.lineCount) {
            val y = t.getLineBaseline(r) + 5.dp.toPx()
            drawLine(
                color.copy(alpha = color.alpha * 0.55f),
                Offset(t.getLineLeft(r), y),
                Offset(t.getLineRight(r), y),
                strokeWidth = dot,
                cap = StrokeCap.Round,
                pathEffect = effect,
            )
        }
    }

    Column(lineModifier) {
        val words = line.words
        if (isCurrent && words != null) {
            val shown = remember(line) { words.joinToString("") { it.text }.trimEnd() }
            val starts = remember(line) { var c = 0; words.map { w -> c.also { c += w.text.length } } }
            var fill by remember { mutableStateOf<TextLayoutResult?>(null) }
            Box {
                Text(
                    text = shown,
                    color = palette.upcomingText,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.28f,
                    fontWeight = FontWeight.Bold,
                    textAlign = align,
                    onTextLayout = { layout = it },
                    modifier = Modifier.fillMaxWidth().then(underline),
                )
                Text(
                    text = shown,
                    color = palette.highlight,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.28f,
                    fontWeight = FontWeight.Bold,
                    textAlign = align,
                    onTextLayout = { fill = it },
                    modifier = Modifier.fillMaxWidth().drawWithContent {
                        val l = fill ?: return@drawWithContent
                        val off = sungChars(words, starts, position() + LINE_LEAD_MS).coerceAtMost(shown.length.toFloat())
                        if (off <= 0f) return@drawWithContent
                        if (off >= shown.length) {
                            drawContent()
                            return@drawWithContent
                        }
                        val whole = off.toInt()
                        val row = l.getLineForOffset(whole)
                        val x0 = l.getHorizontalPosition(whole, true)
                        val x1 = if (l.getLineForOffset(whole + 1) == row) l.getHorizontalPosition(whole + 1, true) else l.getLineRight(row)
                        val x = x0 + (x1 - x0) * (off - whole)
                        val path = Path()
                        for (r in 0 until row) path.addRect(Rect(0f, l.getLineTop(r), size.width, l.getLineBottom(r)))
                        path.addRect(Rect(0f, l.getLineTop(row), x, l.getLineBottom(row)))
                        clipPath(path) { this@drawWithContent.drawContent() }
                    },
                )
            }
        } else {
            Text(
                text = line.text,
                color = color,
                fontSize = fontSize,
                lineHeight = fontSize * 1.28f,
                fontWeight = fontWeight,
                textAlign = align,
                onTextLayout = { layout = it },
                modifier = Modifier.fillMaxWidth().then(underline),
            )
        }

        if (!line.background.isNullOrBlank()) {
            Text(
                text = line.background.orEmpty(),
                color = color.copy(alpha = 0.65f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }

        if (!romanization.isNullOrBlank()) {
            val romColor = when (state) {
                0 -> palette.upcomingText
                -1 -> palette.translationPast
                else -> palette.translationUpcoming
            }
            Text(
                text = romanization.orEmpty(),
                color = romColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                fontStyle = FontStyle.Italic,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
            )
        }

        if (!translation.isNullOrBlank()) {
            val trColor = when (state) {
                0 -> palette.translationActive
                -1 -> palette.translationPast
                else -> palette.translationUpcoming
            }
            Text(
                text = translation.orEmpty(),
                color = trColor,
                fontSize = if (isCurrent) 13.5.sp else 12.5.sp,
                fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = if (romanization.isNullOrBlank()) 4.dp else 6.dp),
            )
        }
    }
}

private fun lineState(lyrics: Lyrics, index: Int, active: Int): Int = when {
    !lyrics.synced -> 2
    index < active -> -1
    index == active -> 0
    else -> 1
}

private fun Modifier.revealIn(reveal: (() -> Float)?, start: Float, riseDp: Float, span: Float = 0.3f): Modifier =
    if (reveal == null) this else graphicsLayer {
        val a = ((reveal() - start) / span).coerceIn(0f, 1f)
        alpha = a
        translationY = (1f - a) * riseDp.dp.toPx()
    }

/**
 * Screen 15: Orpheus Synced Lyrics with Translation (`LyricTranslate`), Romanization (`LyricsRomanize`),
 * live cover-matched gradient backdrop, and compact waveform playback dock.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun LyricsScreen(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
    coverUri: String = "",
    reveal: (() -> Float)? = null,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val state = rememberLyricsState(vm, title, artist)
    val lyrics = (state as? LyricsViewModel.State.Loaded)?.lyrics
    val palette = remember { orpheusLyricsPalette() }
    val playing = Graph.currentSongState.playingState.value
    val position = rememberPosition(playing)
    KeepScreenOnForLyrics(playing && lyrics != null)

    val activeLocale = androidx.core.os.ConfigurationCompat.getLocales(androidx.compose.ui.platform.LocalConfiguration.current)[0]
        ?: androidx.compose.ui.text.intl.Locale.current.platformLocale
    val targetLanguage = getLyricTranslateLang(context).ifBlank { activeLocale.language.ifBlank { "en" } }
    var sourcesOpen by remember { mutableStateOf(false) }

    val selecting by vm.selecting.collectAsState()
    val picked by vm.picked.collectAsState()
    BackHandler(enabled = selecting) { vm.stopSelecting() }
    DisposableEffect(Unit) { onDispose { vm.stopSelecting() } }

    val lang = readerLanguage()
    val npUri = SongPlayer.nowPlaying.value.uri
    val trackId = SongPlayer.currentTrackId.ifBlank { npUri.substringAfterLast(':') }
    val meaning = GeniusMeaning.current.value?.takeIf { it.first == trackId }?.second
    var meaningOpen by remember { mutableStateOf(false) }
    var noteOpen by remember { mutableStateOf<Int?>(null) }
    val haptics = LocalHapticFeedback.current
    val hintPrefs = remember { context.getSharedPreferences("lyrics", Context.MODE_PRIVATE) }
    var hintSeen by remember { mutableStateOf(hintPrefs.getBoolean("genius_hold_hint_seen", false)) }

    LaunchedEffect(trackId, title, artist) {
        if (meaning == null && SongPlayer.currentTrackId.isNotBlank()) {
            GeniusMeaning.prefetch(trackId, title, artist, lang)
        }
    }

    val loadedState = state as? LyricsViewModel.State.Loaded
    val translationActive = loadedState?.showTranslation == true
    val translatingNow = loadedState?.translating == true && loadedState.translationRequested
    val baseFontSize = 18.5.sp
    val backdropColor = rememberCoverBackdropColor(coverUri = coverUri, fallbackColor = accentColor)
    val shareScope = rememberCoroutineScope()

    LaunchedEffect(loadedState?.translationErrorSeq) {
        val st = loadedState ?: return@LaunchedEffect
        val err = st.translationError ?: return@LaunchedEffect
        if (st.translationErrorSeq <= 0) return@LaunchedEffect
        val msgRes = when (err) {
            LyricsViewModel.TranslationError.FAILED -> R.string.lyrics_translate_failed
            LyricsViewModel.TranslationError.SAME_LANGUAGE -> R.string.lyrics_translate_same_language
            LyricsViewModel.TranslationError.DATA_SAVER -> R.string.lyrics_translate_data_saver
        }
        android.widget.Toast.makeText(context, context.getString(msgRes), android.widget.Toast.LENGTH_SHORT).show()
    }

    if (sourcesOpen) LyricsSourceSheet(onDismiss = { sourcesOpen = false }, vm = vm)
    meaning?.takeIf { !it.about.isNullOrBlank() }?.let { m ->
        if (meaningOpen) AboutSheet(m, OrpheusColors.Background) { meaningOpen = false }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .orpheusCoverBackdrop(
                backdropColor = backdropColor,
                baseAlpha = { if (reveal == null) 1f else (reveal() / 0.08f).coerceIn(0f, 1f) },
            )
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // ── Header: [↓] [mini-cover + Title/Artist] [Ром. (if available) + Перевод] ──
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .revealIn(reveal, 0.3f, 8f),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .pressable(0.90f, onClick = onClose),
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.lyrics_fullscreen_close_button_readout_value),
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(OrpheusColors.SurfaceRaised),
                ) {
                    if (coverUri.isNotBlank()) {
                        GlideImage(
                            transition = CrossFade,
                            model = coverUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            loading = placeholder(R.drawable.placeholder),
                            failure = placeholder(R.drawable.placeholder),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = artist,
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (translationActive) Color(0xFF261622) else Color(0xFF141824))
                    .border(
                        width = 1.dp,
                        color = if (translationActive) OrpheusColors.AccentCoral else Color(0xFF232A3D),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .clickable(enabled = loadedState != null && !translatingNow) {
                        vm.toggleTranslation(
                            targetLang = targetLanguage,
                            humanEnabled = isLyricsHumanTranslate(context),
                            aiEnabled = isLyricsAiTranslate(context),
                        )
                    }
                    .padding(horizontal = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (translatingNow) {
                        CircularProgressIndicator(
                            color = OrpheusColors.AccentCoral,
                            strokeWidth = 1.8.dp,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    Text(
                        text = "Перевод",
                        color = if (loadedState != null) OrpheusColors.TextPrimary else OrpheusColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // ── Lyrics Body ──
        when (state) {
            is LyricsViewModel.State.Loading -> {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SkeletonLyrics(OrpheusColors.TextSecondary)
                }
            }

            is LyricsViewModel.State.NotFound -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                ) {
                    Text(
                        text = stringResource(R.string.lyrics_fullscreen_no_lyrics_error_version_two),
                        color = OrpheusColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(OrpheusColors.Surface)
                            .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(12.dp))
                            .clickable { sourcesOpen = true }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.lyrics_other_source),
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            is LyricsViewModel.State.Loaded -> {
                val l = state.lyrics
                val m = meaning
                noteOpen?.let { n -> if (m != null) NoteSheet(m, n, OrpheusColors.Background) { noteOpen = null } }

                Crossfade(
                    targetState = l,
                    animationSpec = tween(380),
                    label = "lyricsSwap",
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { curLyrics ->
                    val curActive by remember(curLyrics) { derivedStateOf { activeIndexFor(curLyrics, position()) } }
                    val notes = remember(curLyrics, meaning) { meaning?.let { mn -> notesByLine(mn, curLyrics.lines.map { it.text }) }.orEmpty() }
                    val listState = rememberLazyListState()
                    val duet = curLyrics.hasDuet
                    val romanizing = false
                    val staggerBase = remember(curLyrics) { (curActive - 4).coerceAtLeast(0) }

                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val offsetPx = with(LocalDensity.current) { (maxHeight * 0.28f).roundToPx() }
                        var autoFollow by remember(curLyrics) { mutableStateOf(true) }
                        AutoFollow(
                            listState = listState,
                            activeIndex = curActive,
                            offsetPx = offsetPx,
                            enabled = curLyrics.synced && !selecting,
                            autoFollow = autoFollow,
                            onManualScroll = { if (curLyrics.synced && !selecting) autoFollow = false },
                        )
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            if (notes.isNotEmpty() && !hintSeen) {
                                item(key = "genius-hint") {
                                    Text(
                                        text = stringResource(R.string.lyrics_meaning_hint),
                                        color = OrpheusColors.TextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.revealIn(reveal, 0.35f, 22f),
                                    )
                                }
                            }
                            if (!curLyrics.synced) {
                                item(key = "unsynced-note") {
                                    Text(
                                        text = stringResource(R.string.lyrics_fullscreen_unsynced),
                                        color = OrpheusColors.TextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.revealIn(reveal, 0.35f, 22f),
                                    )
                                }
                            }
                            itemsIndexed(curLyrics.lines, key = { i, _ -> i }) { i, line ->
                                LyricLineText(
                                    line = line,
                                    state = lineState(curLyrics, i, curActive),
                                    palette = palette,
                                    baseFontSize = baseFontSize,
                                    position = position,
                                    translation = if (state.showTranslation) state.translations?.getOrNull(i) else null,
                                    romanization = if (romanizing) line.romanization?.trim()?.takeIf { it.isNotEmpty() && !it.equals(line.text.trim(), ignoreCase = true) } else null,
                                    duet = duet,
                                    onTap = if (selecting) ({ _ ->
                                        if (!vm.pick(i)) {
                                            android.widget.Toast.makeText(
                                                context,
                                                context.getString(R.string.lyrics_select_max, LyricsViewModel.MAX_SHARED_LINES),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }) else if (curLyrics.synced) ({
                                        autoFollow = true
                                        jumpTo(it)
                                    }) else null,
                                    annotated = i in notes,
                                    onHold = if (selecting) null else notes[i]?.let { n ->
                                        {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            noteOpen = n
                                            if (!hintSeen) {
                                                hintSeen = true
                                                hintPrefs.edit().putBoolean("genius_hold_hint_seen", true).apply()
                                            }
                                        }
                                    } ?: {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        vm.startSelecting(i)
                                    },
                                    selected = picked?.let { i in it } == true,
                                    modifier = Modifier.revealIn(reveal, 0.35f + 0.045f * (i - staggerBase).coerceIn(0, 8), 22f),
                                )
                            }
                            item(key = "provider-footer") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.padding(top = 8.dp, bottom = 12.dp).revealIn(reveal, 0.71f, 22f),
                                ) {
                                    curLyrics.provider?.let { p ->
                                        Text(
                                            text = stringResource(R.string.lyrics_credential_note, p),
                                            color = OrpheusColors.TextMuted,
                                            fontSize = 11.5.sp,
                                            modifier = Modifier.clickable { sourcesOpen = true },
                                        )
                                    }
                                    if (state.showTranslation) {
                                        val trProv = state.translationProvider?.takeIf { it.isNotBlank() }
                                            ?: curLyrics.provider
                                        trProv?.let { prov ->
                                            val label = when {
                                                state.translationBySource -> stringResource(R.string.lyrics_translated_by, prov)
                                                state.translationTier == LyricTranslate.TranslationTier.HUMAN ->
                                                    stringResource(R.string.lyrics_translation_provider_human, prov)
                                                state.translationTier == LyricTranslate.TranslationTier.AI ->
                                                    stringResource(R.string.lyrics_translation_provider_ai, prov)
                                                else -> stringResource(R.string.lyrics_translated_by, prov)
                                            }
                                            Text(
                                                text = "· $label",
                                                color = OrpheusColors.TextMuted,
                                                fontSize = 11.5.sp,
                                            )
                                        }
                                    }
                                    if (!meaning?.about.isNullOrBlank()) {
                                        Text(
                                            text = "· Genius",
                                            color = OrpheusColors.AccentCoral.copy(alpha = 0.85f),
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.clickable { meaningOpen = true },
                                        )
                                    }
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = curLyrics.synced && !autoFollow && curActive >= 0 && !selecting,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(150)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0xEB181B28))
                                    .border(
                                        width = 1.dp,
                                        color = OrpheusColors.AccentCoral.copy(alpha = 0.65f),
                                        shape = RoundedCornerShape(50),
                                    )
                                    .clickable {
                                        Haptics.click()
                                        autoFollow = true
                                    }
                                    .padding(horizontal = 18.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.lyrics_back_to_current),
                                    color = OrpheusColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── Bottom Dock: Selection Bar OR Compact Playback Panel (#131620, r=22) ──
        if (selecting && lyrics != null) {
            val activeTranslations = if (loadedState?.showTranslation == true) loadedState.translations else null
            LyricsSelectionBar(
                canShare = picked != null,
                onCancel = { vm.stopSelecting() },
                onShareText = {
                    picked?.let {
                        shareLyricLines(context, lyrics, it, title, artist, activeTranslations)
                        vm.stopSelecting()
                    }
                },
                onShareCard = {
                    picked?.let { range ->
                        shareScope.launch {
                            shareLyricCard(context, lyrics, range, title, artist, coverUri, accentColor, activeTranslations)
                        }
                        vm.stopSelecting()
                    }
                },
            )
        } else {
            OrpheusLyricsBottomDock(
                playing = playing,
                position = position,
                onPrevious = { SongPlayer.previous() },
                onPlayPause = { if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play() },
                onNext = { SongPlayer.swipeNext() },
                modifier = Modifier.revealIn(reveal, 0.5f, 16f, span = 0.5f),
            )
        }
    }
}

@Composable
private fun OrpheusLyricsBottomDock(
    playing: Boolean,
    position: () -> Long,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val durationMs = SongPlayer.getDuration().coerceAtLeast(0L)
    val trackKey = SongPlayer.nowPlaying.value.uri
    val frame = rememberFrameClock(playing && !SongPlayer.isBuffering, fps = 60, allowHighFps = true)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 6.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xCC131620))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        com.music.spotui.ui.components.OrpheusScaleScrubber(
            fraction = {
                frame.value
                if (dragging) dragValue
                else if (durationMs > 0) (position().toFloat() / durationMs).coerceIn(0f, 1f) else 0f
            },
            durationMs = { durationMs },
            bufferedFraction = {
                if (com.music.spotui.di.LocalPlayer.active.value) com.music.spotui.di.LocalPlayer.bufferedFraction()
                else null
            },
            trackKey = trackKey,
            onDrag = {
                dragging = true
                dragValue = it
            },
            onRelease = {
                val target = com.music.spotui.data.preferences.ScaleScrubberGeometry.seekTargetMs(dragValue, durationMs)
                if (durationMs > 0) SongPlayer.seekTo(target)
                dragging = false
            },
            onCancel = {
                dragging = false
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(4.dp))

        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            val posSec by remember(durationMs, dragging, dragValue) {
                derivedStateOf {
                    if (dragging) ((dragValue * durationMs).toLong() / 1000L)
                    else (position() / 1000L)
                }
            }
            Text(formatLyricsTime(posSec * 1000L), color = OrpheusColors.TextSecondary, fontSize = 10.5.sp)
            Text(formatLyricsTime(durationMs), color = OrpheusColors.TextSecondary, fontSize = 10.5.sp)
        }

        Spacer(Modifier.height(10.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .pressable(0.90f, onClick = onPrevious),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_player_back),
                    contentDescription = stringResource(R.string.np_content_desc_prev),
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(OrpheusColors.TextPrimary)
                    .pressable(0.94f, onClick = onPlayPause),
            ) {
                PlayPauseIcon(
                    playing = playing,
                    contentDescription = if (playing) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                    tint = OrpheusColors.Background,
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .pressable(0.90f, onClick = onNext),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_player_skip),
                    contentDescription = stringResource(R.string.np_content_desc_next),
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun LyricsSelectionBar(
    canShare: Boolean,
    onCancel: () -> Unit,
    onShareText: () -> Unit,
    onShareCard: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp, bottom = 14.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(OrpheusColors.Surface)
            .border(1.dp, Color(0xFF242B40), RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(R.string.lyrics_select_hint),
            color = OrpheusColors.TextSecondary,
            fontSize = 12.5.sp,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .border(1.dp, OrpheusColors.SwitcherBorder, RoundedCornerShape(12.dp))
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(stringResource(R.string.cancel), color = OrpheusColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .graphicsLayer { alpha = if (canShare) 1f else 0.4f }
                    .clip(RoundedCornerShape(12.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .clickable(enabled = canShare, onClick = onShareText)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(stringResource(R.string.lyrics_share_text), color = OrpheusColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .graphicsLayer { alpha = if (canShare) 1f else 0.4f }
                    .clip(RoundedCornerShape(12.dp))
                    .background(OrpheusColors.AccentCoral)
                    .clickable(enabled = canShare, onClick = onShareCard)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(stringResource(R.string.lyrics_share_card), color = OrpheusColors.Background, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun formatLyricsTime(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1000L
    return "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}

private val CARD_LINES_HEIGHT = 296.dp

@Composable
fun InlineLyrics(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onExpand: () -> Unit,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val state = rememberLyricsState(vm, title, artist)
    val s = state as? LyricsViewModel.State.Loaded ?: return
    val l = s.lyrics
    val palette = cardPaletteFor(l, accentColor)
    val position = rememberPosition(Graph.currentSongState.playingState.value)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val listState = rememberLazyListState()
    LaunchedEffect(active, l) {
        if (l.synced && active >= 0) listState.animateScrollToItem((active - 1).coerceAtLeast(0))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp, 16.dp, 40.dp)
            .onGloballyPositioned { LyricsCardAnchor.coords = it }
            .clip(RoundedCornerShape(12.dp))
            .background(palette.background)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onExpand() }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(if (l.uncapped) R.string.lyrics_card_title else R.string.lyrics_card_title_preview),
                color = palette.highlight,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            CardIconButton(stringResource(R.string.lyrics_share), { Icon(painterResource(R.drawable.ic_share), null, tint = palette.highlight, modifier = Modifier.size(16.dp)) }) {
                shareLyrics(context, title, artist, l.lines.getOrNull(active)?.text)
            }
            Spacer(Modifier.width(8.dp))
            CardIconButton(stringResource(R.string.lyrics_fullscreen), { Icon(Icons.Default.OpenInFull, null, tint = palette.highlight, modifier = Modifier.size(16.dp)) }, onExpand)
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            state = listState,
            userScrollEnabled = false,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().height(CARD_LINES_HEIGHT),
        ) {
            itemsIndexed(l.lines, key = { i, _ -> i }) { i, line ->
                LyricLineText(
                    line = line,
                    state = lineState(l, i, active),
                    palette = palette,
                    baseFontSize = 19.sp,
                    position = position,
                    translation = null,
                    onTap = null,
                    duet = l.hasDuet,
                    showActiveCoralBar = false,
                )
            }
        }
        if (!l.uncapped) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.highlight)
                    .clickable { onExpand() }
                    .padding(16.dp, 8.dp),
            ) {
                Text(stringResource(R.string.lyrics_card_show_lyrics_button), color = palette.background, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CardIconButton(description: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.25f))
            .clickable(onClick = onClick),
    ) { icon() }
}

private object LyricsCardAnchor { var coords: LayoutCoordinates? = null }

private class LyricsWindow(private val rect: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}

private val CARD_CORNER = 12.dp

@Composable
fun LyricsOverlay(
    visible: Boolean,
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
    coverUri: String = "",
) {
    val progress = remember { Animatable(0f) }
    var mounted by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf<Rect?>(null) }
    val host = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val reduce = rememberReduceMotion()

    fun cardRect(): Rect? {
        val h = host[0]?.takeIf { it.isAttached } ?: return null
        val card = LyricsCardAnchor.coords?.takeIf { it.isAttached } ?: return null
        val r = h.localBoundingBoxOf(card, clipBounds = false)
        val screen = Rect(0f, 0f, h.size.width.toFloat(), h.size.height.toFloat())
        val seen = r.intersect(screen)
        return if (r.height > 0f && seen.height >= r.height * 0.4f && seen.width > 0f) r else null
    }

    LaunchedEffect(visible) {
        if (visible) {
            from = cardRect()
            mounted = true
            val spec = if (from != null) tween<Float>(560, easing = FastOutSlowInEasing) else tween(250, easing = EaseOut)
            if (reduce) progress.snapTo(1f) else progress.animateTo(1f, spec)
        } else if (mounted) {
            if (from != null) cardRect()?.let { from = it }
            val spec = if (from != null) tween<Float>(470, easing = FastOutSlowInEasing) else tween(200, easing = EaseOut)
            if (reduce) progress.snapTo(0f) else progress.animateTo(0f, spec)
            mounted = false
        }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { host[0] = it }) {
        if (!mounted) return@Box
        val window = from
        val cornerPx = with(LocalDensity.current) { CARD_CORNER.toPx() }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = progress.value
                if (window == null) {
                    translationY = (1f - p) * size.height
                } else {
                    shape = LyricsWindow(
                        Rect(
                            window.left * (1f - p),
                            window.top * (1f - p),
                            window.right + (size.width - window.right) * p,
                            window.bottom + (size.height - window.bottom) * p,
                        ),
                        cornerPx * (1f - p),
                    )
                    clip = true
                }
            },
        ) {
            LyricsScreen(
                title = title,
                artist = artist,
                album = album,
                accentColor = accentColor,
                onClose = onClose,
                coverUri = coverUri,
                reveal = if (window == null) null else ({ progress.value }),
            )
        }
    }
}

@Composable
internal fun rememberPipLyricLines(title: String, artist: String): Pair<String?, String?> {
    val state = rememberLyricsState(viewModel(), title, artist)
    val l = (state as? LyricsViewModel.State.Loaded)?.lyrics?.takeIf { it.synced } ?: return null to null
    val position = rememberPosition(Graph.currentSongState.playingState.value)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val now = l.lines.getOrNull(active)?.text?.takeIf { it.isNotBlank() }
    val next = l.lines.drop(active + 1).firstOrNull { it.text.isNotBlank() }?.text
    return now to next
}
