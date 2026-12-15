package com.music.spotui.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.ai.AiDjSessionManager
import com.music.spotui.ai.AiDjSessionState
import com.music.spotui.ai.DjIntentMode
import com.music.spotui.ai.TasteMemoryStore
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.spotifyImageUrl
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.theme.AppSans
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// -----------------------------------------------------------------------------
// Design Tokens (exact match to docs/orpheus-plan/dj-variants.html Variant C + B)
// -----------------------------------------------------------------------------

private object AiDjTokens {
    val CanvasBg = Color(0xFF0B0A10)
    val RadialGlowTop = Color(0xFF422131)
    val InkPrimary = Color(0xFFF9F7FE)
    val InkMuted = Color(0xFFBCB6C7)
    val AccentPink = Color(0xFFFF8296)
    val FocusCoral = Color(0xFFFF657E)
    val StatusBannerInk = Color(0xFFFFC1BF)
    val PlaySurface = Color(0xFFFFE5D4)
    val PlayInk = Color(0xFF200B16)
    val SkipSurface = Color(0x16FFFFFF)
    val InputSurface = Color(0xFF1E1C25)
    val InputBorderUnfocused = Color(0x0FFFFFFF)
    val SendEnabled = Color(0xFFFF90A4)
    val SendDisabled = Color(0xFFA59BA9)
    val Hairline = Color(0x16FFFFFF)
    val IdeaDivider = Color(0x10FFFFFF)
    val CoverBacking = Color(0xFF14121B)
    val CoverBorder = Color(0x33FFFFFF)
    val VariantBStops = listOf(
        Color(0xFF966077),
        Color(0xFFFFB27B),
        Color(0xFFFF788D),
        Color(0xFFA17CC8),
    )
    val VariantBTick = Color(0xFFFFDAC7)
    val VariantBNeedle = Color(0xFFFFF0D6)
}

// -----------------------------------------------------------------------------
// Hoisted UI State & Models (1:1 aligned with dj-engine Wave 2 contract)
// -----------------------------------------------------------------------------

enum class AiDjCharacterMode(
    val id: Int,
    val label: String,
    val subtitle: String,
) {
    FAMILIAR(0, "Знакомое", "Больше любимых"),
    BALANCE(1, "Баланс", "Знакомое и новое"),
    DISCOVERY(2, "Открытия", "Больше открытий"),
    POPULAR(3, "Популярное", "Хиты в вашем вкусе"),
}

enum class AiDjVisualMode {
    WAVEFORM_FALLBACK,
    STATIC_DECK,
    ORBITAL_DECK,
}

data class AiDjCoverItem(
    val key: String,
    val title: String,
    val artist: String,
    val coverUri: String,
    val reason: String = "",
)

data class AiDjIdeaItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val queryPrompt: String,
    val coverUri: String = "",
    val isDiscovery: Boolean = false,
)

data class AiDjListenSample(
    val albumKey: String,
    val title: String,
    val artist: String,
    val coverUri: String,
    val playedMs: Long,
    val atMs: Long,
)

data class AiDjUiState(
    val active: Boolean = false,
    val isPlaying: Boolean = false,
    val loading: Boolean = false,
    val shifting: Boolean = false,
    val characterMode: AiDjCharacterMode = AiDjCharacterMode.BALANCE,
    val covers: List<AiDjCoverItem> = emptyList(),
    val ideas: List<AiDjIdeaItem> = emptyList(),
    val currentTrackTitle: String = "",
    val currentTrackArtist: String = "",
    val prompt: String = "",
    val isStrictQuery: Boolean = false,
    val isFullOrderOst: Boolean = false,
    val statusNotice: String? = null,
    val errorMessage: String? = null,
    val initialInput: String = "",
) {
    val hasTrack: Boolean get() = active && currentTrackTitle.isNotBlank()
}

data class AiDjUiActions(
    val onPlayPause: () -> Unit = {},
    val onSkip: () -> Unit = {},
    val onSelectMode: (AiDjCharacterMode) -> Unit = {},
    val onSubmitPrompt: (String) -> Unit = {},
    val onSelectIdea: (AiDjIdeaItem) -> Unit = {},
    val onRefreshIdeas: () -> Unit = {},
    val onSwitchToPersonalFlow: () -> Unit = {},
    val onOpenPlayer: () -> Unit = {},
    val onReset: () -> Unit = {},
)

// -----------------------------------------------------------------------------
// Pure Orbital Math & Occluded Texture-Swap Controller
// -----------------------------------------------------------------------------

data class AiDjSleeveFrame(
    val sleeveIndex: Int,
    val slot: Int,
    val coverIndex: Int,
    val visible: Boolean,
    val xFraction: Double,
    val yDp: Double,
    val rotationDeg: Double,
    val scale: Double,
    val zIndex: Int,
    val brightness: Double,
    val alpha: Float,
    val isOccludedForSwap: Boolean,
)

object AiDjOrbitMath {
    const val IDLE_PERIOD_MS = 9000.0
    const val PLAYING_PERIOD_MS = 6500.0
    const val STEP_SECONDS = 3.0
    const val SWAP_PROGRESS_THRESHOLD = 0.25
    private const val OCCLUSION_WINDOW_END = 0.32

