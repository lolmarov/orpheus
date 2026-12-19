package com.music.spotui.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Ask
import app.myspoti.extensions.Setting
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.GatewayAuthManager
import com.music.spotui.extensions.GatewayConnectionState
import com.music.spotui.extensions.Grants
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal fun visibleExtensionAsks(
    extensionId: String,
    manifest: app.myspoti.extensions.Manifest,
): List<Ask> = manifest.asksShown().filterNot {
    extensionId == Extensions.BUNDLED_LOSSLESS_ID && it.action == app.myspoti.extensions.Action.AUDIO_SOURCE
}

/** Author subtitle for an installed extension (built-in or local file). */
@Composable
internal fun authorLine(author: String, source: String?): String =
    if (source == "bundled") stringResource(R.string.lossless_source_builtin, author) else author

/** Icon, name, author, version and category: the top of both detail pages. */
@Composable
private fun Header(id: String, name: String, author: String, repo: String?, version: String, category: app.myspoti.extensions.Category, iconUrl: String?, iconBytes: ByteArray?) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        ExtIcon(id, name, iconUrl, iconBytes, 72.dp)
        Column(Modifier.padding(start = 16.dp)) {
            Text(name, color = AppText, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(authorLine(author, repo), color = AppMuted, fontSize = 13.sp, maxLines = 1)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VersionPill(version)
                ExtPill(stringResource(categoryLabel(category)), AppAccent, AppAccent.copy(alpha = 0.15f))
            }
        }
    }
}

/** Its actions as icons with the author's reasons, critical ones first and highlighted; the warning when there is one. */
@Composable
private fun ActionsList(asks: List<Ask>) {
    ExtSection(R.string.actions_title)
    Column(Modifier.padding(horizontal = 20.dp)) { asks.sortedByDescending { it.critical }.forEach { ActionRow(it) } }
    if (asks.any { it.critical }) Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(10.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp))
}

@Composable
private fun Line(title: String, detail: String, color: Color) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Text(title, color = color, fontSize = 14.sp)
        if (detail.isNotBlank()) Text(detail, color = AppMuted, fontSize = 12.sp)
    }
}

@Composable
private fun Detail(label: Int, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)) {
        Text(stringResource(label), color = AppMuted, fontSize = 12.sp, modifier = Modifier.width(110.dp))
        Text(value, color = AppText, fontSize = 12.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Tags(tags: List<String>) {
    if (tags.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { ExtPill("#$it", AppMuted, tone(0xFF2A2A2A)) }
    }
}

@Composable
private fun HomepageButton(url: String?) {
    val ctx = LocalContext.current
    url?.takeIf { it.startsWith("https://") }?.let {
        TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.extension_homepage), color = AppAccent)
        }
    }
}

// ── One installed extension's page ──

