package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.QueueDragMath
import com.music.spotui.ui.components.RepeatIcons
import com.music.spotui.ui.components.SleepTimerSheet
import com.music.spotui.ui.components.orpheusCoverBackdrop
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.rememberCoverBackdropColor
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.theme.OrpheusColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure reorder calculation for the unified queue list (`queued + nextUp`), kept free of Compose
 * so both Local/YTM and Spotify queue moves are directly unit-testable.
 */
internal object QueueReorderLogic {
    sealed interface MoveAction<out T> {
        data object None : MoveAction<Nothing>
        data class Reorder<T>(val item: T, val target: T, val after: Boolean) : MoveAction<T>
        data class MoveIntoQueue<T>(val item: T, val target: T?, val after: Boolean) : MoveAction<T>
    }

    data class Plan<T>(
        val queued: List<T>,
        val nextUp: List<T>,
        val action: MoveAction<T>,
    )

    fun <T> computeMove(
        queued: List<T>,
        nextUp: List<T>,
        fromIndex: Int,
        rawTargetIndex: Int,
        isLocal: Boolean,
    ): Plan<T> {
        val all = queued + nextUp
        if (fromIndex !in all.indices || all.size <= 1) return Plan(queued, nextUp, MoveAction.None)
        val clampedTarget = rawTargetIndex.coerceIn(0, all.lastIndex)
        val item = all[fromIndex]
        val fromQueued = fromIndex < queued.size

        if (isLocal) {
            if (clampedTarget == fromIndex) return Plan(queued, nextUp, MoveAction.None)
            val targetItem = all[clampedTarget]
            val targetInQueued = clampedTarget < queued.size
            val updatedAll = all.toMutableList().apply {
                removeAt(fromIndex)
                add(clampedTarget, item)
            }
            val newQueuedSize = when {
                fromQueued && !targetInQueued -> (queued.size - 1).coerceAtLeast(0)
                !fromQueued && targetInQueued -> (queued.size + 1).coerceAtMost(updatedAll.size)
                else -> queued.size
            }
            return Plan(
                queued = updatedAll.take(newQueuedSize),
                nextUp = updatedAll.drop(newQueuedSize),
                action = MoveAction.Reorder(item, targetItem, after = clampedTarget > fromIndex),
            )
        }

        // Spotify engine rules: queued tracks stay within queued; nextUp tracks dragged into queued join queued.
        val effectiveTarget = if (fromQueued && clampedTarget >= queued.size) {
            (queued.size - 1).coerceAtLeast(0)
        } else {
            clampedTarget
        }
        if (effectiveTarget == fromIndex) return Plan(queued, nextUp, MoveAction.None)
        val targetItem = all[effectiveTarget]
        val targetInQueued = effectiveTarget < queued.size

        return when {
            fromQueued && targetInQueued -> {
                val updated = queued.toMutableList().apply {
                    removeAt(fromIndex)
                    add(effectiveTarget, item)
                }
                Plan(updated, nextUp, MoveAction.Reorder(item, targetItem, after = effectiveTarget > fromIndex))
            }
            !fromQueued && targetInQueued -> {
                val updatedQueued = queued.toMutableList().apply { add(effectiveTarget, item) }
                val updatedNextUp = nextUp.toMutableList().apply { removeAt(fromIndex - queued.size) }
                Plan(updatedQueued, updatedNextUp, MoveAction.MoveIntoQueue(item, targetItem, after = false))
            }
            else -> {
                val localFrom = fromIndex - queued.size
                val localTarget = effectiveTarget - queued.size
                val updatedNextUp = nextUp.toMutableList().apply {
                    removeAt(localFrom)
                    add(localTarget, item)
                }
                Plan(queued, updatedNextUp, MoveAction.Reorder(item, targetItem, after = effectiveTarget > fromIndex))
            }
        }
    }

    /** Resolves an item's current index inside its own section before removal (identity first, then [sameKey]). */
    fun <T> findItemIndex(list: List<T>, item: T, sameKey: (T, T) -> Boolean): Int =
        list.indexOfFirst { it === item }.takeIf { it >= 0 }
            ?: list.indexOfFirst { sameKey(it, item) }
}

