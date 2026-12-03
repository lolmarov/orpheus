package com.music.spotui.ui.components

import com.music.spotui.ui.theme.AppText

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.offline.OfflineStatus

private val Green: Color get() = com.music.spotui.ui.theme.AppAccent

/** A track's download state, as the official app draws it next to the title. Nothing when not downloaded. */
@Composable
fun DownloadBadge(status: OfflineStatus?, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    when (status) {
        null -> Unit
        OfflineStatus.Done -> Box(
            contentAlignment = Alignment.Center,
            modifier = modifier.size(size).clip(CircleShape).background(Green),
        ) {
            Icon(Icons.Default.ArrowDownward, stringResource(R.string.download_badge_downloaded_content_description),
                tint = Color.Black, modifier = Modifier.size(size * 0.7f))
        }
        OfflineStatus.Queued -> Icon(Icons.Outlined.ArrowCircleDown,
            stringResource(R.string.download_badge_downloading_content_description),
            tint = AppText.copy(alpha = 0.5f), modifier = modifier.size(size))
        is OfflineStatus.Downloading -> Box(contentAlignment = Alignment.Center, modifier = modifier.size(size)) {
            if (status.progress < 0f) CircularProgressIndicator(color = Green, strokeWidth = 2.dp, modifier = Modifier.size(size))
            else CircularProgressIndicator(progress = { status.progress }, color = Green, trackColor = AppText.copy(alpha = 0.2f),
                strokeWidth = 2.dp, modifier = Modifier.size(size))
        }
        OfflineStatus.Failed, OfflineStatus.Unavailable -> Icon(Icons.Outlined.ErrorOutline,
            stringResource(R.string.download_badge_error_content_description),
            tint = Color(0xFFE22134), modifier = modifier.size(size))
    }
}

/**
 * The list's download controls: **two separate buttons**, because one button that changes meaning
 * made "stop" throw the whole list away.
 *
 * - [DownloadToggleButton] — download, or cancel while songs are arriving. Never deletes anything.
 * - [DeleteDownloadsButton] — the bin, and only that: it removes what is already downloaded. Drawn
 *   only when there is something to remove.
 *
 * Both are shown side by side. After a cancel the arrow comes back, and the bin stays if songs from
 * an earlier pass are still on the phone — that is what the pair is for.
 */
@Composable
fun DownloadToggleButton(busy: Boolean, downloaded: Int, total: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(28.dp).pressable(0.92f, onClick = onClick)) {
        if (busy) {
            DownloadBadge(OfflineStatus.Downloading(if (total > 0) downloaded.toFloat() / total else -1f), size = 24.dp)
        } else {
            Icon(
                Icons.Outlined.ArrowCircleDown, stringResource(R.string.context_menu_download),
                tint = AppText.copy(alpha = 0.8f), modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
fun DeleteDownloadsButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(28.dp).pressable(0.92f, onClick = onClick)) {
        Icon(
            Icons.Outlined.DeleteOutline, stringResource(R.string.context_menu_undownload),
            tint = AppText.copy(alpha = 0.8f), modifier = Modifier.size(28.dp),
        )
    }
}

/**
 * Segmented Online / Offline source preference pill shown below the playlist action icons row.
 * Active Online = green (#1ED760), dark text; Active Offline = white (#FFFFFF), dark text.
 * Visually dimmed while connectivity is lost without mutating the stored preference.
 */
@Composable
fun PlaylistModePill(
    preferOffline: Boolean,
    onlineAvailable: Boolean,
    modifier: Modifier = Modifier,
    onSelect: (preferOffline: Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .alpha(if (onlineAvailable) 1f else 0.45f)
            .height(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x1FFFFFFF))
            .padding(2.dp),
    ) {
        val onlineActive = !preferOffline
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(24.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (onlineActive) Color(0xFF1ED760) else Color.Transparent)
                .clickable { if (!onlineActive) onSelect(false) }
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.playlist_mode_online),
                color = if (onlineActive) Color(0xFF121212) else Color(0xB3FFFFFF),
                fontSize = 12.sp,
                fontWeight = if (onlineActive) FontWeight.Bold else FontWeight.Medium,
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(24.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (preferOffline) Color.White else Color.Transparent)
                .clickable { if (!preferOffline) onSelect(true) }
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.playlist_mode_offline),
                color = if (preferOffline) Color(0xFF121212) else Color(0xB3FFFFFF),
                fontSize = 12.sp,
                fontWeight = if (preferOffline) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}