@Composable
fun ExtensionScreen(navController: NavController, id: String) {
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val errors by Extensions.errors.collectAsState()
    val statuses by Extensions.statuses.collectAsState()
    val logTick by Extensions.logTick.collectAsState()
    val e = registry.find(id)
    val pkg = remember(id, e?.sha256) { Extensions.pkg(id) }
    val m = pkg?.manifest
    val pickFile = rememberPackagePicker()
    var uninstall by remember { mutableStateOf(false) }
    val enable = rememberEnabler()

    Page(null, navController, title = e?.name ?: id) {
        if (e == null || m == null) {
            Text(stringResource(R.string.extensions_none), color = AppMuted, modifier = Modifier.padding(20.dp))
            return@Page
        }
        Header(e.id, e.name, e.author, e.source, e.version, m.category(), null, pkg.icon)

        // Unticked actions left from before installs granted everything: paused until one OK.
        val visibleAsks = visibleExtensionAsks(id, m)
        val refused = Grants.refused(e, m)
        if (refused.isNotEmpty()) RefusedNeedsOk(visibleAsks.filter { it.key in refused }) {
            scope.launch { Extensions.acceptAll(id); enable(id, true) }
        }

        // One state: why it is off, inactive, its last error, else whether it runs.
        val state = stateLine(e, errors[id], statuses[id])
        SwitchRow(
            stringResource(R.string.extension_enabled),
            state?.first ?: stringResource(if (Extensions.isRunning(id)) R.string.extension_running else R.string.extension_not_running),
            e.enabled,
            detailColor = state?.second ?: AppMuted,
        ) { enable(id, it) }
        if (m.description.isNotBlank()) Text(m.description, color = AppText, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        Tags(m.tags)
        if (m.changelog.isNotBlank()) {
            ExtSection(R.string.extension_changelog)
            Text(m.changelog, color = AppText, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        }
        ExtDivider()

        if (Extensions.hasPage(id)) OutlinedButton(onClick = { navController.navigate(extensionPageRoute(id)) }, border = BorderStroke(1.dp, AppAccent.copy(alpha = 0.6f)),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { Text(stringResource(R.string.ext_open_page), color = AppAccent) }
        if (visibleAsks.isNotEmpty()) {
            ExtSection(R.string.actions_title)
            Column(Modifier.padding(horizontal = 20.dp)) { visibleAsks.sortedByDescending { it.critical }.forEach { a -> ActionRow(a) } }
        }
        // Writes allowed for good from a confirmation ("Always"): each one revocable here.
        if (e.rawGrants.isNotEmpty()) {
            Text(stringResource(R.string.ext_grants_title), color = AppText, fontSize = 14.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp))
            Text(stringResource(R.string.ext_grants_note), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
            e.rawGrants.forEach { g ->
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(g.toString(), color = AppText, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Extensions.revokeRawGrant(id, g) }) { Text(stringResource(R.string.ext_grant_revoke), color = Warning) }
                }
            }
        }
        if (m.settings.isNotEmpty()) {
            ExtDivider()
            ExtSection(R.string.extension_settings)
            m.settings.forEach { s -> networkEditors(id, s).forEach { SettingEditor(id, it) } }
        }
        ExtDivider()
        ExtSection(R.string.extension_details)
        Detail(R.string.extension_detail_id, e.id, mono = true)
        Detail(R.string.extension_detail_source, e.source)
        Detail(R.string.extension_detail_sha, e.sha256.take(16) + "…", mono = true)
        Row(Modifier.padding(horizontal = 12.dp)) {
            HomepageButton(m.homepage)
            TextButton(onClick = pickFile) { Text(stringResource(R.string.extension_update_file), color = AppAccent) }
        }
        if (id != Extensions.BUNDLED_LOSSLESS_ID) {
            OutlinedButton(onClick = { uninstall = true }, border = BorderStroke(1.dp, Warning.copy(alpha = 0.6f)), modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                Text(stringResource(R.string.extension_uninstall), color = Warning)
            }
        }
        ExtDivider()

        ExtSection(R.string.extension_log)
        val lines = remember(id, logTick) { Extensions.logLines(id) }
        if (lines.isEmpty()) Text(stringResource(R.string.extension_log_empty), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
        lines.takeLast(150).asReversed().forEach {
            Text(it, color = AppMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 20.dp, vertical = 1.dp))
        }
        if (lines.isNotEmpty()) Row {
            val context = androidx.compose.ui.platform.LocalContext.current
            TextButton(onClick = {
                // The whole journal, newest last, into the clipboard: a report to paste anywhere.
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Orpheus ${e.name} ${e.version}", lines.joinToString("\n")))
            }, modifier = Modifier.padding(start = 12.dp)) {
                Text(stringResource(R.string.extension_log_copy), color = AppAccent)
            }
            TextButton(onClick = { Extensions.clearLog(id) }, modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(stringResource(R.string.extension_log_clear), color = AppAccent)
            }
        }
        Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace()))
    }

    if (uninstall && e != null) AlertDialog(
        onDismissRequest = { uninstall = false },
        containerColor = tone(0xFF282828),
        text = { Text(stringResource(R.string.extension_uninstall_confirm, e.name), color = AppText) },
        confirmButton = {
            TextButton(onClick = {
                uninstall = false
                // Back out only if the page is still the one on top (the uninstall takes a moment).
                val page = navController.currentBackStackEntry
                scope.launch {
                    Extensions.uninstall(id)
                    if (navController.currentBackStackEntry == page) navController.popBackStack()
                }
            }) { Text(stringResource(R.string.extension_uninstall), color = Warning) }
        },
        dismissButton = { TextButton(onClick = { uninstall = false }) { Text(stringResource(R.string.extensions_cancel), color = AppText) } },
    )
    InstallPrompt()
}

