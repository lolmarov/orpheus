package com.music.spotui.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HubFeedPrefs
import com.music.spotui.data.preferences.HubFeedStore
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Haptics
import com.music.spotui.di.YtmPlayback
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Full-screen 2-step Hub Feed Constructor (`08_Hub_EditFeed_Step1_Overview` -> `09`/`10`):
 * - Step 1: Reorder user-pinned categories & pick `Spotify` or `YouTube Music`.
 * - Step 2: Visual shelf browser styled identically to «Ещё от Spotify / YT Music → Все ›»,
 *   with `+ Добавить` / `✓ В ленте` on every category header; Back returns to Step 1 for reordering.
 */
@Composable
fun HubFeedEditorDialog(
    navController: NavController,
    homeState: DualHomeState,
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val context = LocalContext.current
        val pinned by HubFeedPrefs.pinned.collectAsState()
        var selectedService by remember { mutableStateOf<ServiceSource?>(null) }
        var menuSong by remember { mutableStateOf<SongsModel?>(null) }

        menuSong?.let { sel ->
            SongOptionsSheet(
                song = sel,
                navController = navController,
                context = context,
                onDismiss = { menuSong = null },
            )
        }

        BackHandler {
            if (selectedService != null) selectedService = null else onDismiss()
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.Background)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            val activeSvc = selectedService
            if (activeSvc == null) {
                // STEP 1: Reorder pinned categories + Pick Spotify or YT Music
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = "Настройка ленты Хаба",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(OrpheusColors.AccentCoral)
                            .pressable(0.94f) { onDismiss() }
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "Готово",
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                val listState = rememberLazyListState()
                val density = LocalDensity.current
                val currentPinned by rememberUpdatedState(pinned)
                var draggingKey by remember { mutableStateOf<String?>(null) }
                var dragOffsetY by remember { mutableStateOf(0f) }

                fun followDrag() {
                    val key = draggingKey ?: return
                    val items = currentPinned
                    val from = items.indexOfFirst { pinnedRowKey(it) == key }
                    if (from < 0) return
                    val visible = listState.layoutInfo.visibleItemsInfo
                    val draggedInfo = visible.firstOrNull { it.key == key } ?: return
                    // Item 0 in LazyColumn is "pinned-hdr", so pinned[from] is at LazyColumn index (from + 1).
                    if (draggedInfo.index != from + 1) return

                    val centre = draggedInfo.offset + dragOffsetY + draggedInfo.size / 2f
                    val targetInfo = visible.firstOrNull { info ->
                        info.key != key &&
                            info.key is String &&
                            centre.toInt() in info.offset until (info.offset + info.size)
                    } ?: return
                    val to = items.indexOfFirst { pinnedRowKey(it) == targetInfo.key }
                    if (to < 0 || to == from) return

                    val firstVis = listState.firstVisibleItemIndex
                    if (firstVis == from + 1 || firstVis == to + 1) {
                        listState.requestScrollToItem(firstVis, listState.firstVisibleItemScrollOffset)
                    }
                    Haptics.click()
                    HubFeedPrefs.move(context, from, to)
                    dragOffsetY += draggedInfo.offset - targetInfo.offset
                }

                fun finishDrag() {
                    draggingKey = null
                    dragOffsetY = 0f
                }

                LaunchedEffect(draggingKey) {
                    if (draggingKey == null) return@LaunchedEffect
                    val edgePx = with(density) { 64.dp.toPx() }
                    while (draggingKey != null) {
                        val info = listState.layoutInfo
                        val draggedInfo = info.visibleItemsInfo.firstOrNull { it.key == draggingKey }
                        if (draggedInfo != null) {
                            val top = draggedInfo.offset + dragOffsetY
                            val bottom = top + draggedInfo.size
                            val delta = when {
                                bottom > info.viewportEndOffset - edgePx -> 16f
                                top < info.viewportStartOffset + edgePx -> -16f
                                else -> 0f
                            }
                            if (delta != 0f) {
                                val scrolled = listState.scrollBy(delta)
                                if (scrolled != 0f) {
                                    dragOffsetY += scrolled
                                    followDrag()
                                }
                            }
                        }
                        withFrameNanos { }
                    }
                }

                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "pinned-hdr") {
                        Text(
                            text = "ДОБАВЛЕНО ВРУЧНУЮ (ПОРЯДОК СОХРАНЯЕТСЯ)",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                        )
                    }

                    if (pinned.isEmpty()) {
                        item(key = "pinned-empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF121622))
                                    .border(1.dp, Color(0xFF232A3D), RoundedCornerShape(14.dp))
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = "Пока нет закреплённых категорий — выбери сервис ниже и нажми «+ Добавить» на нужных полках",
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                    } else {
                        itemsIndexed(pinned, key = { _, item -> pinnedRowKey(item) }) { index, item ->
                            val rowKey = pinnedRowKey(item)
                            val isDragged = draggingKey == rowKey
                            PinnedShelfOrderRow(
                                item = item,
                                isDragged = isDragged,
                                canMoveUp = index > 0,
                                canMoveDown = index < pinned.lastIndex,
                                onMoveUp = {
                                    Haptics.click()
                                    HubFeedPrefs.move(context, index, index - 1)
                                },
                                onMoveDown = {
                                    Haptics.click()
                                    HubFeedPrefs.move(context, index, index + 1)
                                },
                                onRemove = {
                                    Haptics.click()
                                    HubFeedPrefs.remove(context, item.service, item.key)
                                },
                                modifier = Modifier
                                    .animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = if (isDragged) null else spring(
                                            stiffness = Spring.StiffnessMediumLow,
                                            visibilityThreshold = IntOffset.VisibilityThreshold,
                                        ),
                                    )
                                    .zIndex(if (isDragged) 2f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDragged) dragOffsetY else 0f
                                        if (isDragged) {
                                            scaleX = 1.02f
                                            scaleY = 1.02f
                                        }
                                    }
                                    .pointerInput(rowKey) {
                                        try {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = {
                                                    if (currentPinned.size <= 1) return@detectDragGesturesAfterLongPress
                                                    Haptics.click()
                                                    draggingKey = rowKey
                                                    dragOffsetY = 0f
                                                },
                                                onDrag = { change, amount ->
                                                    if (draggingKey != rowKey) return@detectDragGesturesAfterLongPress
                                                    change.consume()
                                                    dragOffsetY += amount.y
                                                    followDrag()
                                                },
                                                onDragEnd = { finishDrag() },
                                                onDragCancel = { finishDrag() },
                                            )
                                        } finally {
                                            if (draggingKey == rowKey) finishDrag()
                                        }
                                    },
                            )
                        }
                    }

                    item(key = "svc-picker-hdr") {
                        Text(
                            text = "ДОБАВИТЬ КАТЕГОРИЮ ИЗ СЕРВИСА",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                            modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
                        )
                    }

                    if (spotifyConnected) {
                        item(key = "pick-sp") {
                            ServicePickerCard(
                                service = ServiceSource.SPOTIFY,
                                title = "Spotify",
                                subtitle = "Рекомендации «Для тебя» + полки с Главной",
                                bgColor = Color(0xFF11241B),
                                borderColor = Color(0x661DB954),
                                arrowColor = OrpheusColors.SpotifyBrand,
                                onClick = { selectedService = ServiceSource.SPOTIFY },
                            )
                        }
                    }

                    if (ytmConnected) {
                        item(key = "pick-ytm") {
                            ServicePickerCard(
                                service = ServiceSource.YTM,
                                title = "YouTube Music",
                                subtitle = "Супермиксы, Клипы, Быстрый выбор и Главная",
                                bgColor = Color(0xFF261318),
                                borderColor = Color(0x66FF0000),
                                arrowColor = Color(0xFFFF4D4D),
                                onClick = { selectedService = ServiceSource.YTM },
                            )
                        }
                    }

                    item(key = "today-note") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 14.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF141A29))
                                .border(1.dp, Color(0xFF283148), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                        ) {
                            Text(
                                text = "Ниже идёт блок «Сегодня» (меняется 2 раза в день)",
                                color = OrpheusColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "Закреплённые вручную категории всегда остаются сверху над обновляемыми полками",
                                color = OrpheusColors.TextSecondary,
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                }
            } else {
                // STEP 2: Identical visual catalog to «Ещё от Spotify / YT Music → Все ›» with + Добавить per shelf
                val isSpotify = activeSvc == ServiceSource.SPOTIFY
                val serviceSlug = if (isSpotify) "spotify" else "ytm"
                val sections = remember(activeSvc, homeState) {
                    DualHomeRepository.sectionsFor(activeSvc, homeState)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.accessibility_navigate_back),
                        tint = OrpheusColors.TextPrimary,
                        modifier = Modifier
                            .wideClickable(horizontal = 8.dp, vertical = 10.dp) { selectedService = null }
                            .size(36.dp)
                            .padding(6.dp),
                    )
                    ServiceInlineIcon(service = activeSvc, size = 22.dp)
                    Text(
                        text = if (isSpotify) "Ещё от Spotify" else "Ещё от YouTube Music",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                ServiceCatalogShelvesList(
                    sections = sections,
                    service = serviceSlug,
                    homeState = homeState,
                    onCardClick = { card ->
                        onDismiss()
                        YtmPlayback.openRecCard(navController, card)
                    },
                    onTrackClick = { section, track ->
                        onDismiss()
                        YtmPlayback.playDualTrack(track, section.tracks, contextName = section.title)
                    },
                    onTrackMenu = { track -> menuSong = DualCatalogService.toSongsModel(track) },
                    onVideoClick = { clip ->
                        onDismiss()
                        YtmPlayback.playVideo(clip)
                    },
                    topBanner = {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF121622))
                                .border(1.dp, Color(0xFF232A3D), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "Нажми «+ Добавить» на любой полке — по кнопке ← выставишь порядок",
                                color = Color(0xFF9AA5C2),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    },
                    headerAction = { section ->
                        val added = HubFeedStore.isPinned(pinned, section.service, section.stableKey, section.title)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (added) Color(0x2222C55E) else Color(0x22E8556E))
                                .border(
                                    1.dp,
                                    if (added) Color(0x8822C55E) else Color(0x88E8556E),
                                    RoundedCornerShape(14.dp),
                                )
                                .clickable {
                                    Haptics.click()
                                    HubFeedPrefs.toggle(
                                        context,
                                        PinnedShelfRef(section.service, section.stableKey, section.title),
                                    )
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = if (added) "✓ В ленте" else "+ Добавить",
                                color = if (added) Color(0xFF4ADE80) else Color(0xFFFF708A),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    },
                )
            }
        }
    }
}