    fun evaluate(
        phaseRad: Double,
        coverCount: Int,
        still: Boolean,
    ): List<AiDjSleeveFrame> {
        if (coverCount <= 0) return emptyList()
        val effectiveStill = still || coverCount < 3
        val step = phaseRad * 3.0 / (2.0 * PI)
        val n = floor(step).toInt()
        val f = step - n
        val u = ((f - 0.38) / 0.58).coerceIn(0.0, 1.0)
        val p = if (effectiveStill) 0.0 else u * u * (3.0 - 2.0 * u)
        val roundedP = (p * 1_000_000.0).roundToInt() / 1_000_000.0

        val staticMap = intArrayOf(2, 1, 0)
        return List(3) { j ->
            val turn = if (effectiveStill) j - 2 else j - 2 + n
            val slot = Math.floorMod(turn + 1, 3) - 1
            val rawCoverIndex = if (effectiveStill) {
                staticMap[j]
            } else {
                val swapOffset = if (slot == 1 && p >= SWAP_PROGRESS_THRESHOLD - 1e-12) 3 else 0
                Math.floorMod(n - slot + swapOffset, coverCount)
            }
            val visible = rawCoverIndex in 0 until coverCount
            val a = (slot + roundedP) * 2.0 * PI / 3.0
            val side = sin(a)
            val depth = cos(a)
            val xFraction = 0.48 * side
            val rotationDeg = 15.0 * side
            val scale = 0.87 + 0.13 * depth
            val yDp = 4.3 - 7.3 * depth
            val zIndex = 1000 + (900.0 * depth).roundToInt()
            val brightness = (scale * 0.78 + 0.22).coerceIn(0.0, 1.0)
            val occluded = !effectiveStill && slot == 1 && p >= SWAP_PROGRESS_THRESHOLD - 1e-12 && p <= OCCLUSION_WINDOW_END

            AiDjSleeveFrame(
                sleeveIndex = j,
                slot = slot,
                coverIndex = if (visible) rawCoverIndex else -1,
                visible = visible,
                xFraction = xFraction,
                yDp = yDp,
                rotationDeg = rotationDeg,
                scale = scale,
                zIndex = zIndex,
                brightness = brightness,
                alpha = 1f,
                isOccludedForSwap = occluded,
            )
        }
    }
}

/**
 * Guarantees a sleeve NEVER swaps its displayed artwork mid-gap from an async image callback.
 * During orbital rotation, a new cover key is adopted ONLY while occluded behind the front cover
 * AND its bitmap is already decoded in memory; otherwise the previous displayed key is held.
 */
class AiDjSleeveTextureController {
    private val displayedKeys = arrayOfNulls<String>(3)

    fun resolveDisplayedKey(
        sleeveIndex: Int,
        targetKey: String,
        isTargetLoaded: Boolean,
        isOccluded: Boolean,
        stillMode: Boolean,
    ): String {
        if (sleeveIndex !in displayedKeys.indices) return targetKey
        val current = displayedKeys[sleeveIndex]
        if (current == null || stillMode) {
            displayedKeys[sleeveIndex] = targetKey
            return targetKey
        }
        if (current == targetKey) return current
        if (isOccluded && isTargetLoaded) {
            displayedKeys[sleeveIndex] = targetKey
            return targetKey
        }
        return current
    }

    fun reset() {
        displayedKeys.fill(null)
    }
}

object AiDjVariantBMath {
    const val BAR_COUNT = 100
    const val LOGICAL_WIDTH = 400f
    const val LOGICAL_HEIGHT = 136f

    fun modeForDragPosition(xPx: Float, widthPx: Float): AiDjCharacterMode {
        if (widthPx <= 0f) return AiDjCharacterMode.BALANCE
        val idx = floor((xPx / widthPx) * 4f).toInt().coerceIn(0, 3)
        return AiDjCharacterMode.entries[idx]
    }

    fun barHeight(xLogical: Float, phaseRad: Float): Float {
        val primary = 14f + 44f * sin(xLogical * 0.021f + 1f + phaseRad).pow(2) +
            13f * cos(xLogical * 0.067f + phaseRad * 3f)
        val modulation = 0.36f + 0.64f * abs(sin(xLogical * 3.7f + phaseRad * 4f))
        return (primary * modulation + 9f).coerceIn(6f, 84f)
    }

    fun barAlpha(xLogical: Float, mode: AiDjCharacterMode): Float {
        val center = 50f + 100f * mode.id
        return (0.4f + 0.6f * exp(-abs(center - xLogical) / 65f)).coerceIn(0.25f, 1f)
    }
}

fun shouldAnimateAiDjVisual(
    hasTrack: Boolean,
    isPlaying: Boolean,
    isVisible: Boolean,
    reduceMotion: Boolean,
): Boolean {
    if (!isVisible || reduceMotion) return false
    return !hasTrack || isPlaying
}

// -----------------------------------------------------------------------------
// Cover & Idea Selection Helpers
// -----------------------------------------------------------------------------

object AiDjDeckBuilder {
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L

    fun visualMode(covers: List<AiDjCoverItem>, hasTrack: Boolean = false): AiDjVisualMode = when {
        covers.isEmpty() -> AiDjVisualMode.WAVEFORM_FALLBACK
        hasTrack || covers.size < 3 -> AiDjVisualMode.STATIC_DECK
        else -> AiDjVisualMode.ORBITAL_DECK
    }

    fun normalizeAlbumKey(album: String, artist: String, fallbackKey: String): String {
        val cleanAlbum = album.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val cleanArtist = artist.substringBefore(",").trim().lowercase(Locale.ROOT)
        return if (cleanAlbum.isNotBlank()) "$cleanAlbum|$cleanArtist" else fallbackKey.trim().lowercase(Locale.ROOT)
    }

    fun buildActiveCovers(
        currentTrack: DualTrackItem?,
        upcomingTracks: List<DualTrackItem>,
    ): List<AiDjCoverItem> {
        if (currentTrack == null) return emptyList()
        val seen = LinkedHashMap<String, AiDjCoverItem>()
        val ordered = listOf(currentTrack) + upcomingTracks
        for (track in ordered) {
            if (seen.size >= 3) break
            val key = normalizeAlbumKey(track.album, track.artist, track.uri.ifBlank { track.id })
            if (key in seen) continue
            seen[key] = AiDjCoverItem(
                key = key,
                title = track.album.ifBlank { track.title },
                artist = track.artist,
                coverUri = track.coverUri,
            )
        }
        return seen.values.toList()
    }

