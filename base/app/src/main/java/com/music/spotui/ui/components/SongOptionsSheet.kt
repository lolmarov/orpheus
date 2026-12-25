package com.music.spotui.ui.components

import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted

import app.myspoti.engine.R

import androidx.compose.ui.res.stringResource

import android.content.Context
import android.os.SystemClock
import android.text.format.Formatter
import android.widget.Toast
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.OndemandVideo
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.ThumbDownOffAlt
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.CrossServiceSearchBridge
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.navigateTopLevelTab
import app.myspoti.api.best
import app.myspoti.ytmusic.YtmParse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Nocturnal Hub sheet surface (#14121B) in Hub mode; original Spotify grey (#282828) in Spotify mode. */
internal fun hubSheetColor(mode: AppMode = AppModePref.mode): Color =
    if (mode == AppMode.HUB) Color(0xFF14121B) else tone(0xFF282828)

internal data class TrackMenuCapabilities(
    val isYtm: Boolean,
    val ytmVideoId: String,
    val canonicalUri: String,
    val artistLookupTrackId: String,
    val extensionUri: String,
    val useYtmRadio: Boolean,
    val useSpotifyRadio: Boolean,
    val showSpotifyCredits: Boolean,
    val showSpotifyTasteActions: Boolean,
)

internal fun resolveTrackMenuCapabilities(
    song: SongsModel,
    spotifyConnected: Boolean,
    isRadio: Boolean,
): TrackMenuCapabilities {
    val url = song.url.trim()
    val rawSpId = song.spotifyTrackId.trim()
    val isEpisode = url.startsWith("episode:") || url.startsWith("spotify:episode:")
    val isYtm = !isEpisode && (
        url.startsWith("ytmusic:track:") ||
            url.startsWith("ytmusic:video:") ||
            rawSpId.startsWith("ytm:")
        )
    val ytmVideoId = when {
        !isYtm -> ""
        url.startsWith("ytmusic:track:") -> url.removePrefix("ytmusic:track:").substringBefore('|').trim()
        url.startsWith("ytmusic:video:") -> url.removePrefix("ytmusic:video:").substringBefore('|').trim()
        rawSpId.startsWith("ytm:") -> rawSpId.removePrefix("ytm:").substringBefore('|').trim()
        else -> ""
    }
    val spotifyId = when {
        isEpisode || isYtm -> ""
        rawSpId.isNotBlank() -> rawSpId
        url.startsWith("spotify:track:") -> url.removePrefix("spotify:track:").substringBefore('?').trim()
        else -> ""
    }
    val canonicalUri = when {
        isEpisode -> ""
        isYtm && ytmVideoId.isNotBlank() -> "ytmusic:track:$ytmVideoId"
        spotifyId.isNotBlank() -> "spotify:track:$spotifyId"
        else -> ""
    }
    val isSpotifyTrack = !isEpisode && !isYtm && spotifyId.isNotBlank()
    return TrackMenuCapabilities(
        isYtm = isYtm,
        ytmVideoId = ytmVideoId,
        canonicalUri = canonicalUri,
        artistLookupTrackId = if (isYtm && ytmVideoId.isNotBlank()) "ytmusic:track:$ytmVideoId" else spotifyId,
        extensionUri = canonicalUri,
        useYtmRadio = !isRadio && isYtm && ytmVideoId.isNotBlank(),
        useSpotifyRadio = !isRadio && isSpotifyTrack && spotifyConnected,
        showSpotifyCredits = !isRadio && isSpotifyTrack && spotifyConnected,
        showSpotifyTasteActions = !isRadio && isSpotifyTrack && spotifyConnected,
    )
}

internal data class OfflineProvenanceExplanation(
    val headline: String,
    val detailLines: List<String>,
    val isUnknownLegacy: Boolean,
)

internal fun describeOfflineProvenance(
    track: com.music.spotui.data.offline.OfflineTrack,
    collections: Collection<com.music.spotui.data.offline.OfflineCollection>,
    hasSingle: Boolean,
    formattedSize: String = "",
    formattedDate: String = "",
): OfflineProvenanceExplanation {
    val normId = com.music.spotui.data.offline.OfflineStore.canonicalTrackKey(track.trackId)
    val matchingLists = collections.filter { c ->
        normId in c.trackIds || normId in (c.pendingSnapshot?.trackIds ?: emptySet())
    }
    val origin = track.originReason
    val isUnknownLegacy = origin == com.music.spotui.data.offline.OfflineOriginReason.UNKNOWN &&
        matchingLists.isEmpty() &&
        !hasSingle

    if (isUnknownLegacy) {
        val details = buildList {
            add("Файл присутствует на устройстве без сохранённой привязки к списку или отдельной загрузке.")
            val meta = listOfNotNull(
                track.actualCodecLabel.takeIf { it.isNotBlank() },
                formattedSize.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (meta.isNotBlank()) add("Формат: $meta")
            if (formattedDate.isNotBlank()) add("Сохранено: $formattedDate")
        }
        return OfflineProvenanceExplanation(
            headline = "Источник не установлен",
            detailLines = details,
            isUnknownLegacy = true,
        )
    }

    val headline = when (origin) {
        com.music.spotui.data.offline.OfflineOriginReason.SINGLE -> "Отдельная загрузка"
        com.music.spotui.data.offline.OfflineOriginReason.PLAYLIST -> "Загрузка списка"
        com.music.spotui.data.offline.OfflineOriginReason.REFRESH -> "Обновление закреплённого списка"
        com.music.spotui.data.offline.OfflineOriginReason.RETRY -> "Повторная загрузка"
        com.music.spotui.data.offline.OfflineOriginReason.RESTORE -> "Восстановление очереди после запуска"
        com.music.spotui.data.offline.OfflineOriginReason.QUALITY_UPGRADE -> "Обновление качества до FLAC"
        com.music.spotui.data.offline.OfflineOriginReason.UNKNOWN ->
            if (matchingLists.isNotEmpty()) "Связано со списком" else "Отдельная загрузка"
    }

    val details = buildList {
        if (matchingLists.isNotEmpty()) {
            val listSummary = matchingLists.joinToString(", ") { c ->
                val base = c.name.ifBlank { c.uri }
                if (c.stopped) "$base (остановлен)" else base
            }
            add("Списки: $listSummary")
        } else if (track.originOwnerKey.isNotBlank() && track.originOwnerKey != "single" && track.originOwnerKey != "upgrade") {
            add("Инициатор: ${track.originOwnerKey}")
        }
        if (hasSingle) {
            add("Закреплён как отдельный трек")
        }
        val meta = listOfNotNull(
            track.actualCodecLabel.takeIf { it.isNotBlank() },
            formattedSize.takeIf { it.isNotBlank() },
            track.source.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        if (meta.isNotBlank()) add("Файл: $meta")
        if (track.originResult.isNotBlank()) add("Результат: ${track.originResult}")
        if (formattedDate.isNotBlank()) add("Время сохранения: $formattedDate")
    }
    return OfflineProvenanceExplanation(
        headline = headline,
        detailLines = details,
        isUnknownLegacy = false,
    )
}

internal fun parseYtmUpNextTracks(
    seedVideoId: String,
    nextJson: JsonElement,
    limit: Int = 25,
): List<DualTrackItem> {
    val cleanSeed = seedVideoId.removePrefix("ytmusic:track:").substringBefore('|').trim()
    val panels = YtmParse.deep(nextJson, "playlistPanelVideoRenderer")
    val seen = HashSet<String>().apply { if (cleanSeed.isNotBlank()) add(cleanSeed) }
    val out = ArrayList<DualTrackItem>(minOf(limit, panels.size))
    for (r in panels) {
        val vid = (r["videoId"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (vid.isBlank() || !seen.add(vid)) continue
        val title = YtmParse.text(r["title"] as? JsonObject)?.trim().orEmpty()
        if (title.isBlank()) continue
        val byline = r["longBylineText"] as? JsonObject
        val bylineRuns = (byline?.get("runs") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val artist = bylineRuns.firstOrNull()?.let { (it["text"] as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val durationMs = YtmParse.lengthMs(YtmParse.text(r["lengthText"] as? JsonObject)) ?: 0L
        val imgs = YtmParse.images(r["thumbnail"] as? JsonObject)
        val cover = app.myspoti.api.resolveYtmCoverUri(imgs.best(300)?.url ?: imgs.firstOrNull()?.url.orEmpty(), "ytmusic:track:$vid")
        out += DualTrackItem(
            id = vid,
            uri = "ytmusic:track:$vid",
            title = title,
            artist = artist,
            coverUri = cover,
            durationMs = durationMs,
            service = ServiceSource.YTM,
            playUrl = "ytmusic:track:$vid",
        )
        if (out.size >= limit) break
    }
    return out
}

internal fun isSystemEqAvailableForMenu(
    controllerAttached: Boolean = com.music.spotui.di.SystemEqBridge.controller.isAttached,
    controllerEnabled: Boolean = com.music.spotui.di.SystemEqBridge.controller.isEnabled,
    eqEnabled: Boolean = com.music.spotui.data.preferences.EqualizerPref.enabled,
    loudnessNorm: Boolean = com.music.spotui.di.LoudnessNorm.enabled,
    hasFlatTuning: Boolean = com.music.spotui.di.Equalizer.current?.flat != false,
    queryHasDynamicsProcessing: () -> Boolean = {
        runCatching {
            android.media.audiofx.AudioEffect.queryEffects()
                ?.any { it.type == android.media.audiofx.AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING } == true
        }.getOrDefault(false)
    },
): Boolean {
    if (controllerAttached || controllerEnabled) return true
    val shouldBeAttached = (eqEnabled && !hasFlatTuning) || loudnessNorm
    if (shouldBeAttached && !controllerAttached) return false
    return queryHasDynamicsProcessing()
}

internal fun shouldShowEqualizerShortcut(
    nowPlaying: Boolean,
    localPlayerActive: Boolean,
    systemEqAvailable: Boolean,
): Boolean = nowPlaying && (localPlayerActive || systemEqAvailable)

private val MenuSheetColor: androidx.compose.ui.graphics.Color get() = hubSheetColor()
private val MenuIconColor: androidx.compose.ui.graphics.Color get() = AppMuted
private val MenuGreen: Color get() = com.music.spotui.ui.theme.AppAccent

/**
 * The track menu, one for the whole app (long press on a track, ⋮ in the player),
 * with the official app's wording and order: like, add to a playlist, play next,
 * add to queue, album, artist, share; plus queue and sleep timer for the track
 * that is playing.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun SongOptionsSheet(
    song: SongsModel,
    navController: NavController,
    context: Context,
    onDismiss: () -> Unit,
    nowPlaying: Boolean = false,
    onOpenQueue: (() -> Unit)? = null,
    // Removing a track only makes sense where it is listed in a playlist: the screen that
    // owns that playlist passes this, and handles the write plus its undo (it has the list).
    onRemoveFromPlaylist: (() -> Unit)? = null,
    // The playlist the track is shown in, so the "Add to another playlist" picker can hide it.
    currentPlaylistId: String? = null,
) {
    val playerViewModel: com.music.spotui.ui.viewmodel.PlayerViewModel =
        androidx.lifecycle.viewmodel.compose.viewModel()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accountStatus by AccountRepository.status.collectAsState()
    val isRadio = nowPlaying && com.music.spotui.radio.RadioPlayer.current() != null
    val caps = remember(song, accountStatus.spotifyConnected, isRadio) {
        resolveTrackMenuCapabilities(song, accountStatus.spotifyConnected, isRadio)
    }
    val isYtm = caps.isYtm
    val ytmVideoId = caps.ytmVideoId
    val hasId = caps.canonicalUri.isNotBlank()
    val liked = if (isYtm && ytmVideoId.isNotBlank()) com.music.spotui.di.rememberSaved("ytmusic:track:$ytmVideoId")
    else com.music.spotui.di.rememberTrackSaved(if (!isYtm && caps.canonicalUri.startsWith("spotify:track:")) caps.canonicalUri.removePrefix("spotify:track:") else "")
    var showSavedIn by remember { mutableStateOf(false) }
    var showAddTo by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showCredits by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showNerd by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var showWhyHere by remember { mutableStateOf<com.music.spotui.data.offline.OfflineTrack?>(null) }
    if (showNerd) {
        StatsForNerdsSheet(onDismiss = { showNerd = false; onDismiss() })
        return
    }
    if (showQuality) {
        QualitySheet(onDismiss = { showQuality = false; onDismiss() })
        return
    }
    if (showCredits) {
        CreditsSheet(song = song, onDismiss = { showCredits = false; onDismiss() })
        return
    }
    if (showSpeed) {
        SpeedSheet(onDismiss = { showSpeed = false; onDismiss() })
        return
    }
    if (showSavedIn) {
        SavedInSheet(song = song, context = context, onDismiss = { showSavedIn = false; onDismiss() })
        return
    }
    if (showAddTo) {
        AddToPlaylistSheet(song = song, context = context, onDismiss = { showAddTo = false; onDismiss() }, excludePlaylistId = currentPlaylistId)
        return
    }
    if (showSleep) {
        SongOptionsSleepTimerSheet(onDismiss = { showSleep = false; onDismiss() })
        return
    }
    showWhyHere?.let { dlTrack ->
        WhyHereSheet(track = dlTrack, context = context, onDismiss = { showWhyHere = null })
        return
    }
    // An episode is keyed by its url ("episode:<id>") and has no track id: the Download row
    // (and only it) follows that key, everything else in this menu stays on the track id.
    val episodeKey = com.music.spotui.data.offline.episodeKeyOf(song)
    val downloadKey = com.music.spotui.data.offline.downloadKeyOf(song)
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MenuSheetColor,
    ) {
        Column(modifier = Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 16.dp),
            ) {
                GlideImage(
                    transition = CrossFade,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
                    model = song.coverUri,
                    contentScale = ContentScale.Crop,
                    contentDescription = "",
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(song.title, color = AppText, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.singer, color = MenuIconColor, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = tone(0xFF3E3E3E), thickness = 0.5.dp)
            Spacer(Modifier.height(8.dp))

            MenuRow(
                icon = if (liked) null else Icons.Outlined.AddCircleOutline,
                label = stringResource(if (liked) R.string.collection_liked_songs_title else R.string.aligned_curation_context_menu_item_add_to_liked_songs),
                enabled = hasId,
                leading = if (liked) ({ LikedBadge() }) else null,
            ) {
                if (isYtm) {
                    com.music.spotui.data.repository.DualCatalogService.setYtmTrackLiked(
                        videoId = ytmVideoId,
                        title = song.title,
                        artist = song.singer,
                        durationMs = song.durationMs.toLong(),
                        liked = !liked,
                    )
                } else {
                    SongPlayer.setTrackSaved(song.spotifyTrackId, !liked)
                }
                toast(context.getString(if (liked) R.string.snackbar_removed_from_liked_songs else R.string.snackbar_added_to_liked_songs))
                onDismiss()
            }
            if (!isYtm) {
                MenuRow(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.context_menu_add_to_playlist), enabled = hasId) { showSavedIn = true }
            }
            // Service-scoped playlist picker (works for Spotify, YTM, downloaded track, clip, and AI DJ).
            val addPlaylistLabel = if (isYtm && currentPlaylistId == null) {
                stringResource(R.string.context_menu_add_to_playlist)
            } else {
                stringResource(R.string.context_menu_add_to_another_playlist)
            }
            MenuRow(Icons.AutoMirrored.Filled.PlaylistAdd, addPlaylistLabel, enabled = hasId) { showAddTo = true }
            // Only where a playlist is on screen (A11): the row disappears at once, the
            // screen tells the user and offers Undo.
            if (onRemoveFromPlaylist != null) {
                MenuRow(Icons.Outlined.Delete, stringResource(R.string.context_menu_remove_from_playlist), enabled = hasId) {
                    onDismiss()
                    onRemoveFromPlaylist()
                }
            }
            if (!nowPlaying) {
                MenuRow(Icons.AutoMirrored.Filled.PlaylistPlay, stringResource(R.string.context_menu_play_next), enabled = hasId) {
                    if (playerViewModel.playNext(song)) {
                        com.music.spotui.di.Haptics.confirm()
                        toast(context.getString(R.string.context_menu_play_next))
                    }
                    onDismiss()
                }
                MenuRow(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.context_menu_add_to_queue), enabled = hasId) {
                    if (playerViewModel.addToQueue(song)) {
                        com.music.spotui.di.Haptics.confirm()
                        toast(context.getString(R.string.snackbar_added_to_queue))
                    }
                    onDismiss()
                }
            } else if (onOpenQueue != null) {
                MenuRow(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.context_menu_go_to_queue), enabled = !isRadio) {
                    onDismiss()
                    onOpenQueue()
                }
            }
            // Only delete exact owned copies (NEVER delete files via fuzzy cross-catalog metadata match).
            val exactDownload = com.music.spotui.data.offline.OfflineStore.findExactDownloaded(song)
            val offline = when {
                exactDownload != null -> com.music.spotui.data.offline.OfflineStatus.Done
                downloadKey.isNotBlank() -> com.music.spotui.data.offline.OfflineStore.status[downloadKey]
                else -> null
            }
            when {
                offline == com.music.spotui.data.offline.OfflineStatus.Done && exactDownload != null -> {
                    MenuRow(
                        null, stringResource(R.string.context_menu_undownload),
                        leading = { DownloadBadge(offline, size = 22.dp) },
                    ) {
                        val gone = if (episodeKey != null) {
                            com.music.spotui.data.offline.PodcastDownloader.remove(downloadKey)
                            true
                        } else com.music.spotui.data.offline.OfflineCollections.removeSong(exactDownload.trackId)
                        toast(if (gone) context.getString(R.string.toast_undownload) else com.music.spotui.data.offline.OfflineCollections.keptMessage(context, exactDownload.trackId))
                        onDismiss()
                    }
                    MenuRow(Icons.Outlined.Info, "Почему здесь") {
                        showWhyHere = exactDownload
                    }
                }
                offline == com.music.spotui.data.offline.OfflineStatus.Queued ||
                    offline is com.music.spotui.data.offline.OfflineStatus.Downloading -> MenuRow(
                    null, stringResource(R.string.download_cancel),
                    leading = { DownloadBadge(offline, size = 22.dp) },
                ) {
                    if (episodeKey != null) com.music.spotui.data.offline.PodcastDownloader.cancel(downloadKey)
                    else com.music.spotui.data.offline.OfflineDownloader.cancel(downloadKey)
                    onDismiss()
                }
                // Enabled for episodes too: refused ones keep the error badge, and a tap tries
                // again (the audio URL is resolved at that moment, so a retry can succeed).
                else -> {
                    val isProblem = offline == com.music.spotui.data.offline.OfflineStatus.Failed ||
                        offline == com.music.spotui.data.offline.OfflineStatus.Unavailable
                    MenuRow(
                        Icons.Outlined.ArrowCircleDown,
                        stringResource(if (isProblem) R.string.download_retry else R.string.context_menu_download),
                        enabled = downloadKey.isNotBlank(),
                        leading = if (offline != null) ({ DownloadBadge(offline, size = 22.dp) }) else null,
                    ) {
                        if (episodeKey != null) {
                            // No quality dialog: it is the publisher's own file, encoded once.
                            com.music.spotui.data.offline.PodcastDownloader.enqueue(song)
                        } else if (isProblem) {
                            com.music.spotui.data.offline.OfflineDownloader.retry(downloadKey)
                            toast(context.getString(R.string.download_notification_downloading))
                        } else com.music.spotui.ui.components.DownloadAsk.start(context) { q ->
                            com.music.spotui.data.offline.OfflineCollections.downloadSong(song, q)
                            com.music.spotui.di.Haptics.confirm()
                            toast(context.getString(R.string.download_notification_downloading))
                        }
                        onDismiss()
                    }
                    if (isProblem && downloadKey.isNotBlank()) {
                        MenuRow(Icons.Outlined.Delete, "Убрать из списка ошибок") {
                            if (episodeKey != null) com.music.spotui.data.offline.PodcastDownloader.cancel(downloadKey)
                            else com.music.spotui.data.offline.OfflineDownloader.cancel(downloadKey)
                            onDismiss()
                        }
                    }
                }
            }
            if (caps.useYtmRadio || caps.useSpotifyRadio) {
                MenuRow(Icons.Outlined.Radio, stringResource(R.string.context_menu_go_to_song_radio), enabled = hasId) {
                    onDismiss()
                    if (caps.useYtmRadio) {
                        val seedTrack = DualCatalogService.toDualTrack(song)
                        app.myspoti.host.android.MyspotiRuntime.scope.launch(Dispatchers.IO) {
                            val upNext = runCatching {
                                parseYtmUpNextTracks(caps.ytmVideoId, YtmSessionManager.api.next(caps.ytmVideoId))
                            }.getOrDefault(emptyList())
                            withContext(Dispatchers.Main) {
                                if (upNext.isEmpty()) {
                                    toast(context.getString(R.string.song_radio_failed))
                                } else {
                                    val queue = listOf(seedTrack) + upNext
                                    YtmPlayback.playDualTrack(
                                        track = queue.first(),
                                        queue = queue,
                                        contextName = "${context.getString(R.string.context_menu_go_to_song_radio)} · ${song.title}",
                                        contextUri = "ytmusic:radio:${caps.ytmVideoId}",
                                    )
                                }
                            }
                        }
                    } else {
                        playerViewModel.goToSongRadio(song.spotifyTrackId, song.title,
                            navigate = { route -> navController.navigate(route) },
                            onFailed = { toast(context.getString(R.string.song_radio_failed)) })
                    }
                }
            }
            val canBrowseAlbum = !isRadio && (song.album.isNotBlank() || song.albumId.isNotBlank() || (caps.isYtm && caps.canonicalUri.isNotBlank()))
            MenuRow(Icons.Default.Album, stringResource(R.string.context_menu_browse_album), enabled = canBrowseAlbum) {
                onDismiss()
                if (caps.isYtm) {
                    val knownId = song.albumId.trim()
                    if (knownId.isNotBlank()) {
                        val ytmAlbumUri = if (knownId.startsWith("ytmusic:album:")) knownId else "ytmusic:album:$knownId"
                        navController.navigate(albumRoute(song.album, song.singer, ytmAlbumUri))
                    } else if (caps.canonicalUri.isNotBlank()) {
                        app.myspoti.host.android.MyspotiRuntime.scope.launch(Dispatchers.IO) {
                            val album = runCatching { YtmSessionManager.metadata.track(caps.canonicalUri).album }.getOrNull()
                            withContext(Dispatchers.Main) {
                                val uri = album?.uri?.takeIf { it.isNotBlank() }
                                if (uri != null) {
                                    navController.navigate(albumRoute(album.name.ifBlank { song.album }, song.singer, uri))
                                } else if (accountStatus.spotifyConnected && song.album.isNotBlank()) {
                                    navController.navigate(albumRoute(song.album, song.singer, ""))
                                } else {
                                    toast(context.getString(R.string.album_not_found))
                                }
                            }
                        }
                    }
                } else {
                    navController.navigate(albumRoute(song.album, song.singer, song.albumId))
                }
            }
            MenuRow(Icons.Outlined.Person, stringResource(R.string.context_menu_browse_artist), enabled = !isRadio && song.singer.isNotBlank()) {
                onDismiss()
                playerViewModel.goToArtist(caps.artistLookupTrackId, song.singer) { route -> navController.navigate(route) }
            }
            if (caps.showSpotifyCredits) {
                MenuRow(Icons.Outlined.Info, stringResource(R.string.track_credits), enabled = true) { showCredits = true }
            }
            // Taste profile & artist ban are Spotify-only endpoints: never fire them with empty/YTM URIs.
            if (caps.showSpotifyTasteActions) {
                val trackUri = caps.canonicalUri
                val excluded by androidx.compose.runtime.produceState<Boolean?>(null, trackUri) {
                    value = runCatching { app.myspoti.host.android.MyspotiRuntime.api.extras.isExcludedFromTaste(listOf(trackUri)).single() }.getOrNull()
                }
                MenuRow(Icons.Outlined.Block, stringResource(if (excluded == true) R.string.include_taste else R.string.exclude_taste), enabled = excluded != null) {
                    val exclude = excluded != true
                    app.myspoti.host.android.MyspotiRuntime.scope.launch {
                        runCatching { app.myspoti.host.android.MyspotiRuntime.api.extras.setExcludedFromTaste(trackUri, exclude) }
                    }
                    com.music.spotui.di.Haptics.confirm()
                    onDismiss()
                }
                val artistBan by androidx.compose.runtime.produceState<Pair<String, Boolean>?>(null, trackUri) {
                    val api = app.myspoti.host.android.MyspotiRuntime.api
                    value = runCatching {
                        val artist = api.catalog.track(trackUri).artists.first().uri
                        artist to api.extras.isArtistBanned(listOf(artist)).single()
                    }.getOrNull()
                }
                MenuRow(Icons.Outlined.Block, stringResource(if (artistBan?.second == true) R.string.artist_unban else R.string.artist_ban),
                    enabled = artistBan != null) {
                    val (artist, banned) = artistBan ?: return@MenuRow
                    app.myspoti.host.android.MyspotiRuntime.scope.launch {
                        runCatching { app.myspoti.host.android.MyspotiRuntime.api.extras.setArtistBanned(artist, !banned) }
                    }
                    toast(context.getString(if (banned) R.string.artist_unbanned else R.string.artist_banned, song.singer.substringBefore(",").trim()))
                    com.music.spotui.di.Haptics.confirm()
                    onDismiss()
                }
            }
            // An episode: in or out of Your Episodes.
            if (song.url.startsWith("episode:")) {
                val episodeUri = "spotify:episode:" + song.url.removePrefix("episode:")
                val saved by androidx.compose.runtime.produceState<Boolean?>(null, episodeUri) {
                    value = runCatching { app.myspoti.host.android.MyspotiRuntime.api.library.contains(listOf(episodeUri)).single() }.getOrNull()
                }
                MenuRow(Icons.Outlined.Bookmark, stringResource(if (saved == true) R.string.episode_unsave else R.string.episode_save), enabled = saved != null) {
                    val save = saved != true
                    app.myspoti.host.android.MyspotiRuntime.scope.launch {
                        runCatching { app.myspoti.host.android.MyspotiRuntime.api.podcasts.setEpisodeSaved(episodeUri, save) }
                    }
                    com.music.spotui.di.Haptics.confirm()
                    onDismiss()
                }
            }
            if (nowPlaying && song.url.startsWith("episode:")) {
                MenuRow(Icons.Outlined.Speed, stringResource(R.string.playback_speed)) { showSpeed = true }
            }
            // Equalizer works via ExoPlayer (LocalPlayer) or SystemEqBridge DynamicsProcessing (Spotify mode).
            val localActive = com.music.spotui.di.LocalPlayer.active.value
            val systemEqAvailable = remember(nowPlaying, localActive) {
                if (!nowPlaying || localActive) false else isSystemEqAvailableForMenu()
            }
            if (shouldShowEqualizerShortcut(nowPlaying, localActive, systemEqAvailable)) {
                MenuRow(Icons.Outlined.GraphicEq, stringResource(R.string.equalizer_title)) {
                    onDismiss()
                    navController.navigate(com.music.spotui.ui.navigation.Routes.Equalizer.route)
                }
            }
            if (AppModePref.mode == AppMode.HUB && hasId && !isRadio && !song.url.startsWith("episode:")) {
                val primaryArtist = song.singer.substringBefore(",").trim()
                val crossQuery = "${song.title} $primaryArtist".trim()
                if (!isYtm) {
                    MenuRow(
                        Icons.Outlined.OndemandVideo,
                        "Найти клип / открыть в YT Music",
                        enabled = crossQuery.isNotBlank(),
                    ) {
                        CrossServiceSearchBridge.requestSearch(crossQuery, ServiceSource.YTM)
                        if (nowPlaying) PlayerSheet.close()
                        onDismiss()
                        navController.navigateTopLevelTab(Routes.Search.route, saveState = true, restoreState = false)
                    }
                } else {
                    MenuRow(
                        Icons.Outlined.Search,
                        "Найти в Spotify",
                        enabled = crossQuery.isNotBlank(),
                    ) {
                        CrossServiceSearchBridge.requestSearch(crossQuery, ServiceSource.SPOTIFY)
                        if (nowPlaying) PlayerSheet.close()
                        onDismiss()
                        navController.navigateTopLevelTab(Routes.Search.route, saveState = true, restoreState = false)
                    }
                }
            }
            MenuRow(Icons.Outlined.Share, stringResource(R.string.context_menu_share), enabled = hasId || isRadio) {
                // A station has no Spotify uri: shared as plain text, never through a Spotify Code.
                if (isRadio) com.music.spotui.radio.RadioPlayer.share(context)
                else {
                    val shareUri = caps.canonicalUri.ifBlank {
                        if (isYtm) "ytmusic:track:$ytmVideoId" else "spotify:track:${song.spotifyTrackId}"
                    }
                    SpotifyCode.shareOrShowCode(context, ShareTarget(shareUri, song.title, song.singer, song.coverUri))
                }
                onDismiss()
            }
            if (nowPlaying) {
                val sleepEndsAt by SongPlayer.sleepEndsAt
                val active = sleepEndsAt != null
                var nowElapsedMs by remember(sleepEndsAt) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                LaunchedEffect(sleepEndsAt) {
                    val target = sleepEndsAt ?: return@LaunchedEffect
                    if (target < 0L) return@LaunchedEffect
                    while (true) {
                        nowElapsedMs = SystemClock.elapsedRealtime()
                        if (nowElapsedMs >= target) break
                        delay(1_000L)
                    }
                }
                val sleepChip = com.music.spotui.di.SleepTimerFormat.formatChipLabel(sleepEndsAt, nowElapsedMs)
                val sleepRowLabel = if (sleepChip != null) {
                    "${stringResource(R.string.context_menu_sleep_timer)} · $sleepChip"
                } else {
                    stringResource(R.string.context_menu_sleep_timer)
                }
                MenuRow(
                    Icons.Default.Bedtime,
                    sleepRowLabel,
                    tint = if (active) MenuGreen else MenuIconColor,
                ) { showSleep = true }
                // The source line of the player is turned off: its sheet is here instead.
                if (!com.music.spotui.data.preferences.PlayerSourceLinePref.shown) {
                    MenuRow(Icons.Outlined.GraphicEq, stringResource(R.string.quality_sheet_title)) { showQuality = true }
                }
                MenuRow(Icons.Outlined.Analytics, stringResource(R.string.nerd_title)) { showNerd = true }
            }
            // Entries from extensions (menu.items), after the app's own; each names its extension.
            if (caps.extensionUri.isNotBlank()) com.music.spotui.extensions.ExtensionMenuEntries(
                app.myspoti.extensions.Surface.TRACK_MENU, caps.extensionUri, song.title, song.singer, onDone = onDismiss,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun LikedBadge() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(24.dp).clip(CircleShape).background(MenuGreen),
    ) {
        Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun MenuRow(
    icon: ImageVector?,
    label: String,
    enabled: Boolean = true,
    tint: Color = MenuIconColor,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.4f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 16.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                leading != null -> leading()
                icon != null -> Icon(icon, contentDescription = null, tint = tint.copy(alpha = alpha), modifier = Modifier.size(24.dp))
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        Text(label, color = AppText.copy(alpha = alpha), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}


/** The track's credits (performers, writers, producers), as Spotify lists them. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CreditsSheet(song: SongsModel, onDismiss: () -> Unit) {
    val credits by androidx.compose.runtime.produceState<app.myspoti.api.Credits?>(null, song.spotifyTrackId) {
        value = if (song.spotifyTrackId.isBlank()) app.myspoti.api.Credits(emptyList())
        else runCatching { app.myspoti.host.android.MyspotiRuntime.api.extras.credits("spotify:track:${song.spotifyTrackId}") }
            .getOrDefault(app.myspoti.api.Credits(emptyList()))
    }
    LookSheet(onDismissRequest = onDismiss, containerColor = hubSheetColor(), sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.track_credits), color = AppText, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 8.dp))
            Text(song.title, color = AppMuted, fontSize = 14.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp))
            val roles = credits?.roles
            if (roles == null) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
            else roles.forEach { role ->
                Column(Modifier.padding(20.dp, 10.dp)) {
                    Text(role.artists.joinToString(", ") { it.name }, color = AppText, fontSize = 16.sp)
                    Text(role.role, color = AppMuted, fontSize = 13.sp)
                }
            }
            // What extensions add about the song (trackinfo.provide), under Spotify's credits.
            if (song.spotifyTrackId.isNotBlank()) {
                val info = androidx.compose.runtime.remember(song.spotifyTrackId) {
                    com.music.spotui.extensions.Extensions.trackInfo(song.spotifyTrackId, song.title, song.singer, song.album, song.durationMs.toLong(), song.coverUri)
                }
                com.music.spotui.extensions.ExtensionBlocks(
                    app.myspoti.extensions.Hook.TRACK_INFO, app.myspoti.extensions.Surface.TRACK_INFO, info.toJson(),
                    context = com.music.spotui.extensions.placeJson("track", info.uri, info.title, info.artist),
                )
            }
        }
    }
}

/** Podcast playback speed (Spotify refuses speed changes on music). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedSheet(onDismiss: () -> Unit) {
    LookSheet(onDismissRequest = onDismiss, containerColor = hubSheetColor()) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(stringResource(R.string.playback_speed), color = AppText, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 8.dp))
            listOf(0.5, 0.8, 1.0, 1.2, 1.5, 1.8, 2.0, 3.0).forEach { speed ->
                Text("${speed}×", color = AppText, fontSize = 16.sp,
                    modifier = Modifier.fillMaxWidth().clickable { SongPlayer.setSpeed(speed); onDismiss() }.padding(20.dp, 12.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongOptionsSleepTimerSheet(onDismiss: () -> Unit) {
    val endsAt by SongPlayer.sleepEndsAt
    val active = endsAt != null
    val endOfTrackSelected = endsAt == -1L
    var nowElapsedMs by remember(endsAt) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(endsAt) {
        val target = endsAt ?: return@LaunchedEffect
        if (target < 0L) return@LaunchedEffect
        while (true) {
            nowElapsedMs = SystemClock.elapsedRealtime()
            if (nowElapsedMs >= target) break
            delay(1_000L)
        }
    }
    val countdownLabel = com.music.spotui.di.SleepTimerFormat.formatChipLabel(endsAt, nowElapsedMs)
    LookSheet(onDismissRequest = onDismiss, containerColor = hubSheetColor()) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.context_menu_sleep_timer),
                color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (countdownLabel != null) {
                val statusText = if (endOfTrackSelected) {
                    "Активен: до конца текущего трека"
                } else {
                    "Осталось: $countdownLabel · выберите новый срок или отмените"
                }
                Text(
                    text = statusText,
                    color = MenuGreen,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            val endOfTrack = stringResource(R.string.context_menu_sleep_timer_end_of_track)
            val options = buildList {
                for (m in listOf(15, 30, 45)) add(stringResource(R.string.sleep_minutes, m) to m)
                add(stringResource(R.string.mute_chat_duration_one_hour) to 60)
                add(endOfTrack to 0)
            }
            options.forEach { (label, minutes) ->
                val isSelected = minutes == 0 && endOfTrackSelected
                Text(
                    label,
                    color = if (isSelected) MenuGreen else AppText,
                    fontSize = 16.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { SongPlayer.setSleepTimer(minutes); onDismiss() }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
            if (active) {
                Text(
                    stringResource(R.string.context_menu_sleep_timer_turn_off),
                    color = MenuGreen, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { SongPlayer.setSleepTimer(null); onDismiss() }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhyHereSheet(
    track: com.music.spotui.data.offline.OfflineTrack,
    context: Context,
    onDismiss: () -> Unit,
) {
    val sizeText = remember(track.bytes) {
        if (track.bytes > 0L) Formatter.formatShortFileSize(context, track.bytes) else ""
    }
    val dateText = remember(track.addedAt) {
        if (track.addedAt > 0L) {
            java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(track.addedAt))
        } else ""
    }
    val explanation = remember(track, sizeText, dateText) {
        describeOfflineProvenance(
            track = track,
            collections = com.music.spotui.data.offline.OfflineCollections.collections.values.toList(),
            hasSingle = com.music.spotui.data.offline.OfflineCollections.isSingle(track.trackId),
            formattedSize = sizeText,
            formattedDate = dateText,
        )
    }
    LookSheet(onDismissRequest = onDismiss, containerColor = hubSheetColor()) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("Почему здесь", color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(track.title, color = MenuIconColor, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Text(explanation.headline, color = AppText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            explanation.detailLines.forEach { line ->
                Text(line, color = MenuIconColor, fontSize = 13.5.sp, modifier = Modifier.padding(vertical = 2.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