private fun pinnedRowKey(item: PinnedShelfRef): String = "${item.service}:${item.key}"

@Composable
private fun PinnedShelfOrderRow(
    item: PinnedShelfRef,
    isDragged: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = if (isDragged) Color(0xFF1F263B) else Color(0xFF171C2C)
    val borderColor = if (isDragged) OrpheusColors.AccentCoral else Color(0xFF283148)
    val borderWidth = if (isDragged) 1.5.dp else 1.dp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .border(borderWidth, borderColor, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = Icons.Default.DragHandle,
            contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
            tint = if (isDragged) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
            modifier = Modifier.size(18.dp),
        )
        ServiceInlineIcon(service = item.service, size = 18.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                color = OrpheusColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (item.service == ServiceSource.SPOTIFY) "Spotify" else "YouTube Music",
                color = OrpheusColors.TextSecondary,
                fontSize = 10.5.sp,
            )
        }
        Icon(
            imageVector = Icons.Default.ArrowUpward,
            contentDescription = "Вверх",
            tint = if (canMoveUp) OrpheusColors.TextPrimary else OrpheusColors.TextMuted.copy(alpha = 0.35f),
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = canMoveUp, onClick = onMoveUp)
                .padding(4.dp),
        )
        Icon(
            imageVector = Icons.Default.ArrowDownward,
            contentDescription = "Вниз",
            tint = if (canMoveDown) OrpheusColors.TextPrimary else OrpheusColors.TextMuted.copy(alpha = 0.35f),
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = canMoveDown, onClick = onMoveDown)
                .padding(4.dp),
        )
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Убрать",
            tint = OrpheusColors.TextSecondary,
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onRemove)
                .padding(5.dp),
        )
    }
}

@Composable
private fun ServicePickerCard(
    service: ServiceSource,
    title: String,
    subtitle: String,
    bgColor: Color,
    borderColor: Color,
    arrowColor: Color,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(20.dp))
            .pressable(0.97f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 18.dp),
    ) {
        ServiceInlineIcon(service = service, size = 34.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                color = Color(0xFFB4C2BA),
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = arrowColor,
            modifier = Modifier.size(24.dp),
        )
    }
}
