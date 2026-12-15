package com.music.spotui.ui.components

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.EditablePlaylist
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.ServicePlaylistItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

internal data class CreatePlaylistTarget(
    val service: ServiceSource,
    val trackId: String,
)

/**
 * Resolves the target service and clean track ID for creating a new playlist containing [song].
 * Returns null if the track has no valid ID or its owning service account is not connected.
 */
internal fun resolveCreatePlaylistTarget(
    song: SongsModel,
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
): CreatePlaylistTarget? {
    val service = DualCatalogService.serviceOf(song)
    val trackId = DualCatalogService.trackIdOf(song).trim()
    if (trackId.isBlank()) return null
    val connected = when (service) {
        ServiceSource.SPOTIFY -> spotifyConnected
        ServiceSource.YTM -> ytmConnected
    }
    if (!connected) return null
    return CreatePlaylistTarget(service = service, trackId = trackId)
}

/**
 * Screen 04: Service-scoped "Add to playlist" sheet.
 *
 * Strictly contains NO local playlists. Displays the track header with its owning service pill
 * (`Только Spotify` or `Только YT Music`) and ONLY real playlists belonging to that same service.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun AddToPlaylistSheet(
    song: SongsModel,
    context: Context,
    onDismiss: () -> Unit,
    excludePlaylistId: String? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accountStatus by AccountRepository.status.collectAsState()
    val service = remember(song) { DualCatalogService.serviceOf(song) }
    val createTarget = remember(song, accountStatus.spotifyConnected, accountStatus.ytmConnected) {
        resolveCreatePlaylistTarget(song, accountStatus.spotifyConnected, accountStatus.ytmConnected)
    }
    val cleanExclude = excludePlaylistId?.removePrefix("VL")

    var playlists by remember(service) { mutableStateOf<List<ServicePlaylistItem>?>(null) }
    var query by remember { mutableStateOf("") }
    val selected = remember(song, service) { mutableStateMapOf<String, Boolean>() }
    var creatingPlaylist by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    LaunchedEffect(service) {
        playlists = DualCatalogService.loadPlaylistsForService(service)
    }

    val shown = remember(playlists, query, cleanExclude) {
        playlists.orEmpty().filter {
            it.id != cleanExclude && matchesFind(query, it.name)
        }
    }

    val checkedCount = selected.count { it.value }

    fun createPlaylistNow() {
        val target = createTarget ?: return
        val name = newPlaylistName.trim().ifBlank { context.getString(R.string.my_playlist) }
        creatingPlaylist = false
        newPlaylistName = ""
        when (target.service) {
            ServiceSource.SPOTIFY -> SpotifySync.createPlaylistWithTrack(context, name, target.trackId)
            ServiceSource.YTM -> {
                val app = context.applicationContext
                MyspotiRuntime.scope.launch(Dispatchers.IO) {
                    val ok = runCatching {
                        YtmSessionManager.library.createPlaylist(
                            title = name,
                            privacyStatus = "PRIVATE",
                            videoIds = listOf(target.trackId),
                        )
                    }.isSuccess
                    withContext(Dispatchers.Main) {
                        val msg = if (ok) app.getString(R.string.local_added_to, name)
                        else app.getString(R.string.playlist_change_refused)
                        Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        onDismiss()
    }

    fun saveSelected() {
        val picked = playlists.orEmpty().filter { selected[it.id] == true }
        if (picked.isEmpty()) {
            onDismiss()
            return
        }
        onDismiss()
        val remaining = AtomicInteger(picked.size)
        val failures = AtomicInteger(0)
        val main = Handler(Looper.getMainLooper())
        val svcLabel = if (service == ServiceSource.SPOTIFY) "Spotify" else "YT Music"
        picked.forEach { pl ->
            DualCatalogService.addTrackToServicePlaylist(context, service, pl.id, song) { ok ->
                if (!ok) failures.incrementAndGet()
                if (remaining.decrementAndGet() == 0) {
                    main.post {
                        val msg = when {
                            failures.get() == 0 && picked.size == 1 ->
                                context.getString(R.string.local_added_to, picked.first().name)
                            failures.get() == 0 ->
                                "Сохранено в $svcLabel (${picked.size})"
                            failures.get() < picked.size ->
                                "Сохранено частично в $svcLabel"
                            else ->
                                context.getString(R.string.playlist_change_refused)
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    LookSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = hubSheetColor(),
    ) {
        Column(modifier = Modifier.navigationBarsPadding().imePadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.context_menu_add_to_another_playlist),
                    color = OrpheusColors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 10.dp),
                )
                val pillBg = if (service == ServiceSource.SPOTIFY) Color(0xFF111E17) else Color(0xFF1D1318)
                val pillFg = if (service == ServiceSource.SPOTIFY) Color(0xFF4ADE80) else Color(0xFFF06277)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(13.dp))
                        .background(pillBg)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    ServiceInlineIcon(service = service, size = 14.dp)
                    Text(
                        text = if (service == ServiceSource.SPOTIFY) "Только Spotify" else "Только YT Music",
                        color = pillFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Track preview card
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                GlideImage(
                    transition = CrossFade,
                    model = song.coverUri,
                    contentDescription = song.title,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(9.dp)),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (song.singer.isNotBlank()) {
                        Text(
                            text = song.singer,
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (createTarget != null) {
                if (creatingPlaylist) {
                    TextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.playlist_name), color = OrpheusColors.TextMuted) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { createPlaylistNow() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = OrpheusColors.SurfaceRaised,
                            unfocusedContainerColor = OrpheusColors.SurfaceRaised,
                            focusedTextColor = OrpheusColors.TextPrimary,
                            unfocusedTextColor = OrpheusColors.TextPrimary,
                            cursorColor = OrpheusColors.AccentCoral,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Row(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text(
                            text = stringResource(R.string.create_playlist_create_button),
                            color = OrpheusColors.AccentCoral,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { createPlaylistNow() },
                        )
                        Spacer(Modifier.width(24.dp))
                        Text(
                            text = stringResource(R.string.add_to_playlist_button_cancel),
                            color = OrpheusColors.TextSecondary,
                            fontSize = 14.sp,
                            modifier = Modifier.clickable { creatingPlaylist = false; newPlaylistName = "" },
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(OrpheusColors.SurfaceRaised)
                            .clickable { creatingPlaylist = true }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            tint = OrpheusColors.AccentCoral,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (createTarget.service == ServiceSource.SPOTIFY) "Новый плейлист Spotify" else "Новый плейлист YT Music",
                            color = OrpheusColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

            FindInListField(
                query = query,
                onQuery = { query = it },
                hint = stringResource(R.string.add_to_playlist_search_hint),
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            val list = playlists
            when {
                list == null -> Text(
                    text = stringResource(R.string.loading_playlists),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp, 12.dp),
                )
                shown.isEmpty() -> Text(
                    text = stringResource(
                        if (list.isEmpty()) R.string.add_to_playlist_empty else R.string.add_to_playlist_no_match,
                        query.trim(),
                    ),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp, 12.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .padding(top = 6.dp),
                ) {
                    items(shown.size, key = { idx -> "${shown[idx].service}:${shown[idx].id}" }) { i ->
                        val pl = shown[i]
                        val isChecked = selected[pl.id] == true
                        ServicePlaylistRow(
                            playlist = pl,
                            checked = isChecked,
                            onToggle = { selected[pl.id] = !isChecked },
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { saveSelected() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = OrpheusColors.AccentCoral,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .height(48.dp),
            ) {
                Text(
                    text = if (checkedCount > 0) "Готово · выбрано $checkedCount" else stringResource(R.string.done),
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ServicePlaylistRow(
    playlist: ServicePlaylistItem,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp)),
            model = playlist.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = playlist.name,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp, end = 10.dp),
        ) {
            Text(
                text = playlist.name,
                color = OrpheusColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (playlist.trackCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.liked_songs_header_metadata_text, playlist.trackCount, playlist.trackCount),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(if (checked) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
                .then(
                    if (checked) Modifier
                    else Modifier.border(1.5.dp, Color(0xFF353D54), RoundedCornerShape(7.dp)),
                ),
        ) {
            if (checked) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun PickRow(playlist: EditablePlaylist, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
            model = playlist.imageUrl,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(playlist.name, color = AppText, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                pluralStringResource(R.plurals.liked_songs_header_metadata_text, playlist.trackCount, playlist.trackCount),
                color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Default.Add,
            contentDescription = null,
            tint = AppMuted,
            modifier = Modifier.size(22.dp),
        )
    }
}
