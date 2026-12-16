package com.music.spotui.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.InstalledExtension
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

internal fun installedRoute(id: String) = "${Routes.Extension.route}/${Uri.encode(id)}"

/**
 * Clean "Audio sources (Lossless)" screen: toggle and inline settings for the bundled
 * `dev.mark.lossless` module, plus local `.zip` update/install without any legacy store or
 * remote repository discovery.
 */
@Composable
fun ExtensionsScreen(navController: NavController) {
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val errors by Extensions.errors.collectAsState()
    val statuses by Extensions.statuses.collectAsState()
    val pickFile = rememberPackagePicker()
    val enable = rememberEnabler()

    val lossless = registry.find(Extensions.BUNDLED_LOSSLESS_ID)
    val others = registry.extensions.filter { it.id != Extensions.BUNDLED_LOSSLESS_ID }

    Page(R.string.sources_download_title, navController) {
        if (lossless != null) {
            LosslessSection(
                e = lossless,
                error = errors[lossless.id],
                status = statuses[lossless.id],
                onToggle = { enable(lossless.id, it) },
                onUpdateZip = pickFile,
                onOpenDetails = { navController.navigate(installedRoute(lossless.id)) },
            )
        } else {
            MissingLosslessCard(
                onRestore = { scope.launch { Extensions.restoreBundledLossless() } },
                onInstallZip = pickFile,
            )
        }

        if (others.isNotEmpty()) {
            ExtDivider()
            ExtSection(R.string.lossless_other_local)
            others.forEach { ext ->
                LocalExtensionRow(
                    e = ext,
                    error = errors[ext.id],
                    status = statuses[ext.id],
                    onToggle = { enable(ext.id, it) },
                    onOpen = { navController.navigate(installedRoute(ext.id)) },
                )
            }
        }

        Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace()))
    }

    InstallPrompt()
}

@Composable
private fun LosslessSection(
    e: InstalledExtension,
    error: String?,
    status: app.myspoti.extensions.ExtensionStatus?,
    onToggle: (Boolean) -> Unit,
    onUpdateZip: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    val pkg = remember(e.id, e.sha256) { Extensions.pkg(e.id) }
    val manifest = pkg?.manifest
    val state = stateLine(e, error, status)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tone(0xFF1A1922))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box {
                ExtIcon(e.id, e.name, null, pkg?.icon)
                if (state != null) Box(Modifier.align(Alignment.TopEnd)) { Dot(state.second) }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.downloads_source_row_title),
                        color = if (e.enabled) AppText else AppMuted,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    VersionPill(e.version)
                }
                val statusText = when {
                    state != null -> state.first
                    !e.enabled -> stringResource(R.string.extension_off)
                    Extensions.isRunning(e.id) -> stringResource(R.string.extension_running)
                    else -> stringResource(R.string.extension_not_running)
                }
                Text(
                    text = statusText,
                    color = state?.second ?: AppMuted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(checked = e.enabled, onCheckedChange = onToggle)
        }

        if (!manifest?.description.isNullOrBlank()) {
            Text(
                text = manifest.description,
                color = AppMuted,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }

    if (manifest != null && manifest.settings.isNotEmpty()) {
        ExtSection(R.string.extension_settings)
        manifest.settings.forEach { s ->
            networkEditors(e.id, s).forEach { SettingEditor(e.id, it) }
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        OutlinedButton(
            onClick = onUpdateZip,
            border = BorderStroke(1.dp, AppMuted.copy(alpha = 0.5f)),
        ) {
            Text(stringResource(R.string.lossless_update_zip), color = AppText, fontSize = 13.sp)
        }
        TextButton(onClick = onOpenDetails) {
            Text(stringResource(R.string.lossless_details_log), color = AppAccent, fontSize = 13.sp)
        }
    }
}

@Composable
private fun MissingLosslessCard(
    onRestore: () -> Unit,
    onInstallZip: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tone(0xFF1A1922))
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.extensions_none),
            color = AppText,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.extensions_row_detail),
            color = AppMuted,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onRestore,
            colors = ButtonDefaults.buttonColors(containerColor = AppAccent, contentColor = Color.Black),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.lossless_restore_builtin), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onInstallZip,
            border = BorderStroke(1.dp, AppMuted.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.lossless_install_zip), color = AppText)
        }
    }
}

@Composable
private fun LocalExtensionRow(
    e: InstalledExtension,
    error: String?,
    status: app.myspoti.extensions.ExtensionStatus?,
    onToggle: (Boolean) -> Unit,
    onOpen: () -> Unit,
) {
    val pkg = remember(e.id, e.sha256) { Extensions.pkg(e.id) }
    val state = stateLine(e, error, status)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Box {
            ExtIcon(e.id, e.name, null, pkg?.icon)
            if (state != null) Box(Modifier.align(Alignment.TopEnd)) { Dot(state.second) }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = e.name,
                    color = if (e.enabled) AppText else AppMuted,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                VersionPill(e.version)
            }
            Text(
                text = state?.first ?: if (!e.enabled) stringResource(R.string.extension_off) else pkg?.manifest?.description.orEmpty().ifBlank { e.author },
                color = state?.second ?: AppMuted,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = e.enabled, onCheckedChange = onToggle)
    }
}
