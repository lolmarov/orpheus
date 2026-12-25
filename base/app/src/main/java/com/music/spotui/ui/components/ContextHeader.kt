package com.music.spotui.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.PlaylistMember
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.downloadKeyOf
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.screens.ExplicitBadge
import com.music.spotui.ui.screens.LikeButton
import com.music.spotui.ui.screens.TrackOrder
import com.music.spotui.ui.screens.TrackSort
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone

/**
 * Immutable UI state for [ContextHeader], unifying offline download metrics,
 * mode-specific action visibility rules, and playback/sort state behind a narrow seam.
 */
data class ContextHeaderState(
    val page: ContextPageModel,
    val appMode: AppMode,
    val isYtm: Boolean,
    val isLiked: Boolean,
    val trackCount: Int,
    val downloadedCount: Int,
    val unavailableCount: Int = 0,
    val totalDownloadable: Int,
    val downloadKeys: List<String>,
    val downloadBusy: Boolean,
    val listKeptOffline: Boolean,
    val preferOffline: Boolean,
    val onlineAvailable: Boolean,
    val playingThisContext: Boolean,
    val searchActive: Boolean,
    val canAddSongs: Boolean,
    val canSearch: Boolean,
    val showSaveHeart: Boolean,
    val isSaved: Boolean,
    val showDeleteDownloads: Boolean,
    val showMoreMenu: Boolean,
    val showShuffle: Boolean,
    val showSort: Boolean,
    val showMoveReorder: Boolean,
    val showModePill: Boolean,
    val moving: Boolean,
    val shuffleActive: Boolean,
    val smartShuffleActive: Boolean,
    val sort: TrackOrder,
    val members: List<PlaylistMember>,
    val tint: Color = Color(0xFF3A3A3A),
) {
    companion object {
        fun uniqueDownloadableTracks(tracks: List<SongsModel>): List<SongsModel> =
            tracks.filter { it.playable && !it.isEpisode && downloadKeyOf(it).isNotBlank() }.distinctBy(::downloadKeyOf)

        data class DownloadAggregation(
            val downloadKeys: List<String> = emptyList(),
            val downloadedCount: Int = 0,
            val unavailableCount: Int = 0,
            val totalDownloadable: Int = 0,
            val downloadBusy: Boolean = false,
        )

        fun computeDownloadAggregation(
            uniqueDownloadable: List<SongsModel>,
            isTrackDownloaded: (SongsModel) -> Boolean,
            trackStatus: (String) -> OfflineStatus?,
        ): DownloadAggregation {
            val keys = ArrayList<String>(uniqueDownloadable.size)
            var downloaded = 0
            var unavailable = 0
            var busy = false
            for (song in uniqueDownloadable) {
                val key = downloadKeyOf(song)
                keys += key
                val isDl = isTrackDownloaded(song)
                val status = trackStatus(key)
                if (isDl) {
                    downloaded++
                } else if (status == OfflineStatus.Unavailable) {
                    unavailable++
                }
                if (!busy && (status == OfflineStatus.Queued || status is OfflineStatus.Downloading)) {
                    busy = true
                }
            }
            return DownloadAggregation(
                downloadKeys = keys,
                downloadedCount = downloaded,
                unavailableCount = unavailable,
                totalDownloadable = keys.size,
                downloadBusy = busy,
            )
        }

        fun build(
            page: ContextPageModel,
            appMode: AppMode,
            visibleTrackCount: Int = page.tracks.size,
            editableContext: Boolean = false,
            ownPlaylist: Boolean = false,
            isSaved: Boolean = false,
            preferOffline: Boolean = false,
            onlineAvailable: Boolean = true,
            playingThisContext: Boolean = false,
            searchActive: Boolean = false,
            canMove: Boolean = false,
            moving: Boolean = false,
            shuffleActive: Boolean = false,
            smartShuffleActive: Boolean = false,
            sort: TrackOrder = TrackOrder(),
            members: List<PlaylistMember> = emptyList(),
            listKeptOffline: Boolean = false,
            tint: Color = Color(0xFF3A3A3A),
            uniqueDownloadable: List<SongsModel> = uniqueDownloadableTracks(page.tracks),
            isTrackDownloaded: (SongsModel) -> Boolean = { false },
            trackStatus: (String) -> OfflineStatus? = { null },
            precomputedAggregation: DownloadAggregation? = null,
        ): ContextHeaderState {
            val isYtm = page.uri.startsWith("ytmusic:")
            val isLiked = page.type == "liked" || page.type == "liked-artist" || page.type == "liked-ytm"
            val isDownloads = page.type == "downloads"
            val isPlaylist = page.type == "playlist"
            val isAlbum = page.type == "album"
            val isHub = appMode == AppMode.HUB
            val findable = page.type == "liked" || isPlaylist || isDownloads

            val aggregation = precomputedAggregation ?: computeDownloadAggregation(
                uniqueDownloadable = uniqueDownloadable,
                isTrackDownloaded = isTrackDownloaded,
                trackStatus = trackStatus,
            )
            val downloadKeys = aggregation.downloadKeys
            val downloadedCount = aggregation.downloadedCount
            val unavailableCount = aggregation.unavailableCount
            val downloadBusy = aggregation.downloadBusy

            val canAddSongs = isPlaylist && editableContext && !page.isBlend
            val canSearch = findable && visibleTrackCount > 0
            val showSaveHeart = !isLiked && !isDownloads && !(isPlaylist && ownPlaylist)
            val showDeleteDownloads = if (isDownloads) {
                false
            } else if (isHub) {
                downloadedCount > 0 || listKeptOffline
            } else {
                downloadedCount > 0
            }
            // Hub Cinema strictly omits ⋮ on «Любимые треки» and «Скачанное» as well as Sort.
            val showMoreMenu = if (isDownloads) {
                false
            } else if (isHub) {
                isPlaylist || isAlbum
            } else {
                isPlaylist || isAlbum || page.type == "liked" || page.type == "liked-artist"
            }

            return ContextHeaderState(
                page = page,
                appMode = appMode,
                isYtm = isYtm,
                isLiked = isLiked,
                trackCount = visibleTrackCount,
                downloadedCount = downloadedCount,
                unavailableCount = unavailableCount,
                totalDownloadable = aggregation.totalDownloadable,
                downloadKeys = downloadKeys,
                downloadBusy = downloadBusy,
                listKeptOffline = listKeptOffline,
                preferOffline = preferOffline,
                onlineAvailable = onlineAvailable,
                playingThisContext = playingThisContext,
                searchActive = searchActive,
                canAddSongs = canAddSongs,
                canSearch = canSearch,
                showSaveHeart = showSaveHeart,
                isSaved = isSaved,
                showDeleteDownloads = showDeleteDownloads,
                showMoreMenu = showMoreMenu,
                showShuffle = !isHub || isDownloads,
                showSort = !isHub && canSearch,
                showMoveReorder = !isHub && !isYtm && !isDownloads && canMove,
                showModePill = !isDownloads && (isHub || isPlaylist || isAlbum || page.type == "liked" || page.type == "liked-artist"),
                moving = moving,
                shuffleActive = shuffleActive,
                smartShuffleActive = smartShuffleActive,
                sort = sort,
                members = members,
                tint = tint,
            )
        }
    }
}

