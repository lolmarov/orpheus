package com.music.spotui.ui.components

import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppAccent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.DownloadNetworkMode
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.FlacDownloadSource
import com.music.spotui.data.preferences.StreamingQuality
import com.music.spotui.data.preferences.getDownloadNetworkMode
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.getFlacDownloadSource
import com.music.spotui.data.preferences.setDownloadNetworkMode
import com.music.spotui.data.preferences.setFlacDownloadSource
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.data.preferences.setStreamingQuality

/** The streaming levels of the Web Player, one choice; saved and applied at once. */
@Composable
fun StreamingQualityPicker(modifier: Modifier = Modifier, cellular: Boolean = false, title: Int = R.string.quality_streaming_title) {
    val ctx = LocalContext.current
    var current by remember(cellular) { mutableStateOf(getStreamingQuality(ctx, cellular)) }
    // Very high (256 kbit/s) is the Web Player's level for Premium accounts: offered once the plan
    // read says Premium (reported: no higher quality with a Premium account), and kept in the
    // list while chosen (another account of the phone may be the free one).
    val premium by app.myspoti.spotify.AccountPlan.premium.collectAsState()
    QualityGroup(
        title = stringResource(title),
        detail = stringResource(R.string.quality_streaming_detail),
        options = listOfNotNull(
            Option(StreamingQuality.AUTO, R.string.quality_streaming_auto, R.string.quality_streaming_auto_detail),
            Option(StreamingQuality.LOW, R.string.quality_streaming_low, R.string.quality_streaming_low_detail),
            Option(StreamingQuality.NORMAL, R.string.quality_streaming_normal, R.string.quality_streaming_normal_detail),
            Option(StreamingQuality.HIGH, R.string.quality_streaming_high, R.string.quality_streaming_high_detail),
            Option(StreamingQuality.VERY_HIGH, R.string.quality_streaming_very_high, R.string.quality_streaming_very_high_detail)
                .takeIf { premium == true || current == StreamingQuality.VERY_HIGH },
        ),
        selected = current,
        onSelect = {
            current = it
            setStreamingQuality(ctx, it, cellular)
            com.music.spotui.extensions.StreamQualityCache.invalidatePrefix("spotify:")
        },
        modifier = modifier,
    )
}

/** Downloads: off, FLAC CD quality or FLAC hi-res; saved at once. */
@Composable
fun DownloadQualityPicker(
    modifier: Modifier = Modifier,
    onQualityChanged: ((DownloadQuality) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getDownloadQuality(ctx)) }
    QualityGroup(
        title = stringResource(R.string.quality_download_title),
        detail = stringResource(R.string.quality_download_detail),
        options = listOf(
            Option(DownloadQuality.OFF, R.string.quality_download_off, R.string.quality_download_off_detail),
            Option(DownloadQuality.FLAC, R.string.quality_download_flac, R.string.quality_download_flac_detail),
            Option(DownloadQuality.MEDIUM, R.string.quality_download_medium, R.string.quality_download_medium_detail),
            Option(DownloadQuality.LOSSY, R.string.quality_download_lossy, R.string.quality_download_lossy_detail),
        ),
        selected = current,
        onSelect = {
            current = it
            setDownloadQuality(ctx, it)
            onQualityChanged?.invoke(it)
        },
        modifier = modifier,
    )
}

private class Option<T>(val value: T, val label: Int, val detail: Int)

/**
 * Three-mode FLAC download source selector (PLAN.MD § 1.1).
 * Shown only when download quality is FLAC; preserves the saved value across AAC/OFF switches.
 */
@Composable
fun FlacDownloadSourcePicker(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getFlacDownloadSource(ctx)) }
    QualityGroup(
        title = stringResource(R.string.flac_source_mode_title),
        detail = stringResource(R.string.flac_source_mode_detail),
        options = listOf(
            Option(FlacDownloadSource.AUTO, R.string.flac_source_auto, R.string.flac_source_auto_detail),
            Option(FlacDownloadSource.SERVER_ONLY, R.string.flac_source_server_only, R.string.flac_source_server_only_detail),
            Option(FlacDownloadSource.PHONE_ONLY, R.string.flac_source_phone_only, R.string.flac_source_phone_only_detail),
        ),
        selected = current,
        onSelect = {
            current = it
            setFlacDownloadSource(ctx, it)
        },
        modifier = modifier,
    )
}