    fun buildDailyPreviewCovers(
        listens: List<AiDjListenSample>,
        liked: List<AiDjCoverItem>,
        hiddenKeys: Set<String>,
        profileId: String,
        localDate: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<AiDjCoverItem> {
        val cutoff = nowMs - SEVEN_DAYS_MS
        val totals = LinkedHashMap<String, Long>()
        val sampleByKey = LinkedHashMap<String, AiDjCoverItem>()
        for (ev in listens) {
            if (ev.atMs < cutoff || ev.playedMs <= 0L) continue
            if (ev.albumKey in hiddenKeys || ev.coverUri.isBlank()) continue
            totals[ev.albumKey] = (totals[ev.albumKey] ?: 0L) + ev.playedMs
            sampleByKey.putIfAbsent(
                ev.albumKey,
                AiDjCoverItem(
                    key = ev.albumKey,
                    title = ev.title,
                    artist = ev.artist,
                    coverUri = ev.coverUri,
                ),
            )
        }

        val recentSorted = totals.entries
            .sortedByDescending { it.value }
            .mapNotNull { (key, ms) ->
                val mins = (ms / 60_000L).coerceAtLeast(1L)
                sampleByKey[key]?.copy(reason = "$mins мин за неделю")
            }

        val topSix = recentSorted.take(6)
        val topSixKeys = topSix.mapTo(HashSet()) { it.key }

        val seedBase = ("$profileId|$localDate").fold(1L) { acc, ch ->
            ((acc * 131L + ch.code) % 2_147_483_647L).coerceAtLeast(1L)
        }
        var state = seedBase
        fun nextRand(): Double {
            state = (state * 16807L) % 2_147_483_647L
            return state.toDouble() / 2_147_483_647.0
        }

        val likedUnique = LinkedHashMap<String, AiDjCoverItem>()
        for (item in liked) {
            if (item.key in hiddenKeys || item.key in topSixKeys || item.coverUri.isBlank()) continue
            likedUnique.putIfAbsent(item.key, item.copy(reason = item.reason.ifBlank { "Из любимых" }))
        }
        val extraFromLikes = likedUnique.values
            .map { it to nextRand() }
            .sortedBy { it.second }
            .map { it.first }

        val result = LinkedHashMap<String, AiDjCoverItem>()
        for (item in topSix) result.putIfAbsent(item.key, item)
        for (item in extraFromLikes) {
            if (result.size >= 9) break
            result.putIfAbsent(item.key, item)
        }
        for (item in recentSorted.drop(6)) {
            if (result.size >= 9) break
            result.putIfAbsent(item.key, item)
        }
        return result.values.toList()
    }
}

internal fun buildStatusBannerText(state: AiDjUiState): String? {
    if (!state.errorMessage.isNullOrBlank()) return state.errorMessage
    val notice = state.statusNotice?.takeIf { it.isNotBlank() }
    if (!state.hasTrack) return notice
    val base = buildString {
        if (notice != null) {
            append(notice)
            append(" · ")
        }
        append(state.currentTrackTitle)
        if (state.currentTrackArtist.isNotBlank()) {
            append(" — ")
            append(state.currentTrackArtist)
        }
        if (state.isStrictQuery) {
            append(if (state.isFullOrderOst) " · По порядку" else " · Лучшее из OST")
        }
    }
    return base.ifBlank { null }
}

private fun buildLocalDailyIdeas(
    topArtists: List<String>,
    coverPool: List<AiDjCoverItem>,
    rotationStep: Int,
): List<AiDjIdeaItem> {
    val hourSlot = LocalTime.now().hour / 8 // 0 = morning/night, 1 = day, 2 = evening
    val baseIdx = (LocalDate.now().dayOfMonth + hourSlot + rotationStep)

    val tastePool = if (topArtists.isNotEmpty()) {
        topArtists.take(3).mapIndexed { i, artist ->
            val cover = coverPool.firstOrNull { it.artist.contains(artist, ignoreCase = true) }?.coverUri.orEmpty()
            AiDjIdeaItem(
                id = "taste-$i-$artist",
                title = "В духе $artist",
                subtitle = "Опирается на ваши прослушивания",
                queryPrompt = "Поток в духе $artist",
                coverUri = cover,
                isDiscovery = false,
            )
        }
    } else {
        listOf(
            AiDjIdeaItem(
                id = "general-a-0",
                title = "Спокойная электроника",
                subtitle = "Для фокуса и вечера",
                queryPrompt = "Спокойная электроника и эмбиент",
                isDiscovery = false,
            ),
            AiDjIdeaItem(
                id = "general-a-1",
                title = "Ночной синтвейв",
                subtitle = "Плавный ритм без резких переходов",
                queryPrompt = "Ночной синтвейв",
                isDiscovery = false,
            ),
            AiDjIdeaItem(
                id = "general-a-2",
                title = "Кино и игровые саундтреки",
                subtitle = "Выразительные темы без лишнего шума",
                queryPrompt = "Лучшие игровые и кино-саундтреки",
                isDiscovery = false,
            ),
        )
    }

    val discoveryPool = listOf(
        AiDjIdeaItem(
            id = "disc-0",
            title = "Инструментальный трип-хоп",
            subtitle = "Попробуйте новое",
            queryPrompt = "Инструментальный трип-хоп и даунтемпо",
            coverUri = coverPool.getOrNull(1)?.coverUri.orEmpty(),
            isDiscovery = true,
        ),
        AiDjIdeaItem(
            id = "disc-1",
            title = "Французская электроника",
            subtitle = "Попробуйте новое",
            queryPrompt = "Французская электроника и хаус",
            coverUri = coverPool.getOrNull(2)?.coverUri.orEmpty(),
            isDiscovery = true,
        ),
        AiDjIdeaItem(
            id = "disc-2",
            title = "Японский джаз-фьюжн",
            subtitle = "Свежее направление",
            queryPrompt = "Японский джаз-фьюжн и сити-поп",
            coverUri = coverPool.getOrNull(3)?.coverUri.orEmpty(),
            isDiscovery = true,
        ),
    )

    val first = tastePool[Math.floorMod(baseIdx, tastePool.size)]
    val second = discoveryPool[Math.floorMod(baseIdx, discoveryPool.size)]
    return listOf(first, second)
}

// -----------------------------------------------------------------------------
// Screen Entry Point (wires AiDjSessionManager without auto-starting playback)
// -----------------------------------------------------------------------------

@Composable
fun AiDjScreen(
    navController: NavController,
    initialPrompt: String = "",
) {
    val scope = rememberCoroutineScope()
    val session by AiDjSessionManager.state.collectAsStateWithLifecycle()
    val globalPlaying = Graph.currentSongState.playingState.value
    val reduceMotion = rememberReduceMotion()
    val playerOpen = PlayerSheet.open.value

    var isResumed by remember { mutableStateOf(true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var characterMode by remember { mutableStateOf(AiDjCharacterMode.BALANCE) }
    var ideaRotation by remember { mutableIntStateOf(0) }
    var localError by remember { mutableStateOf<String?>(null) }
    var previewCovers by remember { mutableStateOf<List<AiDjCoverItem>>(emptyList()) }
    var topArtists by remember { mutableStateOf<List<String>>(emptyList()) }

    val profileId = ProfileCache.id.orEmpty().ifBlank { "default" }
    val todayKey = remember { LocalDate.now().toString() }

    LaunchedEffect(profileId, todayKey) {
        val (covers, artists) = withContext(Dispatchers.IO) {
            val hiddenKeys = HiddenSongs.songs.mapTo(HashSet()) { it.id }
            val listens = runCatching { ListenHistory.all() }.getOrDefault(emptyList())
            val samples = listens.map { l ->
                val albumKey = AiDjDeckBuilder.normalizeAlbumKey(l.album, l.artist, l.key)
                AiDjListenSample(
                    albumKey = albumKey,
                    title = l.album.ifBlank { l.title },
                    artist = l.artist,
                    coverUri = l.cover,
                    playedMs = l.playedMs,
                    atMs = l.atMs,
                )
            }
            val builtCovers = AiDjDeckBuilder.buildDailyPreviewCovers(
                listens = samples,
                liked = emptyList(),
                hiddenKeys = hiddenKeys,
                profileId = profileId,
                localDate = todayKey,
            )
            val artistWeights = LinkedHashMap<String, Long>()
            for (l in listens) {
                val primaryArtist = l.artist.substringBefore(",").trim()
                if (primaryArtist.isNotBlank()) {
                    artistWeights[primaryArtist] = (artistWeights[primaryArtist] ?: 0L) + l.playedMs
                }
            }
            val tasteTop = runCatching {
                TasteMemoryStore.get().computeIslands().flatMap { it.topArtists }
            }.getOrDefault(emptyList())
            val rankedArtists = (tasteTop + artistWeights.entries.sortedByDescending { it.value }.map { it.key })
                .distinct()
                .take(5)
            builtCovers to rankedArtists
        }
        previewCovers = covers
        topArtists = artists
    }

    val isLiveAiDj = session.active && !session.isStaticMix
    val displayedCovers = remember(isLiveAiDj, session.currentTrack, session.upcomingEntries, previewCovers) {
        if (isLiveAiDj && session.currentTrack != null) {
            AiDjDeckBuilder.buildActiveCovers(
                currentTrack = session.currentTrack,
                upcomingTracks = session.upcomingEntries.map { it.track },
            )
        } else {
            previewCovers
        }
    }
    val ideas = remember(topArtists, previewCovers, ideaRotation) {
        buildLocalDailyIdeas(topArtists = topArtists, coverPool = previewCovers, rotationStep = ideaRotation)
    }

    val isStrict = isLiveAiDj && (
        session.prompt.isNotBlank() ||
            session.lastDirective?.intentMode == DjIntentMode.FRANCHISE_OST
        )
    val isFullOst = isStrict && Regex("целиком|по порядку|весь|полный", RegexOption.IGNORE_CASE)
        .containsMatchIn(session.prompt)

    val uiState = AiDjUiState(
        active = isLiveAiDj,
        isPlaying = isLiveAiDj && globalPlaying,
        loading = session.loading,
        shifting = session.shifting,
        characterMode = characterMode,
        covers = displayedCovers,
        ideas = ideas,
        currentTrackTitle = if (isLiveAiDj) session.currentTrack?.title.orEmpty() else "",
        currentTrackArtist = if (isLiveAiDj) session.currentTrack?.artist.orEmpty() else "",
        prompt = if (isLiveAiDj) session.prompt else "",
        isStrictQuery = isStrict,
        isFullOrderOst = isFullOst,
        statusNotice = null,
        errorMessage = localError ?: session.lastError,
        initialInput = initialPrompt,
    )

    val actions = remember(isLiveAiDj, globalPlaying, navController) {
        AiDjUiActions(
            onPlayPause = {
                localError = null
                if (!isLiveAiDj) {
                    scope.launch {
                        val res = AiDjSessionManager.startOpenFlowSession()
                        if (res.isFailure) {
                            localError = res.exceptionOrNull()?.message ?: "Не удалось запустить поток"
                        }
                    }
                } else if (globalPlaying) {
                    SongPlayer.pause(by = "ai-dj-ui")
                } else {
                    SongPlayer.play(by = "ai-dj-ui")
                }
            },
            onSkip = {
                localError = null
                AiDjSessionManager.playNext()
            },
            onSelectMode = { mode ->
                characterMode = mode
            },
            onSubmitPrompt = { prompt ->
                localError = null
                val clean = prompt.trim()
                if (clean.isNotEmpty()) {
                    scope.launch {
                        val res = if (isLiveAiDj) {
                            AiDjSessionManager.redirectSession(clean)
                        } else {
                            AiDjSessionManager.startPromptSession(clean)
                        }
                        if (res.isFailure) {
                            localError = res.exceptionOrNull()?.message ?: "Не удалось подобрать треки по запросу"
                        }
                    }
                }
            },
            onSelectIdea = { idea ->
                localError = null
                scope.launch {
                    val res = if (isLiveAiDj) {
                        AiDjSessionManager.redirectSession(idea.queryPrompt)
                    } else {
                        AiDjSessionManager.startPromptSession(idea.queryPrompt)
                    }
                    if (res.isFailure) {
                        localError = res.exceptionOrNull()?.message ?: "Не удалось запустить идею"
                    }
                }
            },
            onRefreshIdeas = {
                ideaRotation += 1
            },
            onSwitchToPersonalFlow = {
                localError = null
                scope.launch {
                    val res = if (isLiveAiDj) {
                        AiDjSessionManager.redirectSession("")
                    } else {
                        AiDjSessionManager.startOpenFlowSession()
                    }
                    if (res.isFailure) {
                        localError = res.exceptionOrNull()?.message ?: "Не удалось включить личный поток"
                    }
                }
            },
            onOpenPlayer = {
                PlayerSheet.show()
            },
            onReset = {
                localError = null
                characterMode = AiDjCharacterMode.BALANCE
                ideaRotation = 0
                if (isLiveAiDj) {
                    SongPlayer.pause(by = "ai-dj-reset")
                    AiDjSessionManager.deactivate()
                }
            },
        )
    }

    AiDjScreenContent(
        state = uiState,
        actions = actions,
        isVisible = isResumed && !playerOpen,
        reduceMotion = reduceMotion,
        bottomInset = bottomBarsSpace(),
    )
}

// -----------------------------------------------------------------------------
// Hoisted Stateless Composable (tested directly in AiDjUiTest)
// -----------------------------------------------------------------------------

@Composable
fun AiDjScreenContent(
    state: AiDjUiState,
    actions: AiDjUiActions,
    modifier: Modifier = Modifier,
    isVisible: Boolean = true,
    reduceMotion: Boolean = rememberReduceMotion(),
    bottomInset: Dp = 0.dp,
) {
    var inputText by remember(state.initialInput) { mutableStateOf(state.initialInput) }
    var inputFocused by remember { mutableStateOf(false) }

    val visualMode = AiDjDeckBuilder.visualMode(state.covers, hasTrack = state.hasTrack)
    val shouldAnimate = shouldAnimateAiDjVisual(
        hasTrack = state.hasTrack,
        isPlaying = state.isPlaying,
        isVisible = isVisible,
        reduceMotion = reduceMotion,
    )
    var phaseRad by remember { mutableDoubleStateOf(0.0) }
    val cycleCoverCount = state.covers.size.coerceAtLeast(1)

    LaunchedEffect(shouldAnimate, state.isPlaying, cycleCoverCount, visualMode) {
        if (!shouldAnimate) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dtMs = ((frameNanos - lastNanos) / 1_000_000.0).coerceIn(0.0, 70.0)
                    val periodMs = if (state.isPlaying) AiDjOrbitMath.PLAYING_PERIOD_MS else AiDjOrbitMath.IDLE_PERIOD_MS
                    val wrap = if (visualMode == AiDjVisualMode.ORBITAL_DECK) {
                        2.0 * PI * cycleCoverCount
                    } else {
                        2.0 * PI
                    }
                    phaseRad = (phaseRad + dtMs * 2.0 * PI / periodMs) % wrap
                }
                lastNanos = frameNanos
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(AiDjTokens.CanvasBg)
                val cx = size.width * 0.5f
                val cy = size.height * 0.20f
                val radiusX = size.width * 0.75f
                val radiusY = size.height * 0.42f
                val scaleY = if (radiusX > 0f) (radiusY / radiusX).coerceIn(0.25f, 1.5f) else 0.56f
                scale(scaleX = 1f, scaleY = scaleY, pivot = Offset(cx, cy)) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(AiDjTokens.RadialGlowTop, Color.Transparent),
                            center = Offset(cx, cy),
                            radius = radiusX.coerceAtLeast(1f),
                        ),
                    )
                }
            }
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = bottomInset + 24.dp),
    ) {
        // 1. Header (64dp)
        AiDjHeader(
            showToPlayer = state.hasTrack,
            onOpenPlayer = actions.onOpenPlayer,
            onReset = {
                inputText = ""
                actions.onReset()
            },
        )

        // 2. Hero Visual Stage: Variant C 3-Cover Orbital Deck OR Variant B Empty-Profile Fallback
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(181.dp),
        ) {
            if (visualMode == AiDjVisualMode.WAVEFORM_FALLBACK) {
                AiDjVariantBWaveform(
                    selectedMode = state.characterMode,
                    phaseRad = phaseRad.toFloat(),
                    onSelectMode = actions.onSelectMode,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .testTag("ai_dj_waveform_fallback"),
                )
            } else {
                AiDjCoverDeck(
                    covers = state.covers,
                    phaseRad = phaseRad,
                    still = visualMode != AiDjVisualMode.ORBITAL_DECK,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("ai_dj_cover_deck"),
                )
            }
        }

        Spacer(Modifier.height(7.dp))

        // 3. Summary Row (Title + honest subtitle | Play/Pause 50dp + Skip 46dp)
        AiDjSummaryRow(
            state = state,
            onPlayPause = actions.onPlayPause,
            onSkip = actions.onSkip,
        )

        Spacer(Modifier.height(14.dp))

        // 4. 4 Character Mode Underline Tabs
        AiDjModeTabs(
            selectedMode = state.characterMode,
            onSelectMode = actions.onSelectMode,
        )

        Spacer(Modifier.height(18.dp))

        // 5. Status Banner + "Включить личный поток" when in strict mode
        val statusText = buildStatusBannerText(state)
        if (!statusText.isNullOrBlank()) {
            Text(
                text = statusText,
                color = AiDjTokens.StatusBannerInk,
                fontFamily = AppSans,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 18.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = if (state.hasTrack && state.isStrictQuery) 4.dp else 12.dp),
            )
        }

        if (state.hasTrack && state.isStrictQuery) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = actions.onSwitchToPersonalFlow)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Включить личный поток",
                        color = AiDjTokens.AccentPink,
                        fontFamily = AppSans,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // 6. Prompt Input Form
        AiDjPromptInput(
            value = inputText,
            focused = inputFocused,
            enabled = !state.loading,
            onValueChange = { if (it.length <= 120) inputText = it },
            onFocusChanged = { inputFocused = it },
            onSubmit = {
                val trimmed = inputText.trim()
                if (trimmed.isNotEmpty() && !state.loading) {
                    actions.onSubmitPrompt(trimmed)
                    inputText = ""
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        )

        // 7. Bottom "Идеи DJ" (exactly 2 personal ideas, refreshable)
        if (state.ideas.isNotEmpty()) {
            Spacer(Modifier.height(17.dp))
            AiDjIdeasSection(
                ideas = state.ideas.take(2),
                onSelectIdea = actions.onSelectIdea,
                onRefreshIdeas = actions.onRefreshIdeas,
            )
        }
    }
}