/** Callback bundle for [ContextHeader] and [HubCinemaPlaylistHeader]. */
data class ContextHeaderActions(
    val onBack: () -> Unit = {},
    val onToggleOffline: (Boolean) -> Unit = {},
    val onPlayPause: () -> Unit = {},
    val onDownloadClick: () -> Unit = {},
    val onDeleteDownloadsClick: () -> Unit = {},
    val onSearchClick: () -> Unit = {},
    val onAddSongsClick: () -> Unit = {},
    val onSaveClick: () -> Unit = {},
    val onMoreClick: () -> Unit = {},
    val onShuffleClick: () -> Unit = {},
    val onSortChange: (TrackOrder) -> Unit = {},
    val onToggleMove: () -> Unit = {},
    val onMembersClick: () -> Unit = {},
    val onOwnerClick: () -> Unit = {},
)

/**
 * Unified entry point for context (playlist / album / liked) headers.
 * Keeps `AppMode.HUB` (Full-Bleed Cinema) visually separate from native Spotify and YTM headers.
 */
@Composable
fun ContextHeader(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
) {
    if (state.appMode == AppMode.HUB) {
        HubCinemaPlaylistHeader(state = state, actions = actions)
    } else {
        NativeContextHeader(state = state, actions = actions)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun NativeContextHeader(
    state: ContextHeaderState,
    actions: ContextHeaderActions,
) {
    val p = state.page
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(headerTint(state.tint, 0.25f), AppBackground)))
            .statusBarsPadding(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(12.dp)
                .wideClickable { actions.onBack() }
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f)),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.accessibility_navigate_back),
                tint = AppText,
            )
        }

        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
            if (p.type == "liked" || p.type == "liked-artist") {
                LikedCover(
                    Modifier
                        .fillMaxWidth(0.66f)
                        .aspectRatio(1f)
                        .shadow(16.dp, RoundedCornerShape(4.dp)),
                )
            } else {
                GlideImage(
                    transition = CrossFade,
                    model = p.coverUri,
                    contentDescription = "",
                    contentScale = ContentScale.Crop,
                    // No cover at all (a new playlist): the app's own image, not an empty square.
                    failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .fillMaxWidth(0.66f)
                        .aspectRatio(1f)
                        .shadow(16.dp, RoundedCornerShape(4.dp))
                        .clip(RoundedCornerShape(4.dp)),
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            FitText(p.name, fontSize = 26.sp, minSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            if (p.description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    rememberLinkedText(p.description, AppAccent),
                    color = AppText.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val crew = state.members
            if (crew.size > 1) {
                // Collaborative: everyone who adds to it, as the official app shows them.
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.pressable(0.96f) { actions.onMembersClick() },
                ) {
                    Box(Modifier.width((24 + 16 * (crew.size.coerceAtMost(4) - 1)).dp).height(24.dp)) {
                        crew.take(4).forEachIndexed { n, m ->
                            Box(
                                Modifier
                                    .padding(start = (16 * n).dp)
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(tone(0xFF121212))
                                    .padding(1.dp),
                            ) {
                                ProfileAvatar(m.imageUrl, m.name, 22.dp)
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (crew.size <= 2) crew.joinToString(", ") { it.name }
                        else stringResource(R.string.playlist_members_more, crew.first().name, crew.size - 1),
                        color = AppText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (p.ownerName.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.pressable(0.96f) { actions.onOwnerClick() },
                ) {
                    if (p.ownerAvatar.isNotBlank()) {
                        GlideImage(
                            transition = CrossFade,
                            model = p.ownerAvatar,
                            contentDescription = "",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(24.dp).clip(CircleShape),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        p.ownerName,
                        color = AppText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (p.metaLine.isNotBlank() || p.explicit) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (p.explicit && p.type == "album") {
                        ExplicitBadge()
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(p.metaLine, color = AppText.copy(alpha = 0.7f), fontSize = 13.sp)
                }
            }
        }

        // Action row: save, shuffle, big green play.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        ) {
            if (state.isYtm) {
                // Screens 17 & 18 (DESIGN.md): unified soft matte action capsule #141824 without neon borders.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF141824))
                        .padding(horizontal = 8.dp),
                ) {
                    Box(Modifier.padding(horizontal = 6.dp)) {
                        DownloadToggleButton(
                            busy = state.downloadBusy,
                            downloaded = state.downloadedCount,
                            total = state.totalDownloadable,
                            onClick = actions.onDownloadClick,
                        )
                    }
                    if (state.showDeleteDownloads) {
                        Box(Modifier.width(1.dp).height(20.dp).background(Color(0xFF22293D)))
                        Box(Modifier.padding(horizontal = 6.dp)) {
                            DeleteDownloadsButton(onClick = actions.onDeleteDownloadsClick)
                        }
                    }
                    if (state.canAddSongs) {
                        Box(Modifier.width(1.dp).height(20.dp).background(Color(0xFF22293D)))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(34.dp).pressable(0.9f) { actions.onAddSongsClick() },
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = stringResource(R.string.add_songs_title),
                                tint = AppText,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (state.canSearch) {
                        Box(Modifier.width(1.dp).height(20.dp).background(Color(0xFF22293D)))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(34.dp).pressable(0.9f) { actions.onSearchClick() },
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(R.string.find_in_context_edit_text_playlist_hint),
                                tint = if (state.searchActive) AppAccent else AppText.copy(alpha = 0.85f),
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
                if (state.showSort) {
                    Spacer(Modifier.width(10.dp))
                    TrackSortButton(state.sort, actions.onSortChange)
                }
                if (state.showMoreMenu) {
                    Spacer(Modifier.width(10.dp))
                    Icon(
                        Icons.Default.MoreVert,
                        stringResource(R.string.content_description_context_menu),
                        tint = AppText.copy(alpha = 0.8f),
                        modifier = Modifier.size(24.dp).pressable(0.9f) { actions.onMoreClick() },
                    )
                }
            } else {
                // Classic Spotify action row
                if (state.canAddSongs) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(AppText.copy(alpha = 0.12f))
                            .pressable(0.9f) { actions.onAddSongsClick() },
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.add_songs_title),
                            tint = AppText,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(Modifier.width(20.dp))
                }
                if (state.showSaveHeart) {
                    LikeButton(liked = state.isSaved, size = 28.dp) { actions.onSaveClick() }
                    Spacer(Modifier.width(20.dp))
                }
                DownloadToggleButton(
                    busy = state.downloadBusy,
                    downloaded = state.downloadedCount,
                    total = state.totalDownloadable,
                    onClick = actions.onDownloadClick,
                )
                if (state.showDeleteDownloads) {
                    Spacer(Modifier.width(12.dp))
                    DeleteDownloadsButton(onClick = actions.onDeleteDownloadsClick)
                }
                if (state.showMoreMenu) {
                    Spacer(Modifier.width(16.dp))
                    Icon(
                        Icons.Default.MoreVert,
                        stringResource(R.string.content_description_context_menu),
                        tint = AppText.copy(alpha = 0.8f),
                        modifier = Modifier.size(26.dp).pressable(0.9f) { actions.onMoreClick() },
                    )
                }
                if (state.showSort) {
                    Spacer(Modifier.width(16.dp))
                    TrackSortButton(state.sort, actions.onSortChange)
                }
                if (state.showMoveReorder) {
                    Spacer(Modifier.width(16.dp))
                    Icon(
                        Icons.Default.DragHandle,
                        contentDescription = stringResource(if (state.moving) R.string.done else R.string.edit_playlist_items_move_chip),
                        tint = if (state.moving) AppAccent else AppText.copy(alpha = 0.8f),
                        modifier = Modifier.size(26.dp).pressable(0.9f) { actions.onToggleMove() },
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            if (state.showShuffle) {
                val smart = state.smartShuffleActive
                val shuffleLit = state.shuffleActive || smart
                val shuffleTint by animateColorAsState(
                    if (shuffleLit) AppAccent else AppText.copy(alpha = 0.8f),
                    if (rememberReduceMotion()) snap() else tween(Motion.FADE_MS),
                    label = "shuffleTint",
                )
                val shuffleDot by animateFloatAsState(
                    if (shuffleLit) 1f else 0f,
                    if (rememberReduceMotion()) snap() else tween(Motion.FADE_MS),
                    label = "shuffleDot",
                )
                Box {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_shuffle),
                        contentDescription = stringResource(if (smart) R.string.smart_shuffle_title else R.string.play_mode_item_shuffle_title),
                        tint = shuffleTint,
                        modifier = Modifier
                            .size(26.dp)
                            .drawWithContent {
                                drawContent()
                                if (shuffleDot > 0f) {
                                    drawCircle(
                                        AppAccent.copy(alpha = shuffleDot),
                                        radius = 2.dp.toPx(),
                                        center = Offset(size.width / 2, size.height + 7.dp.toPx()),
                                    )
                                }
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { actions.onShuffleClick() },
                    )
                    if (smart) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = AppAccent,
                            modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp).size(11.dp),
                        )
                    }
                }
                Spacer(Modifier.width(20.dp))
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .pressable(pressedScale = 0.92f) { actions.onPlayPause() }
                    .clip(CircleShape)
                    .background(AppAccent),
            ) {
                PlayPauseIcon(
                    playing = state.playingThisContext,
                    contentDescription = if (state.playingThisContext) {
                        stringResource(R.string.content_description_pause_button)
                    } else {
                        stringResource(R.string.content_description_play_button)
                    },
                    tint = Color.Black,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        if (state.showModePill) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
            ) {
                PlaylistModePill(
                    preferOffline = state.preferOffline,
                    onlineAvailable = state.onlineAvailable,
                    useSoftMatte = state.isYtm,
                    onSelect = actions.onToggleOffline,
                )
            }
        }
    }
}

/** The Liked Songs artwork: purple-to-blue gradient with a white heart. */
@Composable
private fun LikedCover(modifier: Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))),
    ) {
        Icon(
            Icons.Default.Favorite,
            contentDescription = null,
            tint = AppText,
            modifier = Modifier.fillMaxWidth(0.4f).aspectRatio(1f),
        )
    }
}

/** Spotify's sort menu: picking the sort already chosen flips its direction (the arrow shows it). */
@Composable
private fun TrackSortButton(sort: TrackOrder, onSort: (TrackOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Icon(
            Icons.Default.SwapVert,
            contentDescription = stringResource(R.string.filter_and_sort_sort_section_title),
            tint = if (sort.isCustom) AppText.copy(alpha = 0.8f) else AppAccent,
            modifier = Modifier.size(26.dp).pressable(0.9f) { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = tone(0xFF282828)) {
            Text(
                stringResource(R.string.filter_and_sort_sort_section_title),
                color = AppMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            TrackSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.label), color = if (option == sort.sort) AppAccent else AppText) },
                    trailingIcon = if (option == sort.sort) {
                        {
                            Icon(
                                if (sort.reversed) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                contentDescription = null,
                                tint = AppAccent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else null,
                    onClick = {
                        open = false
                        onSort(if (option == sort.sort) sort.copy(reversed = !sort.reversed) else TrackOrder(option))
                    },
                )
            }
        }
    }
}