/** An option of the extension (manifest `settings`) as text: what the user set, else its default. */
internal fun settingInitial(id: String, s: Setting): String {
    val stored = Extensions.settingValues(id)[s.key]
    return (stored?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() } ?: s.default)
        ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
}

/** Saves [v] as JSON, typed as the option is; a number that is not one saves nothing. */
internal fun saveSetting(id: String, s: Setting, v: String) {
    val json = when (s.type) {
        "toggle" -> JsonPrimitive(v == "true").toString()
        "number" -> v.toLongOrNull()?.let { JsonPrimitive(it).toString() } ?: v.toDoubleOrNull()?.let { JsonPrimitive(it).toString() }
        else -> JsonPrimitive(v).toString()
    }
    Extensions.setSetting(id, s.key, json)
}

/**
 * A setting as the editors it is shown with: itself, or for a per-network one
 * ([Setting.splitsByNetwork]) its Wi-Fi value (kept under its key) and its mobile data value (kept
 * under [Setting.cellKey], showing the Wi-Fi value until it is set, as `myspoti.settings.get` reads it).
 */
@Composable
internal fun networkEditors(id: String, s: Setting): List<Setting> {
    if (!s.splitsByNetwork) return listOf(s)
    val wifi = Extensions.settingValues(id)[s.key]?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() }
    return listOf(
        s.copy(label = stringResource(R.string.ext_setting_wifi, s.label)),
        s.copy(key = Setting.cellKey(s.key), label = stringResource(R.string.ext_setting_cell, s.label), default = wifi ?: s.default),
    )
}

/**
 * An extension's settings announced in Settings → Playback or Downloads (manifest `section`),
 * under a discreet "<name> settings", drawn as on its page.
 */
@Composable
internal fun ExtensionSectionSettings(p: com.music.spotui.extensions.SectionPlacement) {
    Text(stringResource(R.string.ext_section_settings, p.name), color = AppMuted, fontSize = 12.sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 2.dp))
    p.settings.forEach { s -> networkEditors(p.extensionId, s).forEach { SettingEditor(p.extensionId, it) } }
}

private fun pairingErrorText(reason: PairingError): Int = when (reason) {
    PairingError.EMPTY -> R.string.gateway_pairing_error_empty
    PairingError.URL -> R.string.gateway_pairing_error_url
    PairingError.CODE -> R.string.gateway_pairing_error_code
}