// -----------------------------------------------------------------------------
// Header, Summary, Tabs, Input & Ideas Composables
// -----------------------------------------------------------------------------

@Composable
private fun AiDjHeader(
    showToPlayer: Boolean,
    onOpenPlayer: () -> Unit,
    onReset: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 20.dp),
    ) {
        Text(
            text = "ИИ DJ",
            color = AiDjTokens.InkPrimary,
            fontFamily = AppSans,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.6).sp,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        if (showToPlayer) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minHeight = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onOpenPlayer)
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    text = "В плеер",
                    color = AiDjTokens.AccentPink,
                    fontFamily = AppSans,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.width(4.dp))
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onReset)
                .padding(horizontal = 6.dp),
        ) {
            Text(
                text = "Сначала",
                color = AiDjTokens.InkMuted,
                fontFamily = AppSans,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun AiDjSummaryRow(
    state: AiDjUiState,
    onPlayPause: () -> Unit,
    onSkip: () -> Unit,
) {
    val heading = if (state.hasTrack) "В эфире" else "Ваш поток"
    val subtitle = when {
        state.loading || state.shifting -> "Подбираем поток…"
        state.hasTrack -> if (state.isPlaying) "Сейчас играет" else "На паузе"
        else -> state.characterMode.subtitle
    }
    val playContentDescription = when {
        state.isPlaying -> "Пауза"
        state.hasTrack -> "Продолжить"
        else -> "Слушать"
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = heading,
                color = AiDjTokens.InkPrimary,
                fontFamily = AppSans,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                color = AiDjTokens.InkMuted,
                fontFamily = AppSans,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(AiDjTokens.PlaySurface)
                    .semantics {
                        contentDescription = playContentDescription
                        role = Role.Button
                    }
                    .clickable(enabled = !state.loading, onClick = onPlayPause),
            ) {
                if (state.loading) {
                    CircularProgressIndicator(
                        color = AiDjTokens.PlayInk,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    AiDjGlyph(
                        kind = if (state.isPlaying) AiDjGlyphKind.PAUSE else AiDjGlyphKind.PLAY,
                        color = AiDjTokens.PlayInk,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (state.hasTrack) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(AiDjTokens.SkipSurface)
                        .semantics {
                            contentDescription = "Дальше"
                            role = Role.Button
                        }
                        .clickable(enabled = !state.loading && !state.shifting, onClick = onSkip),
                ) {
                    AiDjGlyph(
                        kind = AiDjGlyphKind.NEXT,
                        color = AiDjTokens.InkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AiDjModeTabs(
    selectedMode: AiDjCharacterMode,
    onSelectMode: (AiDjCharacterMode) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    ) {
        val compact = maxWidth < 330.dp
        val labelSize = if (compact) 11.5.sp else 13.sp
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AiDjCharacterMode.entries.forEach { mode ->
                    val isSelected = mode == selectedMode
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics {
                                selected = isSelected
                                role = Role.Tab
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelectMode(mode) },
                            ),
                    ) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = mode.label,
                            color = if (isSelected) AiDjTokens.AccentPink else AiDjTokens.InkMuted,
                            fontFamily = AppSans,
                            fontSize = labelSize,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .width(36.dp)
                                .height(2.dp)
                                .background(if (isSelected) AiDjTokens.AccentPink else Color.Transparent),
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = AiDjTokens.Hairline)
        }
    }
}

@Composable
private fun AiDjPromptInput(
    value: String,
    focused: Boolean,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canSend = enabled && value.trim().isNotEmpty()
    val borderColor = if (focused) AiDjTokens.FocusCoral else AiDjTokens.InputBorderUnfocused

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(AiDjTokens.InputSurface)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 44.dp),
        ) {
            if (value.isEmpty()) {
                Text(
                    text = "Что включить?",
                    color = AiDjTokens.InkMuted,
                    fontFamily = AppSans,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(
                    color = AiDjTokens.InkPrimary,
                    fontFamily = AppSans,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(AiDjTokens.AccentPink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSubmit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onFocusChanged(it.isFocused) }
                    .semantics { contentDescription = "Запрос для DJ" },
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .semantics {
                    contentDescription = "Запустить запрос"
                    role = Role.Button
                }
                .clickable(enabled = canSend, onClick = onSubmit),
        ) {
            AiDjGlyph(
                kind = AiDjGlyphKind.SEND,
                color = if (canSend) AiDjTokens.SendEnabled else AiDjTokens.SendDisabled,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun AiDjIdeasSection(
    ideas: List<AiDjIdeaItem>,
    onSelectIdea: (AiDjIdeaItem) -> Unit,
    onRefreshIdeas: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Идеи DJ",
                color = AiDjTokens.InkPrimary,
                fontFamily = AppSans,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics {
                        contentDescription = "Другие идеи"
                        role = Role.Button
                    }
                    .clickable(onClick = onRefreshIdeas),
            ) {
                AiDjGlyph(
                    kind = AiDjGlyphKind.REFRESH,
                    color = AiDjTokens.InkMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        ideas.forEachIndexed { idx, idea ->
            if (idx > 0) {
                HorizontalDivider(thickness = 1.dp, color = AiDjTokens.IdeaDivider)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 67.dp)
                    .testTag("ai_dj_idea_row")
                    .clickable(role = Role.Button, onClick = { onSelectIdea(idea) })
                    .padding(vertical = 10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AiDjTokens.CoverBacking),
                ) {
                    val resolvedCover = remember(idea.coverUri) {
                        spotifyImageUrl(idea.coverUri) ?: idea.coverUri
                    }
                    if (resolvedCover.isNotBlank()) {
                        GlideImage(
                            transition = CrossFade,
                            model = resolvedCover,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        AiDjFallbackArtCanvas(
                            seedKey = idea.id,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = idea.title,
                        color = AiDjTokens.InkPrimary,
                        fontFamily = AppSans,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = idea.subtitle,
                        color = AiDjTokens.InkMuted,
                        fontFamily = AppSans,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                AiDjGlyph(
                    kind = AiDjGlyphKind.GO,
                    color = AiDjTokens.InkMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Variant C: 3-Cover Orbital Deck with Preloaded Occluded Texture Swaps
// -----------------------------------------------------------------------------

@Composable
private fun AiDjCoverDeck(
    covers: List<AiDjCoverItem>,
    phaseRad: Double,
    still: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val preloadedBitmaps = remember { mutableStateMapOf<String, ImageBitmap>() }
    val textureController = remember { AiDjSleeveTextureController() }

    val coverByKey = remember(covers) { covers.associateBy { it.key } }
    LaunchedEffect(covers) {
        if (covers.isEmpty()) textureController.reset()
    }

    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier,
    ) {
        val coverSizeDp = min(164.dp, maxWidth * 0.54f)
        val coverSizePx = with(density) { coverSizeDp.roundToPx().coerceAtLeast(128) }

        // Preload bitmaps off the main thread; sleeves read preloadedBitmaps ONLY when occluded.
        LaunchedEffect(covers, coverSizePx) {
            withContext(Dispatchers.IO) {
                for (cover in covers) {
                    if (cover.coverUri.isBlank() || preloadedBitmaps.containsKey(cover.key)) continue
                    val resolved = spotifyImageUrl(cover.coverUri) ?: cover.coverUri
                    if (resolved.isBlank()) continue
                    val bmp: Bitmap? = runCatching {
                        Glide.with(context)
                            .asBitmap()
                            .load(resolved)
                            .submit(coverSizePx, coverSizePx)
                            .get()
                    }.getOrNull()
                    if (bmp != null) {
                        val imageBitmap = bmp.asImageBitmap()
                        withContext(Dispatchers.Main.immediate) {
                            preloadedBitmaps[cover.key] = imageBitmap
                        }
                    }
                }
            }
        }

        val frames = AiDjOrbitMath.evaluate(
            phaseRad = phaseRad,
            coverCount = covers.size,
            still = still,
        )

        frames.forEach { frame ->
            if (!frame.visible) return@forEach
            val targetCover = covers.getOrNull(frame.coverIndex) ?: return@forEach
            val targetBitmapReady = targetCover.coverUri.isBlank() || preloadedBitmaps.containsKey(targetCover.key)
            val displayedKey = textureController.resolveDisplayedKey(
                sleeveIndex = frame.sleeveIndex,
                targetKey = targetCover.key,
                isTargetLoaded = targetBitmapReady,
                isOccluded = frame.isOccludedForSwap,
                stillMode = still || covers.size < 3,
            )
            val displayedCover = coverByKey[displayedKey] ?: targetCover
            val displayedBitmap = preloadedBitmaps[displayedKey]
            val darkenAlpha = (1.0 - frame.brightness).toFloat().coerceIn(0f, 0.72f)

            Box(
                modifier = Modifier
                    .size(coverSizeDp)
                    .zIndex(frame.zIndex.toFloat())
                    .graphicsLayer {
                        translationX = (frame.xFraction * coverSizePx).toFloat()
                        translationY = frame.yDp.dp.toPx()
                        rotationZ = frame.rotationDeg.toFloat()
                        scaleX = frame.scale.toFloat()
                        scaleY = frame.scale.toFloat()
                        alpha = frame.alpha
                        shadowElevation = (16f * frame.scale.toFloat()).dp.toPx()
                        shape = RoundedCornerShape(8.dp)
                        clip = true
                    }
                    .background(AiDjTokens.CoverBacking)
                    .semantics {
                        contentDescription = "${displayedCover.artist} — ${displayedCover.title}"
                    },
            ) {
                if (displayedBitmap != null) {
                    Image(
                        bitmap = displayedBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    AiDjFallbackArtCanvas(
                        seedKey = displayedCover.key,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (darkenAlpha > 0.005f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = darkenAlpha)),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(1.dp, AiDjTokens.CoverBorder, RoundedCornerShape(8.dp)),
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Variant B: 4-Zone Interactive Vertical-Bar Waveform Fallback (0 covers)
// -----------------------------------------------------------------------------

@Composable
private fun AiDjVariantBWaveform(
    selectedMode: AiDjCharacterMode,
    phaseRad: Float,
    onSelectMode: (AiDjCharacterMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .semantics {
                contentDescription = "Шкала характера эфира: ${selectedMode.label}"
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    onSelectMode(AiDjVariantBMath.modeForDragPosition(offset.x, size.width.toFloat()))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    onSelectMode(AiDjVariantBMath.modeForDragPosition(change.position.x, size.width.toFloat()))
                }
            },
    ) {
        val sx = size.width / AiDjVariantBMath.LOGICAL_WIDTH
        val sy = size.height / AiDjVariantBMath.LOGICAL_HEIGHT
        val barBrush = Brush.horizontalGradient(
            colors = AiDjTokens.VariantBStops,
            startX = 0f,
            endX = size.width,
        )
        val barWidthPx = (2.4f * sx).coerceAtLeast(1.5f)
        val tickWidthPx = (1f * sx).coerceAtLeast(1f)

        for (i in 0 until AiDjVariantBMath.BAR_COUNT) {
            val xLogical = i * 4f + 2f
            val hLogical = AiDjVariantBMath.barHeight(xLogical, phaseRad)
            val barAlpha = AiDjVariantBMath.barAlpha(xLogical, selectedMode)
            val xPx = xLogical * sx
            val barTopPx = (88f - hLogical) * sy
            val barHeightPx = hLogical * sy

            drawRect(
                brush = barBrush,
                topLeft = Offset(xPx, barTopPx),
                size = Size(barWidthPx, barHeightPx),
                alpha = barAlpha,
            )

            val tickH = if (i % 5 == 0) 15f else 7f
            drawRect(
                color = AiDjTokens.VariantBTick,
                topLeft = Offset(xPx, 97f * sy),
                size = Size(tickWidthPx, tickH * sy),
                alpha = barAlpha,
            )
        }

        // Playhead needle + top pointer triangle at active mode center
        val centerPx = (50f + 100f * selectedMode.id) * sx
        val needleW = (2f * sx).coerceAtLeast(2f)
        drawRect(
            color = AiDjTokens.VariantBNeedle,
            topLeft = Offset(centerPx - needleW / 2f, 4f * sy),
            size = Size(needleW, 117f * sy),
        )
        val pointer = Path().apply {
            moveTo(centerPx, 13f * sy)
            lineTo(centerPx - 6f * sx, 2f * sy)
            lineTo(centerPx + 6f * sx, 2f * sy)
            close()
        }
        drawPath(path = pointer, color = AiDjTokens.VariantBNeedle)
    }
}

// -----------------------------------------------------------------------------
// Deterministic Opaque Geometric Cover Artwork (when URL blank or loading offline)
// -----------------------------------------------------------------------------

@Composable
private fun AiDjFallbackArtCanvas(
    seedKey: String,
    modifier: Modifier = Modifier,
) {
    val palettes = remember {
        listOf(
            Triple(Color(0xFF14102B), Color(0xFFEA556A), Color(0xFFFFDAB1)),
            Triple(Color(0xFF131528), Color(0xFF589FC7), Color(0xFFFCE4C5)),
            Triple(Color(0xFF291848), Color(0xFFAA69B7), Color(0xFFFFE384)),
            Triple(Color(0xFF170F28), Color(0xFFA62849), Color(0xFFFFCF81)),
            Triple(Color(0xFF003A46), Color(0xFF0BB198), Color(0xFFFFE5BD)),
            Triple(Color(0xFF1D2248), Color(0xFF686EF2), Color(0xFFFFA3B2)),
        )
    }
    val hash = remember(seedKey) { seedKey.hashCode() and 0x7FFFFFFF }
    val (bg, mid, ink) = palettes[hash % palettes.size]

    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.verticalGradient(listOf(bg, mid.copy(alpha = 0.72f), bg)),
        )
        val rings = 8
        val cx = size.width * (0.35f + (hash % 30) / 100f)
        val cy = size.height * (0.35f + ((hash / 7) % 30) / 100f)
        for (i in 0 until rings) {
            val r = size.minDimension * (0.14f + i * 0.09f)
            drawCircle(
                color = if (i % 3 == 0) ink.copy(alpha = 0.55f) else mid.copy(alpha = 0.45f),
                radius = r,
                center = Offset(cx, cy),
                style = Stroke(width = (size.minDimension * 0.012f).coerceAtLeast(1.2f)),
            )
        }
        drawCircle(
            color = ink.copy(alpha = 0.90f),
            radius = size.minDimension * 0.14f,
            center = Offset(cx, cy),
        )
    }
}

// -----------------------------------------------------------------------------
// Crisp Vector Glyphs (exact path language from dj-variants.html)
// -----------------------------------------------------------------------------

private enum class AiDjGlyphKind { PLAY, PAUSE, NEXT, SEND, GO, REFRESH }

@Composable
private fun AiDjGlyph(
    kind: AiDjGlyphKind,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(
            width = 1.9f * minOf(sx, sy),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        when (kind) {
            AiDjGlyphKind.PLAY -> {
                val p = Path().apply {
                    moveTo(6.5f * sx, 4.2f * sy)
                    lineTo(20.5f * sx, 12f * sy)
                    lineTo(6.5f * sx, 19.8f * sy)
                    close()
                }
                drawPath(p, color = color)
            }
            AiDjGlyphKind.PAUSE -> {
                drawRect(color, Offset(5f * sx, 4f * sy), Size(5f * sx, 16f * sy))
                drawRect(color, Offset(14f * sx, 4f * sy), Size(5f * sx, 16f * sy))
            }
            AiDjGlyphKind.NEXT -> {
                val p = Path().apply {
                    moveTo(4f * sx, 4f * sy)
                    lineTo(16f * sx, 12f * sy)
                    lineTo(4f * sx, 20f * sy)
                    close()
                }
                drawPath(p, color = color)
                drawRect(color, Offset(17f * sx, 4f * sy), Size(3f * sx, 16f * sy))
            }
            AiDjGlyphKind.SEND -> {
                drawLine(color, Offset(12f * sx, 20f * sy), Offset(12f * sx, 4f * sy), stroke.width, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(5f * sx, 11f * sy)
                    lineTo(12f * sx, 4f * sy)
                    lineTo(19f * sx, 11f * sy)
                }
                drawPath(p, color = color, style = stroke)
            }
            AiDjGlyphKind.GO -> {
                drawLine(color, Offset(5f * sx, 19f * sy), Offset(19f * sx, 5f * sy), stroke.width, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(6f * sx, 5f * sy)
                    lineTo(19f * sx, 5f * sy)
                    lineTo(19f * sx, 18f * sy)
                }
                drawPath(p, color = color, style = stroke)
            }
            AiDjGlyphKind.REFRESH -> {
                drawArc(
                    color = color,
                    startAngle = -35f,
                    sweepAngle = 290f,
                    useCenter = false,
                    topLeft = Offset(3.5f * sx, 3.5f * sy),
                    size = Size(17f * sx, 17f * sy),
                    style = stroke,
                )
                val head = Path().apply {
                    moveTo(20f * sx, 3f * sy)
                    lineTo(20f * sx, 7.5f * sy)
                    lineTo(15f * sx, 7.5f * sy)
                }
                drawPath(head, color = color, style = stroke)
            }
        }
    }
}