internal data class QueueUndoState(
    val seq: Long,
    val generation: Int,
    val token: SongPlayer.QueueUndoToken,
    val item: SongPlayer.QueueItem,
    val wasQueued: Boolean,
    val sectionIndex: Int,
)

/** Pure generation-guarded undo logic so clearing the queue invalidates earlier removals. */
internal object QueueUndoLogic {
    data class RestorePlan(
        val queued: List<SongPlayer.QueueItem>,
        val nextUp: List<SongPlayer.QueueItem>,
        val tokenToRestore: SongPlayer.QueueUndoToken?,
    )

    fun newState(
        seq: Long,
        generation: Int,
        token: SongPlayer.QueueUndoToken,
        item: SongPlayer.QueueItem,
        wasQueued: Boolean,
        sectionIndex: Int,
    ): QueueUndoState = QueueUndoState(seq, generation, token, item, wasQueued, sectionIndex)

    fun invalidate(currentGeneration: Int): Int = currentGeneration + 1

    fun isCurrent(undo: QueueUndoState?, currentGeneration: Int): Boolean =
        undo != null && undo.generation == currentGeneration

    fun restore(
        undo: QueueUndoState?,
        currentGeneration: Int,
        queued: List<SongPlayer.QueueItem>,
        nextUp: List<SongPlayer.QueueItem>,
    ): RestorePlan {
        if (!isCurrent(undo, currentGeneration)) return RestorePlan(queued, nextUp, null)
        val current = undo!!
        return if (current.wasQueued) {
            val updated = queued.toMutableList().apply {
                add(current.sectionIndex.coerceIn(0, size), current.item)
            }
            RestorePlan(updated, nextUp, current.token)
        } else {
            val updated = nextUp.toMutableList().apply {
                add(current.sectionIndex.coerceIn(0, size), current.item)
            }
            RestorePlan(queued, updated, current.token)
        }
    }
}

@Composable
fun QueueScreen(navController: NavController) {
    QueueScreen(onClose = { navController.navigateUp() })
}

@Composable
fun QueueOverlay(
    visible: Boolean,
    onClose: () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    var mounted by remember { mutableStateOf(false) }
    val reduce = rememberReduceMotion()

    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            if (reduce) progress.snapTo(1f) else progress.animateTo(1f, tween(250, easing = EaseOut))
        } else if (mounted) {
            if (reduce) progress.snapTo(0f) else progress.animateTo(0f, tween(200, easing = EaseOut))
            mounted = false
        }
    }

    if (!mounted) return
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = (1f - progress.value) * size.height },
    ) {
        QueueScreen(onClose = onClose)
    }
}

private val QueueItemHeight = 60.dp
private val QueueItemSpacing = 8.dp
private val QueueEdgeZone = 48.dp
private val QueueEdgeSpeed = 360.dp