@Composable
fun DownloadNetworkModePicker(
    modifier: Modifier = Modifier,
    onModeChanged: ((DownloadNetworkMode) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getDownloadNetworkMode(ctx)) }
    QualityGroup(
        title = stringResource(R.string.download_network_title),
        detail = stringResource(R.string.download_network_detail),
        options = listOf(
            Option(DownloadNetworkMode.ANY, R.string.download_network_any, R.string.download_network_any_detail),
            Option(DownloadNetworkMode.WIFI_ONLY, R.string.download_network_wifi_only, R.string.download_network_wifi_only_detail),
        ),
        selected = current,
        onSelect = {
            current = it
            setDownloadNetworkMode(ctx, it)
            onModeChanged?.invoke(it)
        },
        modifier = modifier,
    )
}

@Composable
private fun <T> QualityGroup(
    title: String, detail: String, options: List<Option<T>>, selected: T,
    onSelect: (T) -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().selectableGroup()) {
        Text(title, color = AppText, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        Text(detail, color = AppMuted, fontSize = 13.sp,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp))
        for (o in options) {
            val on = o.value == selected
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(o.value) })
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                RadioButton(selected = on, onClick = null, modifier = Modifier.padding(horizontal = 8.dp),
                    colors = RadioButtonDefaults.colors(selectedColor = AppAccent, unselectedColor = AppMuted))
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(stringResource(o.label), color = if (on) AppAccent else AppText, fontSize = 16.sp)
                    Text(stringResource(o.detail), color = AppMuted, fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * Where a download starts from: the tap in a menu or on a button. The quality is taken from
 * Settings, so nothing is asked here; the one thing this still guards is a missing extension, which
 * gets a pointer to the store instead of a download that cannot run.
 */
object DownloadAsk {
    /** No download extension is installed: the pointer to the Extensions store is shown instead of a download that cannot run. */
    internal var needSource by mutableStateOf(false)
    /** Route the pointer's button asks the app to open (taken by [com.music.spotui.App]). */
    val openRoute = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** Runs [start] with the Settings quality (null means "as set"), after checking an extension exists. */
    fun start(context: android.content.Context, start: (DownloadQuality?) -> Unit) {
        if (com.music.spotui.data.preferences.isDownloadsEnabled(context) && !com.music.spotui.extensions.Extensions.hasDownloadSource()) {
            needSource = true
            return
        }
        start(null)
    }
}

@Composable
fun DownloadAskHost() {
    // A download extension was installed meanwhile: the pointer to the store has done its job.
    val hasSource = com.music.spotui.extensions.Extensions.hasDownloadSource()
    LaunchedEffect(hasSource) { if (hasSource) DownloadAsk.needSource = false }
    if (DownloadAsk.needSource) NeedSourceDialog()
}

/** Downloads come from extensions: say so where the tap happened, and lead to the store. */
@Composable
private fun NeedSourceDialog() {
    val close = { DownloadAsk.needSource = false }
    LookAlertDialog(
        onDismissRequest = close,
        containerColor = hubSheetColor(),
        title = { Text(stringResource(R.string.downloads_need_source_title), color = AppText) },
        text = { Text(stringResource(R.string.downloads_need_source_detail), color = AppMuted, fontSize = 14.sp) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                close()
                DownloadAsk.openRoute.tryEmit(
                    "${com.music.spotui.ui.navigation.Routes.Settings.route}?sub=${com.music.spotui.ui.screens.SettingsSearch.SUB_DOWNLOADS}",
                )
            }) { Text(stringResource(R.string.downloads_open_settings), color = AppAccent, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = close) { Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText) }
        },
    )
}