/** Automatic sources server status card with optional collapsed manual pair-code section. */
@Composable
private fun GatewayPairingControl(id: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val authStatus by GatewayAuthManager.status.collectAsState()
    var input by remember(id) { mutableStateOf("") }
    var busy by remember(id) { mutableStateOf(false) }
    var connected by remember(id) { mutableStateOf(GatewayPairing.isConnected(id)) }
    var message by remember(id) { mutableStateOf<Int?>(null) }
    var advancedExpanded by remember(id) { mutableStateOf(false) }

    LaunchedEffect(id) {
        GatewayAuthManager.refreshStatus(context)
        connected = GatewayPairing.isConnected(id)
    }

    val statusTextRes = when (authStatus.state) {
        GatewayConnectionState.CONNECTED_AUTO -> R.string.gateway_auto_status_connected_auto
        GatewayConnectionState.CONNECTED_PAIRED -> R.string.gateway_auto_status_connected_paired
        GatewayConnectionState.REVOKED -> R.string.gateway_auto_status_revoked
        GatewayConnectionState.UNAVAILABLE -> R.string.gateway_auto_status_unavailable
        GatewayConnectionState.UNCONFIGURED -> R.string.gateway_auto_status_unconfigured
        GatewayConnectionState.CONNECTING -> R.string.gateway_auto_status_connecting
    }
    val statusColor = when (authStatus.state) {
        GatewayConnectionState.CONNECTED_AUTO, GatewayConnectionState.CONNECTED_PAIRED -> AppAccent
        GatewayConnectionState.REVOKED, GatewayConnectionState.UNAVAILABLE -> Warning
        GatewayConnectionState.UNCONFIGURED, GatewayConnectionState.CONNECTING -> AppMuted
    }

    fun connect() {
        if (busy) return
        when (val parsed = GatewayPairing.parse(input)) {
            is PairingInput.Invalid -> message = pairingErrorText(parsed.reason)
            is PairingInput.Valid -> {
                busy = true
                message = null
                scope.launch {
                    val token = try {
                        GatewayPairing.claim(parsed.target)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        null
                    }
                    if (token == null) {
                        message = R.string.gateway_pairing_error_failed
                        busy = false
                        return@launch
                    }
                    val saved = try {
                        GatewayPairing.savePairing(id, parsed.target, token)
                    } catch (_: Throwable) {
                        false
                    }
                    if (saved) {
                        input = ""
                        connected = true
                        message = R.string.gateway_pairing_connected
                        GatewayAuthManager.refreshStatus(context)
                    } else {
                        message = R.string.gateway_pairing_error_failed
                    }
                    busy = false
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        // Automatic sources server status card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(tone(0xFF232323))
                .padding(14.dp),
        ) {
            Text(
                stringResource(R.string.gateway_sources_server_title),
                color = AppText,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 6.dp),
            ) {
                if (authStatus.busy) {
                    CircularProgressIndicator(
                        color = AppAccent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    stringResource(statusTextRes),
                    color = statusColor,
                    fontSize = 13.sp,
                )
            }
            if (authStatus.state == GatewayConnectionState.UNAVAILABLE && !authStatus.busy) {
                OutlinedButton(
                    onClick = { GatewayAuthManager.retryNow(context) },
                    border = BorderStroke(1.dp, AppAccent.copy(alpha = 0.6f)),
                    modifier = Modifier.padding(top = 10.dp),
                ) {
                    Text(stringResource(R.string.gateway_auto_retry), color = AppAccent)
                }
            }
        }

        // Optional collapsed manual pair-code form (never required for normal users)
        TextButton(
            onClick = { advancedExpanded = !advancedExpanded },
            modifier = Modifier.padding(top = 6.dp),
        ) {
            Text(
                stringResource(R.string.gateway_advanced_connection) + if (advancedExpanded) " ▲" else " ▼",
                color = AppMuted,
                fontSize = 13.sp,
            )
        }

        if (advancedExpanded) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(stringResource(R.string.gateway_pairing_title), color = AppText, fontSize = 15.sp)
                Text(stringResource(R.string.gateway_pairing_description), color = AppMuted, fontSize = 12.sp)
                Text(
                    stringResource(if (connected) R.string.gateway_pairing_connected else R.string.gateway_pairing_not_connected),
                    color = if (connected) AppAccent else AppMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; if (!busy) message = null },
                    label = { Text(stringResource(R.string.gateway_pairing_hint)) },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = ::connect,
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = AppAccent, contentColor = Color.Black),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(color = Color.Black, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.gateway_pairing_progress))
                        } else {
                            Text(stringResource(R.string.gateway_pairing_connect), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (connected) {
                        OutlinedButton(
                            onClick = {
                                GatewayPairing.clearToken(id)
                                connected = false
                                input = ""
                                message = null
                                GatewayAuthManager.refreshStatus(context)
                            },
                            enabled = !busy,
                            border = BorderStroke(1.dp, Warning.copy(alpha = 0.6f)),
                        ) { Text(stringResource(R.string.gateway_pairing_disconnect), color = Warning) }
                    }
                }
                message?.let {
                    val isConnectedMessage = it == R.string.gateway_pairing_connected
                    Text(
                        stringResource(it),
                        color = if (isConnectedMessage) AppMuted else Warning,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

/** One of the extension's options (manifest `settings`), saved as JSON as it changes. */
@Composable
internal fun SettingEditor(id: String, s: Setting) {
    if (id == Extensions.BUNDLED_LOSSLESS_ID) {
        val registry by Extensions.registry.collectAsState()
        if (registry.find(id)?.source == "bundled") {
            when (s.key) {
                GatewayPairing.URL_KEY -> { GatewayPairingControl(id); return }
                GatewayPairing.TOKEN_KEY -> return
            }
        }
    }
    var value by remember(id, s.key) { mutableStateOf(settingInitial(id, s)) }
    fun save(v: String) {
        value = v
        saveSetting(id, s, v)
    }
    when (s.type) {
        "toggle" -> SwitchRow(s.label, s.description, value == "true") { save(it.toString()) }
        "button" -> Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            OutlinedButton(onClick = { Extensions.pressSetting(id, s.key) }, border = BorderStroke(1.dp, AppAccent.copy(alpha = 0.6f))) { Text(s.label, color = AppAccent) }
            if (s.description.isNotBlank()) Text(s.description, color = AppMuted, fontSize = 12.sp)
        }
        "choice" -> Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            Text(s.label, color = AppText, fontSize = 16.sp)
            if (s.description.isNotBlank()) Text(s.description, color = AppMuted, fontSize = 12.sp)
            s.options.forEach { o ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().toggleable(value == o, role = Role.RadioButton) { save(o) }) {
                    RadioButton(selected = value == o, onClick = null)
                    Text(s.optionLabel(o), color = AppText, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        else -> Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            OutlinedTextField(
                value = value,
                onValueChange = ::save,
                label = { Text(s.label) },
                singleLine = true,
                visualTransformation = if (s.type == "secret") PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = when (s.type) { "number" -> KeyboardType.Number; "secret" -> KeyboardType.Password; else -> KeyboardType.Text }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (s.description.isNotBlank()) Text(s.description, color = AppMuted, fontSize = 12.sp)
        }
    }
}

/**
 * Accept as a filled button, there before the box is ticked (greyed, with what to tick), and the
 * other choice beside it.
 */
@Composable
private fun AcceptRow(accept: String, enabled: Boolean, tint: Color, onAccept: () -> Unit, keep: String? = null, onKeep: () -> Unit = {}) {
    if (!enabled) Text(stringResource(R.string.extension_accept_tick_first), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Button(
            onClick = onAccept,
            enabled = enabled,
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = tint, contentColor = Color.Black, disabledContainerColor = AppMuted.copy(alpha = 0.25f), disabledContentColor = AppText.copy(alpha = 0.6f)),
            modifier = Modifier.weight(1f),
        ) { Text(accept, fontWeight = FontWeight.SemiBold) }
        if (keep != null) androidx.compose.material3.OutlinedButton(onClick = onKeep, modifier = Modifier.weight(1f)) { Text(keep, color = AppText) }
    }
}

/**
 * An extension installed when the prompt let the user untick actions, and some were: it is paused
 * until the user accepts all it lists, once, with the same tick as the install prompt.
 */
@Composable
internal fun RefusedNeedsOk(refused: List<Ask>, onAccept: () -> Unit) {
    com.music.spotui.extensions.ProtectedSurfaceEffect(app.myspoti.extensions.ProtectedSurface.INSTALL)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp)) {
        Text(stringResource(R.string.extension_refused_title), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.extension_refused_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        refused.sortedByDescending { it.critical }.forEach { ActionRow(it) }
        if (refused.any { it.critical }) Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        var risk by remember { mutableStateOf(false) }
        RiskBox(risk) { risk = it }
        AcceptRow(stringResource(R.string.extension_update_accept), enabled = risk, tint = Warning, onAccept = onAccept)
    }
}