/**
 * Screen 16: Unified Queue (`Spotify + YT Music`) in the matte nocturnal Orpheus palette,
 * showing the current track card (`#171B29` + animated 4-bar coral EQ), mixed upcoming rows
 * with service color dots (`#1DB954` / `#E5394F`), drag-and-drop reordering, swipe-to-remove,
 * clear action, and compact bottom playback controls (no clip-only filter).
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun QueueScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val q by SongPlayer.engineQueue
    val songState = Graph.currentSongState
    val playing = songState.playingState.value
    val shuffle = songState.shuffle.value
    val repeatMode = SongPlayer.repeatMode.value
    val sleepEndsAt by SongPlayer.sleepEndsAt
    val sleepTimerLabel = rememberSleepTimerLabel(sleepEndsAt)
    var showSleepTimer by rememberSaveable { mutableStateOf(false) }

    if (showSleepTimer) {
        SleepTimerSheet(onDismiss = { showSleepTimer = false })
    }

    var queued by remember(q.queued) { mutableStateOf(q.queued) }
    var nextUp by remember(q.nextUp) { mutableStateOf(q.nextUp) }
    val combined = remember(queued, nextUp) { queued + nextUp }
    val keys = remember(combined) { queueKeys(combined) }

    var pendingUndo by remember { mutableStateOf<QueueUndoState?>(null) }
    var undoSeq by remember { mutableIntStateOf(0) }
    var undoGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(pendingUndo?.seq) {
        if (pendingUndo != null) {
            delay(3_000L)
            pendingUndo = null
        }
    }

    val listState = rememberLazyListState()
    val stepPx = with(density) { (QueueItemHeight + QueueItemSpacing).toPx() }
    val edgePx = with(density) { QueueEdgeZone.toPx() }
    val edgeSpeedPx = with(density) { QueueEdgeSpeed.toPx() }

    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var hoveredSlot by remember { mutableIntStateOf(-1) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }

    fun stopAutoScroll() {
        autoScrollJob?.cancel()
        autoScrollJob = null
    }

    fun resolveTargetSlot(fromIndex: Int): Int {
        if (combined.isEmpty()) return 0
        val draggedKey = keys.getOrNull(fromIndex)
        val visible = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = draggedKey?.let { k -> visible.firstOrNull { it.key == k } }
        if (draggedInfo != null) {
            val draggedCenter = draggedInfo.offset + draggedInfo.size / 2f + dragOffsetY
            val keyToIndex = keys.withIndex().associate { (i, k) -> k to i }
            val closest = visible
                .mapNotNull { info -> keyToIndex[info.key]?.let { idx -> idx to abs((info.offset + info.size / 2f) - draggedCenter) } }
                .minByOrNull { it.second }
            if (closest != null) return closest.first.coerceIn(0, combined.lastIndex)
        }
        val raw = fromIndex + (dragOffsetY / stepPx).roundToInt()
        return raw.coerceIn(0, combined.lastIndex)
    }

    fun syncHovered(fromIndex: Int) {
        val target = resolveTargetSlot(fromIndex)
        if (target != hoveredSlot) {
            hoveredSlot = target
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }

    fun startAutoScroll(fromIndex: Int) {
        autoScrollJob?.cancel()
        autoScrollJob = scope.launch {
            var previous = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(1f / 30f)
                previous = now
                val info = listState.layoutInfo
                val rowInfo = info.visibleItemsInfo.firstOrNull { it.key == keys.getOrNull(fromIndex) }
                if (rowInfo != null) {
                    val rowTop = rowInfo.offset.toFloat() + dragOffsetY
                    val speed = QueueDragMath.edgeSpeed(
                        rowTop,
                        rowTop + rowInfo.size.toFloat(),
                        info.viewportStartOffset.toFloat(),
                        info.viewportEndOffset.toFloat(),
                        edgePx,
                        edgeSpeedPx,
                    )
                    if (speed != 0f) {
                        val moved = listState.scrollBy(speed * seconds)
                        if (moved != 0f) {
                            dragOffsetY += moved
                            syncHovered(fromIndex)
                        }
                    }
                }
            }
        }
    }

    fun finishDrag(fromIndex: Int) {
        stopAutoScroll()
        val item = combined.getOrNull(fromIndex)
        val rawTarget = resolveTargetSlot(fromIndex)
        draggingKey = null
        dragOffsetY = 0f
        hoveredSlot = -1
        if (item == null) return

        val plan = QueueReorderLogic.computeMove(
            queued = queued,
            nextUp = nextUp,
            fromIndex = fromIndex,
            rawTargetIndex = rawTarget,
            isLocal = item.provider == SongPlayer.LOCAL,
        )
        if (plan.action is QueueReorderLogic.MoveAction.None) return
        queued = plan.queued
        nextUp = plan.nextUp
        if (item.provider != SongPlayer.LOCAL) {
            SongPlayer.showQueueOrder(plan.queued, plan.nextUp)
        }
        when (val act = plan.action) {
            is QueueReorderLogic.MoveAction.Reorder -> SongPlayer.reorder(act.item, act.target, act.after)
            is QueueReorderLogic.MoveAction.MoveIntoQueue -> SongPlayer.moveIntoQueue(act.item, act.target, act.after)
            QueueReorderLogic.MoveAction.None -> Unit
        }
    }

    val coverUri = songState.coverUri.value.ifBlank { q.current?.coverUri.orEmpty() }
    val backdropColor = rememberCoverBackdropColor(coverUri = coverUri)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .orpheusCoverBackdrop(backdropColor = backdropColor)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // ── Header: [↓] [Очередь] [Таймер] [Очистить] ──
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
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
                    contentDescription = stringResource(R.string.bottom_actions_close),
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(Modifier.width(8.dp))

            Text(
                text = "Очередь",
                color = OrpheusColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QueueSleepTimerButton(
                    sleepTimerLabel = sleepTimerLabel,
                    onClick = { showSleepTimer = true },
                )

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF141824))
                        .border(1.dp, Color(0xFF232A3D), RoundedCornerShape(12.dp))
                        .pressable(0.94f) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val isAiDj = com.music.spotui.ai.AiDjSessionManager.isActiveSession()
                            val hadQueued = queued.isNotEmpty() || (isAiDj && nextUp.isNotEmpty())
                            // Clearing invalidates any pending swipe-removal undo so a stale token cannot resurrect a track.
                            undoGeneration = QueueUndoLogic.invalidate(undoGeneration)
                            pendingUndo = null
                            queued = emptyList()
                            if (isAiDj) nextUp = emptyList()
                            SongPlayer.clearQueue()
                            Toast.makeText(
                                context,
                                if (hadQueued) "Очередь очищена" else "Очередь обновлена",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        .padding(horizontal = 12.dp),
                ) {
                    Text(
                        text = "Очистить",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // ── Scrollable Queue Body + 3s Undo Snackbar ──
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(QueueItemSpacing),
            modifier = Modifier.fillMaxSize(),
        ) {
            q.current?.let { currentSong ->
                item(key = "now-playing-label") {
                    Text(
                        text = "Сейчас играет",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                item(key = "now-playing-card") {
                    NowPlayingQueueCard(
                        song = currentSong,
                        playing = playing,
                    )
                }
            }

            if (combined.isEmpty()) {
                item(key = "up-next-label") {
                    Text(
                        text = "Далее",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                item(key = "queue-empty") {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(OrpheusColors.Surface)
                            .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(16.dp))
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                    ) {
                        Text(
                            text = "Очередь пуста — выберите трек из Spotify или YT Music",
                            color = OrpheusColors.TextMuted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                val renderQueueItem: @Composable (globalIdx: Int, localIdx: Int, item: SongPlayer.QueueItem, wasQueued: Boolean) -> Unit =
                    { index, localIdx, item, wasQueued ->
                        val rowKey = keys[index]
                        val isDragged = draggingKey == rowKey
                        val isDropTarget = draggingKey != null && !isDragged && hoveredSlot == index
                        val onStartNow by rememberUpdatedState {
                            draggingKey = rowKey
                            dragOffsetY = 0f
                            hoveredSlot = index
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            startAutoScroll(index)
                        }
                        val onDragNow by rememberUpdatedState { dy: Float ->
                            dragOffsetY += dy
                            syncHovered(index)
                        }
                        val onEndNow by rememberUpdatedState { finishDrag(index) }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragged) 2f else 0f)
                                .graphicsLayer { translationY = if (isDragged) dragOffsetY else 0f }
                                .drawWithContent {
                                    drawContent()
                                    if (isDropTarget) {
                                        val barH = 2.dp.toPx()
                                        drawRoundRect(
                                            color = OrpheusColors.AccentCoral,
                                            topLeft = Offset(12.dp.toPx(), -barH),
                                            size = Size(size.width - 24.dp.toPx(), barH),
                                            cornerRadius = CornerRadius(barH / 2f, barH / 2f),
                                        )
                                    }
                                },
                        ) {
                            SwipeLeftToRemoveQueueRow(
                                enabled = draggingKey == null,
                                onRemove = {
                                    val section = if (wasQueued) queued else nextUp
                                    val actualIdx = QueueReorderLogic.findItemIndex(section, item) { a, b ->
                                        a.uid == b.uid && a.uri == b.uri
                                    }
                                    if (actualIdx < 0) return@SwipeLeftToRemoveQueueRow
                                    val beforeItem = section.getOrNull(actualIdx + 1)
                                    if (wasQueued) {
                                        queued = queued.toMutableList().apply { removeAt(actualIdx) }
                                    } else {
                                        nextUp = nextUp.toMutableList().apply { removeAt(actualIdx) }
                                    }
                                    val token = SongPlayer.removeFromQueueWithUndo(
                                        item = item,
                                        wasQueued = wasQueued,
                                        sectionIndex = actualIdx,
                                        beforeItem = beforeItem,
                                    )
                                    if (token != null) {
                                        undoSeq++
                                        pendingUndo = QueueUndoLogic.newState(
                                            seq = undoSeq.toLong(),
                                            generation = undoGeneration,
                                            token = token,
                                            item = item,
                                            wasQueued = wasQueued,
                                            sectionIndex = actualIdx,
                                        )
                                    }
                                },
                            ) {
                                UnifiedQueueRow(
                                    song = item.song,
                                    isDragged = isDragged,
                                    onClick = { if (draggingKey == null) SongPlayer.skipTo(item) },
                                    dragHandleModifier = Modifier.pointerInput(rowKey) {
                                        detectDragGestures(
                                            onDragStart = { onStartNow() },
                                            onDragEnd = { onEndNow() },
                                            onDragCancel = {
                                                stopAutoScroll()
                                                draggingKey = null
                                                dragOffsetY = 0f
                                                hoveredSlot = -1
                                            },
                                        ) { change, amount ->
                                            change.consume()
                                            onDragNow(amount.y)
                                        }
                                    },
                                )
                            }
                        }
                    }

                if (queued.isNotEmpty()) {
                    item(key = "queued-label") {
                        Text(
                            text = "Добавлено вами",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
                itemsIndexed(queued, key = { index, _ -> keys[index] }) { index, item ->
                    renderQueueItem(index, index, item, true)
                }
                if (nextUp.isNotEmpty()) {
                    item(key = "next-up-label") {
                        Text(
                            text = "Далее",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
                itemsIndexed(nextUp, key = { localIdx, _ -> keys[queued.size + localIdx] }) { localIdx, item ->
                    renderQueueItem(queued.size + localIdx, localIdx, item, false)
                }
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = pendingUndo != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            val undo = pendingUndo ?: return@AnimatedVisibility
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = "Удалено из очереди",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Отменить",
                    color = OrpheusColors.AccentCoral,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val plan = if (pendingUndo?.seq == undo.seq) {
                                QueueUndoLogic.restore(undo, undoGeneration, queued, nextUp)
                            } else {
                                QueueUndoLogic.RestorePlan(queued, nextUp, null)
                            }
                            if (plan.tokenToRestore != null) {
                                queued = plan.queued
                                nextUp = plan.nextUp
                                SongPlayer.restoreToQueue(plan.tokenToRestore)
                            }
                            pendingUndo = null
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        }

        // ── Compact Bottom Playback Controls ──
        OrpheusQueueBottomControls(
            playing = playing,
            shuffle = shuffle,
            repeatMode = repeatMode,
            onToggleShuffle = {
                val next = !shuffle
                SongPlayer.setShuffle(next)
                songState.shuffle.value = next
            },
            onPrevious = { SongPlayer.previous() },
            onPlayPause = { if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play() },
            onNext = { SongPlayer.swipeNext() },
            onCycleRepeat = { SongPlayer.cycleRepeat() },
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun NowPlayingQueueCard(
    song: SongsModel,
    playing: Boolean,
) {
    val service = DualCatalogService.serviceOf(song)
    val serviceLabel = if (service == ServiceSource.YTM) "YT Music" else "Spotify"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF171B29))
            .border(1.dp, Color(0xFF2B334D), RoundedCornerShape(16.dp))
            .padding(11.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            model = app.myspoti.api.resolveYtmCoverUri(song.coverUri, song.url),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.placeholder),
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                color = OrpheusColors.AccentCoral,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = listOf(song.singer, serviceLabel).filter { it.isNotBlank() }.joinToString(" · "),
                color = OrpheusColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OrpheusEqualizerBars(
            playing = playing,
            color = OrpheusColors.AccentCoral,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun UnifiedQueueRow(
    song: SongsModel,
    isDragged: Boolean,
    onClick: () -> Unit,
    dragHandleModifier: Modifier,
) {
    val service = DualCatalogService.serviceOf(song)
    val serviceLabel = if (service == ServiceSource.YTM) "YT Music" else "Spotify"
    val dotColor = if (service == ServiceSource.YTM) OrpheusColors.YouTubeMusicBrand else OrpheusColors.SpotifyBrand
    val bg = if (isDragged) OrpheusColors.SurfaceRaised else OrpheusColors.Surface
    val borderColor = if (isDragged) Color(0xFF2B334D) else Color.Transparent

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(QueueItemHeight)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (isDragged) 1.dp else 0.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            model = app.myspoti.api.resolveYtmCoverUri(song.coverUri, song.url),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.placeholder),
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                color = OrpheusColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.explicit) {
                    ExplicitBadge()
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = listOf(song.singer, serviceLabel).filter { it.isNotBlank() }.joinToString(" · "),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(28.dp)
                .then(dragHandleModifier),
        ) {
            Icon(
                imageVector = Icons.Default.DragHandle,
                contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
                tint = if (isDragged) OrpheusColors.TextPrimary else OrpheusColors.TextMuted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SwipeLeftToRemoveQueueRow(
    enabled: Boolean,
    onRemove: () -> Unit,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 100.dp.toPx() }
    val offset = remember { Animatable(0f) }
    var armed by remember { mutableStateOf(false) }
    val currentOnRemove by rememberUpdatedState(onRemove)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)),
    ) {
        if (offset.value < -2f) {
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier = Modifier
                    .matchParentSize()
                    .background(if (armed) Color(0xFFD63B52) else Color(0xFF4A1D29))
                    .padding(end = 18.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.aligned_curation_first_save_default_row_remove_action_description),
                    tint = OrpheusColors.TextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .graphicsLayer { translationX = offset.value }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (armed) {
                                scope.launch {
                                    offset.animateTo(-size.width.toFloat(), tween(160))
                                    currentOnRemove()
                                    offset.snapTo(0f)
                                }
                            } else {
                                scope.launch { offset.animateTo(0f) }
                            }
                            armed = false
                        },
                        onDragCancel = {
                            armed = false
                            scope.launch { offset.animateTo(0f) }
                        },
                    ) { change, dx ->
                        change.consume()
                        val next = (offset.value + dx).coerceIn(-size.width.toFloat(), 0f)
                        scope.launch { offset.snapTo(next) }
                        val nowArmed = -next >= threshold
                        if (nowArmed && !armed) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        armed = nowArmed
                    }
                },
        ) {
            content()
        }
    }
}

/**
 * Animated 4-bar equalizer matching the prototype (`M1 10V4M5 13V1M9 11V3M13 9V5` in `#E6536D`).
 */
@Composable
private fun OrpheusEqualizerBars(
    playing: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    val resting = listOf(0.45f, 0.92f, 0.65f, 0.40f)
    val heights = resting.mapIndexed { index, min ->
        if (!playing || reduceMotion) {
            { min }
        } else {
            val transition = rememberInfiniteTransition(label = "queueEq$index")
            val anim = transition.animateFloat(
                initialValue = min * 0.6f,
                targetValue = 1f - (index % 2) * 0.1f,
                animationSpec = infiniteRepeatable(
                    animation = keyframes {
                        durationMillis = 480 + index * 110
                        (min * 0.6f) at 0
                        1f at (220 + index * 45)
                        (min * 0.6f) at durationMillis
                    },
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "queueEqBar$index",
            )
            ({ anim.value })
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = modifier.height(14.dp),
    ) {
        heights.forEach { frac ->
            Box(
                modifier = Modifier
                    .width(2.2.dp)
                    .height(14.dp)
                    .drawBehind {
                        val h = (size.height * frac()).coerceAtLeast(3.dp.toPx())
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(0f, (size.height - h) / 2f),
                            size = Size(size.width, h),
                            cornerRadius = CornerRadius(size.width / 2f, size.width / 2f),
                        )
                    },
            )
        }
    }
}

@Composable
private fun OrpheusQueueBottomControls(
    playing: Boolean,
    shuffle: Boolean,
    repeatMode: Int,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
) {
    val durationMs = SongPlayer.getDuration().coerceAtLeast(0L)
    val trackKey = SongPlayer.nowPlaying.value.uri
    val frame = rememberFrameClock(playing && !SongPlayer.isBuffering, fps = 60, allowHighFps = true)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 6.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xCC131620))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        com.music.spotui.ui.components.OrpheusScaleScrubber(
            fraction = {
                frame.value
                val d = SongPlayer.getDuration().coerceAtLeast(0L)
                if (dragging) dragValue
                else if (d > 0) (SongPlayer.getCurrentPosition().toFloat() / d).coerceIn(0f, 1f) else 0f
            },
            durationMs = { SongPlayer.getDuration().coerceAtLeast(0L) },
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
                val d = SongPlayer.getDuration().coerceAtLeast(0L)
                if (d > 0) SongPlayer.seekTo(com.music.spotui.data.preferences.ScaleScrubberGeometry.seekTargetMs(dragValue, d))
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
            val posSec by remember(durationMs, dragging, dragValue, frame.value) {
                derivedStateOf {
                    if (dragging) ((dragValue * durationMs).toLong() / 1000L)
                    else (SongPlayer.getCurrentPosition() / 1000L)
                }
            }
            Text(formatQueueTime(posSec * 1000L), color = OrpheusColors.TextSecondary, fontSize = 10.5.sp)
            Text(formatQueueTime(durationMs), color = OrpheusColors.TextSecondary, fontSize = 10.5.sp)
        }

        Spacer(Modifier.height(8.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .pressable(0.90f, onClick = onToggleShuffle),
            ) {
                Icon(
                    imageVector = Icons.Default.Shuffle,
                    contentDescription = stringResource(R.string.play_mode_item_shuffle_title),
                    tint = if (shuffle) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                    modifier = Modifier.size(19.dp),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .pressable(0.90f, onClick = onPrevious),
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_back),
                        contentDescription = stringResource(R.string.np_content_desc_prev),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(54.dp)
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
                        .size(40.dp)
                        .clip(CircleShape)
                        .pressable(0.90f, onClick = onNext),
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_skip),
                        contentDescription = stringResource(R.string.np_content_desc_next),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            val repeatActive = repeatMode != 0
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .pressable(0.90f, onClick = onCycleRepeat),
            ) {
                Icon(
                    imageVector = when (repeatMode) {
                        2 -> Icons.Default.RepeatOne
                        3 -> RepeatIcons.once
                        else -> Icons.Default.Repeat
                    },
                    contentDescription = stringResource(R.string.np_content_desc_repeat),
                    tint = if (repeatActive) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

/** Compact sleep timer trigger and active countdown pill for the queue top bar. */
@Composable
internal fun QueueSleepTimerButton(
    sleepTimerLabel: String?,
    onClick: () -> Unit,
) {
    val active = sleepTimerLabel != null
    val baseDesc = stringResource(R.string.np_content_desc_sleep_timer)
    val contentDesc = if (sleepTimerLabel != null) "$baseDesc: $sleepTimerLabel" else baseDesc
    val tint = if (active) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary
    val bg = if (active) OrpheusColors.AccentCoral.copy(alpha = 0.14f) else Color(0xFF141824)
    val border = if (active) OrpheusColors.AccentCoral.copy(alpha = 0.45f) else Color(0xFF232A3D)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(12.dp))
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = contentDesc
            }
            .pressable(0.94f, onClick = onClick)
            .padding(horizontal = if (active) 10.dp else 8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Timer,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(15.dp),
        )
        if (sleepTimerLabel != null) {
            Text(
                text = sleepTimerLabel,
                color = tint,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

private fun formatQueueTime(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1000L
    return "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}

/** One key per row: the song's uri, with its occurrence after the first ("uri~2"), never twice the same. */
private fun queueKeys(rows: List<SongPlayer.QueueItem>): List<String> {
    val seen = HashMap<String, Int>()
    return rows.map { item ->
        val count = seen.merge(item.uri, 1, Int::plus)!!
        if (count == 1) item.uri else "${item.uri}~$count"
    }
}
