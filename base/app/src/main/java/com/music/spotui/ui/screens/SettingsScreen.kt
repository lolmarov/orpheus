package com.music.spotui.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.SettingSection
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PlaybackService
import app.myspoti.power.BatteryExemption
import app.myspoti.power.EnergySettings
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.AppStorage
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NewReleaseNotifier
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.api.rememberUpdateCheckState
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AutoUpdateCheckPref
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.CollageStyle
import com.music.spotui.data.preferences.CollageStylePref
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.DoubleLikePref
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.DownloadSyncPref
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.data.preferences.ScrubberStyle
import com.music.spotui.data.preferences.ScrubberStylePref
import com.music.spotui.data.preferences.SettingsBackup
import com.music.spotui.data.preferences.StreamingQuality
import com.music.spotui.data.preferences.TransitionPref
import com.music.spotui.data.preferences.TransitionPref.Mode as TransitionMode
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.isLyricsWordSync
import com.music.spotui.data.preferences.setLyricTranslateLang
import com.music.spotui.data.preferences.setLyricsExtraSources
import com.music.spotui.data.preferences.setLyricsWordSync
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SessionActions
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.components.AccountsList
import com.music.spotui.ui.components.AutoMixIntro
import com.music.spotui.ui.components.CrossfadeSlider
import com.music.spotui.ui.components.DownloadQualityPicker
import com.music.spotui.ui.components.DownloadSourcePicker
import com.music.spotui.ui.components.ProxySection
import com.music.spotui.ui.components.StreamingQualityPicker
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.autoMixReasonText
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.drawCleanRailScrubber
import com.music.spotui.ui.components.drawWave64Scrubber
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val SUB_AI_API get() = SettingsSearch.SUB_AI_API
private val SUB_AUDIO get() = SettingsSearch.SUB_AUDIO
private val SUB_TRANSITIONS get() = SettingsSearch.SUB_TRANSITIONS
private val SUB_APPEARANCE get() = SettingsSearch.SUB_APPEARANCE
private val SUB_DOWNLOAD_QUALITY get() = SettingsSearch.SUB_DOWNLOAD_QUALITY
private val SUB_STORAGE get() = SettingsSearch.SUB_STORAGE
private val SUB_LYRICS get() = SettingsSearch.SUB_LYRICS
private val SUB_SYSTEM get() = SettingsSearch.SUB_SYSTEM

private val CONSOLE_RADIUS = 8.dp
private val CONSOLE_SHAPE = RoundedCornerShape(CONSOLE_RADIUS)
private val CONSOLE_ACTIVE_BG = Color(0xFF191E2D)

/**
 * Screen 08: Orpheus Settings — Variant B ("Studio Audio Console"):
 * 2×2 live telemetry grid (`AUDIO ENGINE`, `EQ CURVE`, `TRANSITION`, `SCRUBBER`), crisp 8 dp
 * geometry, tabular numerals, and 8 logical sections without dead/cut features.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(navController: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val accountStatus by AccountRepository.status.collectAsStateWithLifecycle()
    val aiConfig by AiConfigStore.config.collectAsStateWithLifecycle()

    var sub by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = sub != null) {
        sub = if (sub == SUB_TRANSITIONS) SUB_AUDIO else null
    }

    if (sub == SUB_AI_API) {
        SettingsAiApiScreen(onBack = { sub = null })
        return
    }

    var query by rememberSaveable { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty() && sub == null) { query = "" }

    var spotifyAccountsSheetOpen by remember { mutableStateOf(false) }
    var ytmSignInOpen by remember { mutableStateOf(false) }
    var ytmAccountDialogOpen by remember { mutableStateOf(false) }
    var backupLogsSheetOpen by remember { mutableStateOf(false) }

    val storageUsage by produceState<AppStorage.Usage?>(null) {
        value = withContext(Dispatchers.IO) { AppStorage.usage(ctx) }
    }

    if (ytmSignInOpen) {
        YtmSignInDialog(onDismiss = { ytmSignInOpen = false })
    }

    if (ytmAccountDialogOpen) {
        AlertDialog(
            onDismissRequest = { ytmAccountDialogOpen = false },
            containerColor = OrpheusColors.SurfaceRaised,
            title = {
                Text(
                    text = stringResource(R.string.ytm_account_title),
                    color = OrpheusColors.TextPrimary,
                )
            },
            text = {
                val userLabel = accountStatus.ytmUser?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.ytm_account_connected)
                Text(
                    text = userLabel,
                    color = OrpheusColors.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        ytmAccountDialogOpen = false
                        YtmSessionManager.signOut()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.ytm_account_sign_out),
                        color = OrpheusColors.AccentCoral,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        ytmAccountDialogOpen = false
                        ytmSignInOpen = true
                    },
                ) {
                    Text(
                        text = stringResource(R.string.welcome_sign_in_action),
                        color = OrpheusColors.TextPrimary,
                    )
                }
            },
        )
    }

    if (spotifyAccountsSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { spotifyAccountsSheetOpen = false },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp),
            ) {
                Text(
                    text = stringResource(R.string.accounts_title),
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
                AccountsList(onLeave = { spotifyAccountsSheetOpen = false })
                SettingsCardDivider()
                Text(
                    text = stringResource(R.string.connect_device_menu_logout),
                    color = OrpheusColors.YouTubeMusicBrand,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            spotifyAccountsSheetOpen = false
                            SessionActions.logout(Graph.app)
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }

    if (backupLogsSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { backupLogsSheetOpen = false },
            containerColor = OrpheusColors.Surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_backup_logs_title),
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
                SettingsCardRow(
                    title = stringResource(R.string.settings_backup_export_title),
                    subtitle = stringResource(R.string.settings_backup_export_detail),
                    onClick = {
                        backupLogsSheetOpen = false
                        if (!SettingsBackup.exportAndShare(ctx)) {
                            Toast.makeText(ctx, ctx.getString(R.string.settings_backup_export_failed), Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                SettingsCardDivider()
                SettingsCardRow(
                    title = stringResource(R.string.diagnostic_export_title),
                    subtitle = stringResource(R.string.diagnostic_export_detail),
                    onClick = {
                        backupLogsSheetOpen = false
                        val file = runCatching { Logbook.export(ctx) }.getOrNull()
                        if (file != null) shareDiagnosticReport(ctx, file)
                        else Toast.makeText(ctx, ctx.getString(R.string.diagnostic_export_failed), Toast.LENGTH_SHORT).show()
                    },
                )
                SettingsCardDivider()
                SettingsCardRow(
                    title = stringResource(R.string.restart_player_title),
                    subtitle = stringResource(R.string.restart_player_detail),
                    onClick = {
                        backupLogsSheetOpen = false
                        MyspotiRuntime.host.reload()
                        Toast.makeText(ctx, ctx.getString(R.string.restart_player_done), Toast.LENGTH_SHORT).show()
                    },
                )
                SettingsCardDivider()
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_auto_update_title),
                    subtitle = stringResource(R.string.settings_auto_update_detail),
                    checked = AutoUpdateCheckPref.on,
                    onChecked = { AutoUpdateCheckPref.set(ctx, it) },
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .statusBarsPadding(),
    ) {
        // Header
        val headerTitle = when (sub) {
            SUB_AUDIO -> stringResource(R.string.settings_audio_automix_eq_title)
            SUB_TRANSITIONS -> stringResource(R.string.settings_transitions_title)
            SUB_APPEARANCE -> stringResource(R.string.settings_group_appearance)
            SUB_DOWNLOAD_QUALITY -> stringResource(R.string.settings_download_quality_row_title)
            SUB_STORAGE -> stringResource(R.string.settings_offline_cache_title)
            SUB_LYRICS -> stringResource(R.string.settings_lyrics_row_title)
            SUB_SYSTEM -> stringResource(R.string.settings_language_refresh_title)
            else -> stringResource(R.string.settings_title)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 6.dp),
        ) {
            IconButton(
                onClick = {
                    when {
                        sub == SUB_TRANSITIONS -> sub = SUB_AUDIO
                        sub != null -> sub = null
                        else -> navController.popBackStack()
                    }
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.accessibility_navigate_back),
                    tint = OrpheusColors.TextPrimary,
                )
            }
            Text(
                text = headerTitle,
                color = OrpheusColors.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
        }

        if (sub != null) {
            SettingsSubPage(
                sub = sub!!,
                navController = navController,
                onOpenSub = { sub = it },
            )
            return@Column
        }

        // Inline search bar (Screen 08)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = {
                Text(
                    text = stringResource(R.string.settings_search_hint),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 14.sp,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = stringResource(R.string.settings_search),
                    tint = OrpheusColors.TextSecondary,
                    modifier = Modifier.size(19.dp),
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            tint = OrpheusColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            shape = CONSOLE_SHAPE,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = OrpheusColors.Surface,
                unfocusedContainerColor = OrpheusColors.Surface,
                focusedBorderColor = OrpheusColors.AccentCoral,
                unfocusedBorderColor = OrpheusColors.HairlineBorder,
                focusedTextColor = OrpheusColors.TextPrimary,
                unfocusedTextColor = OrpheusColors.TextPrimary,
                cursorColor = OrpheusColors.AccentCoral,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
        )

        val trimmedQuery = query.trim()
        val matchFn: (String, String) -> Boolean = { title, detail ->
            trimmedQuery.isEmpty() || SettingsSearch.matches(trimmedQuery, title, detail)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
        ) {
            if (trimmedQuery.isEmpty()) {
                StudioTelemetryGrid(
                    onAudioEngine = { sub = SUB_AUDIO },
                    onEqCurve = { navController.navigate(Routes.Equalizer.route) },
                    onTransition = { sub = SUB_TRANSITIONS },
                    onScrubber = { sub = SUB_APPEARANCE },
                )
            }

            // 1 / АККАУНТЫ И СЕРВИСЫ
            val spotifySubtitle = if (accountStatus.spotifyConnected) {
                val user = accountStatus.spotifyUser?.takeIf { it.isNotBlank() }
                if (user != null) "$user · ${stringResource(R.string.settings_account_connected_suffix)}"
                else stringResource(R.string.settings_account_connected_suffix)
            } else {
                stringResource(R.string.settings_account_tap_to_sign_in)
            }
            val ytmSubtitle = if (accountStatus.ytmConnected) {
                val user = accountStatus.ytmUser?.takeIf { it.isNotBlank() }
                if (user != null) "$user · ${stringResource(R.string.settings_account_connected_suffix)}"
                else stringResource(R.string.settings_account_connected_suffix)
            } else {
                stringResource(R.string.settings_account_tap_to_sign_in)
            }
            val doubleLikeTitle = stringResource(R.string.settings_double_like_title)
            val doubleLikeDetail = stringResource(R.string.settings_double_like_detail)
            val showAccountsGroup = matchFn("Spotify", spotifySubtitle) ||
                matchFn("YouTube Music", ytmSubtitle) ||
                matchFn(doubleLikeTitle, doubleLikeDetail) ||
                matchFn(stringResource(R.string.settings_group_accounts), "")

            if (showAccountsGroup) {
                SettingsGroupHeader("1 / ${stringResource(R.string.settings_group_accounts)}")
                SettingsCard {
                    if (trimmedQuery.isEmpty() || matchFn("Spotify", spotifySubtitle)) {
                        SettingsAccountRow(
                            dotColor = OrpheusColors.SpotifyBrand,
                            title = "Spotify",
                            subtitle = spotifySubtitle,
                            subtitleColor = if (accountStatus.spotifyConnected) Color(0xFF4ADE80) else OrpheusColors.TextSecondary,
                            onClick = {
                                if (accountStatus.spotifyConnected) spotifyAccountsSheetOpen = true
                                else SessionActions.requestSpotifyLogin()
                            },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn("YouTube Music", ytmSubtitle)) {
                        SettingsAccountRow(
                            dotColor = OrpheusColors.YouTubeMusicBrand,
                            title = "YouTube Music",
                            subtitle = ytmSubtitle,
                            subtitleColor = if (accountStatus.ytmConnected) Color(0xFFF06277) else OrpheusColors.TextSecondary,
                            onClick = {
                                if (accountStatus.ytmConnected) ytmAccountDialogOpen = true
                                else ytmSignInOpen = true
                            },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(doubleLikeTitle, doubleLikeDetail)) {
                        SettingsSwitchRow(
                            title = doubleLikeTitle,
                            subtitle = doubleLikeDetail,
                            checked = DoubleLikePref.on,
                            onChecked = { DoubleLikePref.set(ctx, it) },
                        )
                    }
                }
            }

            // 2 / ИИ-ПОДБОР
            val aiTitle = stringResource(R.string.settings_ai_api_title)
            val aiSubtitle = if (aiConfig.isConfigured) {
                "${aiConfig.provider.displayName.uppercase()} · ${aiConfig.modelId}"
            } else {
                stringResource(R.string.settings_ai_api_not_configured)
            }
            val aiKeywords = "DeepSeek Gemini OpenAI Custom API URL LLM"
            if (matchFn(aiTitle, "$aiSubtitle $aiKeywords") || matchFn(stringResource(R.string.settings_group_ai), "")) {
                SettingsGroupHeader("2 / ${stringResource(R.string.settings_group_ai)}")
                SettingsCard {
                    SettingsCardRow(
                        title = aiTitle,
                        subtitle = aiSubtitle,
                        subtitleColor = if (aiConfig.isConfigured) Color(0xFF4ADE80) else OrpheusColors.TextSecondary,
                        onClick = { sub = SUB_AI_API },
                    )
                }
            }

            // 3 / ВОСПРОИЗВЕДЕНИЕ И АУДИО
            val audioTitle = stringResource(R.string.settings_audio_automix_eq_title)
            val audioDetail = stringResource(R.string.settings_audio_automix_eq_detail)
            val eqTitle = stringResource(R.string.equalizer_title)
            val eqDetail = if (EqualizerPref.enabled) {
                "${stringResource(eqPresetLabel(EqualizerPref.preset))} · ${dbText(EqualizerPref.preamp)} dB"
            } else {
                stringResource(R.string.equalizer_settings_detail)
            }
            val transTitle = stringResource(R.string.settings_transitions_title)
            val transDetail = when (TransitionPref.mode) {
                TransitionMode.AUTOMIX -> stringResource(R.string.settings_automix_title)
                TransitionMode.CROSSFADE -> stringResource(R.string.settings_transition_crossfade_value, CrossfadePref.seconds)
                TransitionMode.OFF -> stringResource(R.string.settings_crossfade_off)
            }
            val canvasTitle = stringResource(R.string.settings_canvas_clips_title)
            val canvasDetail = stringResource(R.string.settings_canvas_clips_detail)

            val showPlaybackGroup = matchFn(audioTitle, audioDetail) ||
                matchFn(eqTitle, eqDetail) ||
                matchFn(transTitle, transDetail) ||
                matchFn(canvasTitle, canvasDetail) ||
                matchFn(stringResource(R.string.settings_group_playback_video), "")

            if (showPlaybackGroup) {
                SettingsGroupHeader("3 / ${stringResource(R.string.settings_group_playback_video)}")
                SettingsCard {
                    if (trimmedQuery.isEmpty() || matchFn(audioTitle, audioDetail)) {
                        SettingsCardRow(
                            title = audioTitle,
                            subtitle = audioDetail,
                            onClick = { sub = SUB_AUDIO },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(eqTitle, eqDetail)) {
                        SettingsCardRow(
                            title = eqTitle,
                            subtitle = eqDetail,
                            subtitleColor = if (EqualizerPref.enabled) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                            onClick = { navController.navigate(Routes.Equalizer.route) },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(transTitle, transDetail)) {
                        SettingsCardRow(
                            title = transTitle,
                            subtitle = transDetail,
                            subtitleColor = if (TransitionPref.mode != TransitionMode.OFF) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                            onClick = { sub = SUB_TRANSITIONS },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(canvasTitle, canvasDetail)) {
                        SettingsSwitchRow(
                            title = canvasTitle,
                            subtitle = canvasDetail,
                            checked = energy.canvasEnabled && MusicVideoPref.on,
                            onChecked = { enabled ->
                                EnergySettings.setCanvasEnabled(enabled)
                                MusicVideoPref.set(ctx, enabled)
                            },
                        )
                    }
                }
            }

            // 4 / ОФОРМЛЕНИЕ (Волна 96 + Коллаж 5/6/3)
            val scrubberTitle = stringResource(R.string.settings_scrubber_style_title)
            val scrubberDetail = stringResource(R.string.settings_scrubber_style_detail)
            val collageTitle = stringResource(R.string.settings_collage_style_title)
            val collageDetail = stringResource(R.string.settings_collage_style_detail)
            val matchScrubber = trimmedQuery.isEmpty() ||
                matchFn(scrubberTitle, "$scrubberDetail Волна 96 Wave 96 Чистая лента Clean rail Studio Rail")
            val matchCollage = trimmedQuery.isEmpty() ||
                matchFn(collageTitle, "$collageDetail Мозаика 5 Галерея 6 Классика 3 Mosaic Gallery Classic")
            val showAppearanceGroup = matchScrubber || matchCollage ||
                matchFn(stringResource(R.string.settings_group_appearance), "")

            if (showAppearanceGroup) {
                SettingsGroupHeader("4 / ${stringResource(R.string.settings_group_appearance)}")
                if (matchScrubber) {
                    ScrubberStyleCard()
                    if (matchCollage) Spacer(Modifier.height(10.dp))
                }
                if (matchCollage) {
                    CollageStyleCard()
                }
            }

            // 5 / ЗАГРУЗКИ И ИСТОЧНИКИ
            val dlQualityTitle = stringResource(R.string.settings_download_quality_row_title)
            val dlQualityLabel = when (getDownloadQuality(ctx)) {
                DownloadQuality.FLAC -> "FLAC"
                DownloadQuality.LOSSY -> "AAC 96–320"
                DownloadQuality.OFF -> stringResource(R.string.quality_download_off)
            }
            val registry by Extensions.registry.collectAsStateWithLifecycle()
            val extTitle = stringResource(R.string.settings_extensions_sources_title)
            val enabledExtensions = registry.extensions.filter { it.enabled }
            val extSubtitle = if (enabledExtensions.isNotEmpty()) {
                enabledExtensions.joinToString(" · ") { it.name }
            } else {
                stringResource(R.string.extensions_row_detail)
            }
            val cacheTitle = stringResource(R.string.settings_offline_cache_title)
            val cacheText = storageUsage?.let {
                val cacheFmt = Formatter.formatShortFileSize(ctx, it.caches)
                val dlFmt = Formatter.formatShortFileSize(ctx, OfflineStore.totalBytes())
                "$cacheFmt · $dlFmt"
            } ?: stringResource(R.string.settings_storage_clear_cache)

            val showDownloadsGroup = matchFn(dlQualityTitle, "$dlQualityLabel FLAC AAC") ||
                matchFn(extTitle, "$extSubtitle Qobuz Tidal Deezer") ||
                matchFn(cacheTitle, cacheText) ||
                matchFn(stringResource(R.string.settings_group_downloads_sources), "")

            if (showDownloadsGroup) {
                SettingsGroupHeader("5 / ${stringResource(R.string.settings_group_downloads_sources)}")
                SettingsCard {
                    if (trimmedQuery.isEmpty() || matchFn(dlQualityTitle, "$dlQualityLabel FLAC AAC")) {
                        SettingsCardRow(
                            title = dlQualityTitle,
                            subtitle = dlQualityLabel,
                            onClick = { sub = SUB_DOWNLOAD_QUALITY },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(extTitle, "$extSubtitle Qobuz Tidal Deezer")) {
                        SettingsCardRow(
                            title = extTitle,
                            subtitle = extSubtitle,
                            onClick = { navController.navigate(Routes.Extensions.route) },
                        )
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(cacheTitle, cacheText)) {
                        SettingsCardRow(
                            title = cacheTitle,
                            subtitle = cacheText,
                            onClick = { sub = SUB_STORAGE },
                        )
                    }
                }
            }

            // 6 / ТЕКСТЫ ПЕСЕН
            val lyricsTitle = stringResource(R.string.settings_lyrics_row_title)
            val lyricsDetail = stringResource(R.string.settings_lyrics_row_detail)
            val matchLyrics = trimmedQuery.isEmpty() || matchFn(lyricsTitle, "$lyricsDetail LRCLIB Genius NetEase") ||
                matchFn(stringResource(R.string.settings_group_lyrics), "")

            if (matchLyrics) {
                SettingsGroupHeader("6 / ${stringResource(R.string.settings_group_lyrics)}")
                SettingsCard {
                    SettingsCardRow(
                        title = lyricsTitle,
                        subtitle = lyricsDetail,
                        onClick = { sub = SUB_LYRICS },
                    )
                }
            }

            // 7 / СИСТЕМА
            val sysTitle = stringResource(R.string.settings_language_refresh_title)
            val langTag = remember { AppLanguage.current(ctx) }
            val langLabel = if (langTag == AppLanguage.SYSTEM) stringResource(R.string.language_auto) else AppLanguage.nativeName(langTag)
            val sysDetail = "$langLabel · ${stringResource(R.string.settings_system_detail)}"
            val matchSys = trimmedQuery.isEmpty() || matchFn(sysTitle, sysDetail) ||
                matchFn(stringResource(R.string.settings_group_appearance_system), "")

            if (matchSys) {
                SettingsGroupHeader("7 / ${stringResource(R.string.settings_group_appearance_system)}")
                SettingsCard {
                    SettingsCardRow(
                        title = sysTitle,
                        subtitle = sysDetail,
                        onClick = { sub = SUB_SYSTEM },
                    )
                }
            }

            // 8 / О ПРИЛОЖЕНИИ
            val aboutVersionTitle = stringResource(R.string.settings_about_orpheus_version)
            val backupTitle = stringResource(R.string.settings_backup_logs_title)
            val backupDetail = stringResource(R.string.settings_backup_logs_detail)
            val updateCheck = rememberUpdateCheckState(ctx)
            val liveRelease = com.music.spotui.updateRelease.value
            val knownRelease = liveRelease ?: remember { com.music.spotui.data.api.UpdateChecker.known(ctx) }
            val aboutSubtitle = when {
                knownRelease != null -> stringResource(R.string.settings_update_available, knownRelease.version)
                updateCheck.checking -> stringResource(R.string.settings_update_checking)
                updateCheck.message != null -> updateCheck.message!!
                else -> stringResource(R.string.settings_check_update_title)
            }

            val showAboutGroup = matchFn(aboutVersionTitle, "$aboutSubtitle 0.3.2-alpha") ||
                matchFn(backupTitle, backupDetail) ||
                matchFn(stringResource(R.string.settings_group_about), "")

            if (showAboutGroup) {
                SettingsGroupHeader("8 / ${stringResource(R.string.settings_group_about)}")
                SettingsCard {
                    if (trimmedQuery.isEmpty() || matchFn(aboutVersionTitle, "$aboutSubtitle 0.3.2-alpha")) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (knownRelease != null) {
                                        com.music.spotui.updateRelease.value = knownRelease
                                    } else if (!updateCheck.checking) {
                                        scope.launch { updateCheck.run() }
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = aboutVersionTitle,
                                    color = OrpheusColors.TextPrimary,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = aboutSubtitle,
                                    color = if (knownRelease != null) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                            if (updateCheck.checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = OrpheusColors.AccentCoral,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = OrpheusColors.TextMuted,
                                )
                            }
                        }
                        SettingsCardDivider()
                    }
                    if (trimmedQuery.isEmpty() || matchFn(backupTitle, backupDetail)) {
                        SettingsCardRow(
                            title = backupTitle,
                            subtitle = backupDetail,
                            onClick = { backupLogsSheetOpen = true },
                        )
                    }
                }
            }

            // Deep search hits inside sub-screens via SettingsSearch
            if (trimmedQuery.isNotEmpty()) {
                val deepHits = SettingsSearch.search(SettingsSearch.classic, trimmedQuery) { ctx.getString(it) }
                if (deepHits.isNotEmpty()) {
                    SettingsGroupHeader(stringResource(R.string.settings_search))
                    SettingsCard {
                        deepHits.forEachIndexed { idx, hit ->
                            if (idx > 0) SettingsCardDivider()
                            SettingsCardRow(
                                title = stringResource(hit.title),
                                subtitle = if (hit.detail != 0) stringResource(hit.detail) else "",
                                onClick = {
                                    val targetSub = SettingsSearch.subScreenForPlace(hit.place)
                                    when {
                                        targetSub != null -> sub = targetSub
                                        hit.place == SettingsSearch.GROUP_ABOUT -> backupLogsSheetOpen = true
                                        else -> query = ""
                                    }
                                },
                            )
                        }
                    }
                } else if (!showAccountsGroup && !showPlaybackGroup && !showAppearanceGroup && !showDownloadsGroup && !matchLyrics && !matchSys && !showAboutGroup) {
                    Text(
                        text = stringResource(R.string.settings_search_empty),
                        color = OrpheusColors.TextMuted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }

            Spacer(Modifier.height(bottomBarsSpace() + 20.dp))
        }
    }
}

@Composable
private fun StudioTelemetryGrid(
    onAudioEngine: () -> Unit,
    onEqCurve: () -> Unit,
    onTransition: () -> Unit,
    onScrubber: () -> Unit,
) {
    val ctx = LocalContext.current
    val localActive = LocalPlayer.active.value
    val metered = DataSaver.metered
    val streamQ = getStreamingQuality(ctx, metered)
    val qualityTag = when (streamQ) {
        StreamingQuality.VERY_HIGH -> "320K"
        StreamingQuality.HIGH -> "160K"
        StreamingQuality.NORMAL -> "96K"
        StreamingQuality.LOW -> "24K"
        StreamingQuality.AUTO -> "AUTO"
    }
    val engineHeadline = if (localActive) "24/32 PCM" else "WEBVIEW"
    val engineDetail = if (localActive) "DSP · $qualityTag" else "DYNAMICS · $qualityTag"

    val eqOn = EqualizerPref.enabled
    val eqHeadline = if (eqOn) stringResource(eqPresetLabel(EqualizerPref.preset)).uppercase() else "BYPASS"
    val eqDetail = if (eqOn) "PRE ${dbText(EqualizerPref.preamp)} dB" else "FLAT · 0 dB"

    val transHeadline = when (TransitionPref.mode) {
        TransitionMode.AUTOMIX -> "AUTOMIX"
        TransitionMode.CROSSFADE -> "${CrossfadePref.seconds}S FADE"
        TransitionMode.OFF -> "OFF"
    }
    val transDetail = when (TransitionPref.mode) {
        TransitionMode.AUTOMIX -> if (AutoMix.harmonic) "HARMONIC" else "BEAT SYNC"
        TransitionMode.CROSSFADE -> "LINEAR"
        TransitionMode.OFF -> "0S GAP"
    }

    val scrubHeadline = when (ScrubberStylePref.style) {
        ScrubberStyle.WAVE_96 -> "WAVE 96"
        ScrubberStyle.CLEAN_RAIL -> "CLEAN RAIL"
    }
    val collageTag = when (CollageStylePref.style) {
        CollageStyle.MOSAIC_5 -> "MOSAIC 5"
        CollageStyle.GALLERY_6 -> "GALLERY 6"
        CollageStyle.CLASSIC_3 -> "CLASSIC 3"
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TelemetryTile(
                label = "AUDIO ENGINE",
                value = engineHeadline,
                detail = engineDetail,
                active = true,
                accentColor = if (localActive) Color(0xFF4ADE80) else OrpheusColors.SpotifyBrand,
                onClick = onAudioEngine,
                modifier = Modifier.weight(1f),
            )
            TelemetryTile(
                label = "EQ CURVE",
                value = eqHeadline,
                detail = eqDetail,
                active = eqOn,
                accentColor = if (eqOn) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                onClick = onEqCurve,
                trailing = {
                    EqCurvePreviewCanvas(
                        gains = EqualizerPref.gains,
                        enabled = eqOn,
                        modifier = Modifier
                            .size(width = 44.dp, height = 20.dp),
                    )
                },
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TelemetryTile(
                label = "TRANSITION",
                value = transHeadline,
                detail = transDetail,
                active = TransitionPref.mode != TransitionMode.OFF,
                accentColor = if (TransitionPref.mode != TransitionMode.OFF) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                onClick = onTransition,
                modifier = Modifier.weight(1f),
            )
            TelemetryTile(
                label = "SCRUBBER",
                value = scrubHeadline,
                detail = collageTag,
                active = true,
                accentColor = OrpheusColors.AccentCoral,
                onClick = onScrubber,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TelemetryTile(
    label: String,
    value: String,
    detail: String,
    active: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .clip(CONSOLE_SHAPE)
            .background(OrpheusColors.Surface)
            .border(1.dp, OrpheusColors.HairlineBorder, CONSOLE_SHAPE)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (active) accentColor else OrpheusColors.TextMuted),
                )
                Text(
                    text = label,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                )
            }
            if (trailing != null) trailing()
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = value,
            color = OrpheusColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = detail,
            color = OrpheusColors.TextMuted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun SettingsSubPage(
    sub: String,
    navController: NavController,
    onOpenSub: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val session by Extensions.sessionSource.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
    ) {
        when (sub) {
            SUB_TRANSITIONS -> {
                TransitionsRow()
            }

            SUB_AUDIO -> {
                Section(R.string.settings_section_playback)
                val ext = remember(registry, session) { Extensions.sectionPlacement(SettingSection.PLAYBACK) }
                ext?.let { ExtensionSectionSettings(it) }
                if (ext?.hidesAppQuality != true) {
                    StreamingQualityPicker(title = R.string.quality_streaming_wifi_title)
                    StreamingQualityPicker(cellular = true, title = R.string.quality_streaming_cell_title)
                }
                TransitionsLink(onOpen = { onOpenSub(SUB_TRANSITIONS) })
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { navController.navigate(Routes.Equalizer.route) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text(stringResource(R.string.equalizer_title), color = AppText, fontSize = 16.sp)
                    Text(stringResource(R.string.equalizer_settings_detail), color = AppMuted, fontSize = 12.sp)
                }
                OptionRow(
                    label = stringResource(R.string.settings_autoplay_title),
                    detail = stringResource(R.string.settings_autoplay_detail),
                    checked = AutoplayPref.on,
                    onChecked = { AutoplayPref.set(ctx, it) },
                )
                OptionRow(
                    label = stringResource(R.string.settings_release_notify),
                    detail = stringResource(R.string.settings_release_notify_detail),
                    checked = NewReleaseNotifier.on,
                    onChecked = { NewReleaseNotifier.setOn(ctx, it) },
                )
                Section(R.string.settings_section_controls)
                var keepPlaying by remember { mutableStateOf(PlaybackService.keepsPlayingOnClose(ctx)) }
                OptionRow(
                    label = stringResource(R.string.settings_keep_playing_title),
                    detail = stringResource(R.string.settings_keep_playing_detail),
                    checked = keepPlaying,
                    onChecked = { keepPlaying = it; PlaybackService.setKeepsPlayingOnClose(ctx, it) },
                )
                if (com.music.spotui.data.api.Features.PODCASTS) {
                    SponsorBlockSettings()
                }
            }

            SUB_APPEARANCE -> {
                Section(R.string.settings_group_appearance)
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    ScrubberStyleCard()
                    CollageStyleCard()
                }
            }

            SUB_DOWNLOAD_QUALITY -> {
                Section(R.string.settings_section_downloads)
                val ext = remember(registry) { Extensions.sectionPlacement(SettingSection.DOWNLOADS) }
                if (ext?.hidesAppQuality != true) DownloadQualityPicker()
                DownloadSourcePicker()
                ext?.let { ExtensionSectionSettings(it) }
                if (Extensions.sources(Action.AUDIO_SOURCE).isNotEmpty()) {
                    SourcesBlock(Action.AUDIO_SOURCE, navController)
                }
                if (Extensions.sources(Action.DOWNLOAD_SOURCE).isNotEmpty()) {
                    SourcesBlock(Action.DOWNLOAD_SOURCE, navController)
                }
                ProxySection()
            }

            SUB_STORAGE -> {
                Section(R.string.settings_section_storage)
                StorageRows()
                OptionRow(
                    label = stringResource(R.string.settings_download_lyrics_title),
                    detail = stringResource(R.string.settings_download_lyrics_detail),
                    checked = LyricsOfflinePref.on,
                    onChecked = { LyricsOfflinePref.set(ctx, it) },
                )
                OptionRow(
                    label = stringResource(R.string.settings_download_sync_title),
                    detail = stringResource(R.string.settings_download_sync_detail),
                    checked = DownloadSyncPref.on,
                    onChecked = { DownloadSyncPref.set(ctx, it) },
                )
                if (OfflineStore.tracks.isNotEmpty()) RemoveDownloadsRow()
            }

            SUB_LYRICS -> {
                Section(R.string.settings_section_lyrics)
                LyricsTranslationRow()
                var wordSync by remember { mutableStateOf(isLyricsWordSync(ctx)) }
                OptionRow(
                    label = stringResource(R.string.lyrics_word_sync_title),
                    detail = stringResource(if (wordSync) R.string.lyrics_word_sync_on else R.string.lyrics_word_sync_off),
                    checked = wordSync,
                    onChecked = {
                        wordSync = it
                        setLyricsWordSync(ctx, it)
                        LyricsApi.wordSync = it
                        LyricsApi.forgetAll()
                    },
                )
                var lyricsExtra by remember { mutableStateOf(isLyricsExtraSources(ctx)) }
                OptionRow(
                    label = stringResource(R.string.lyrics_extra_title),
                    detail = stringResource(R.string.lyrics_extra_summary),
                    checked = lyricsExtra,
                    onChecked = {
                        lyricsExtra = it
                        setLyricsExtraSources(ctx, it)
                        LyricsApi.extraSources = it
                        LyricsApi.extraSourcesOff = !it
                        LyricsApi.forgetAll()
                    },
                )
                OptionRow(
                    label = stringResource(R.string.settings_lyrics_keep_awake_title),
                    detail = stringResource(R.string.settings_lyrics_keep_awake_detail),
                    checked = LyricsKeepAwakePref.on,
                    onChecked = { LyricsKeepAwakePref.set(ctx, it) },
                )
            }

            SUB_SYSTEM -> {
                Section(R.string.settings_group_appearance_system)
                LanguageRow()
                Section(R.string.settings_section_data)
                OptionRow(
                    label = stringResource(R.string.energy_saver_title),
                    detail = stringResource(R.string.energy_saver_summary),
                    checked = energy.manualSaver,
                    onChecked = EnergySettings::setSaver,
                )
                OptionRow(
                    label = stringResource(R.string.data_saver_title),
                    detail = stringResource(R.string.data_saver_summary),
                    checked = DataSaver.enabled,
                    onChecked = DataSaver::set,
                )
                var exempt by remember { mutableStateOf(BatteryExemption.isExempt(ctx)) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    exempt = BatteryExemption.isExempt(ctx)
                }
                OptionRow(
                    label = stringResource(R.string.background_playback_title),
                    detail = stringResource(if (exempt) R.string.background_playback_on else R.string.background_playback_off),
                    checked = exempt,
                    onChecked = {
                        if (exempt) ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        else BatteryExemption.request(ctx)
                    },
                )
                if (BatteryExemption.isSamsung()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { BatteryExemption.openAppSettings(ctx) }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Text(stringResource(R.string.background_playback_open), color = AppText, fontSize = 16.sp)
                        Text(stringResource(R.string.background_playback_samsung), color = AppMuted, fontSize = 12.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(bottomBarsSpace()))
    }
}

@Composable
private fun SettingsGroupHeader(title: String) {
    Text(
        text = title.uppercase(),
        color = OrpheusColors.TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.9.sp,
        style = TextStyle(fontFeatureSettings = "tnum"),
        modifier = Modifier.padding(top = 14.dp, bottom = 7.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CONSOLE_SHAPE)
            .background(OrpheusColors.Surface)
            .border(1.dp, OrpheusColors.HairlineBorder, CONSOLE_SHAPE),
        content = content,
    )
}

/**
 * Visual radio selector for Hub player scrubber style (`Адаптивная волна 96` vs `Чистая лента`) in `4 / ОФОРМЛЕНИЕ`.
 */
@Composable
private fun ScrubberStyleCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val current = ScrubberStylePref.style
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CONSOLE_SHAPE)
            .background(OrpheusColors.Surface)
            .border(1.dp, OrpheusColors.HairlineBorder, CONSOLE_SHAPE)
            .padding(14.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_scrubber_style_title),
            color = OrpheusColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = stringResource(R.string.settings_scrubber_style_detail),
            color = OrpheusColors.TextSecondary,
            fontSize = 11.5.sp,
        )
        Spacer(Modifier.height(10.dp))
        ScrubberStyleOptionRow(
            title = stringResource(R.string.settings_scrubber_wave64),
            style = ScrubberStyle.WAVE_96,
            selected = current == ScrubberStyle.WAVE_96,
            onClick = { ScrubberStylePref.set(ctx, ScrubberStyle.WAVE_96) },
        )
        Spacer(Modifier.height(8.dp))
        ScrubberStyleOptionRow(
            title = stringResource(R.string.settings_scrubber_clean_rail),
            style = ScrubberStyle.CLEAN_RAIL,
            selected = current == ScrubberStyle.CLEAN_RAIL,
            onClick = { ScrubberStylePref.set(ctx, ScrubberStyle.CLEAN_RAIL) },
        )
    }
}

@Composable
private fun ScrubberStyleOptionRow(
    title: String,
    style: ScrubberStyle,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) CONSOLE_ACTIVE_BG else OrpheusColors.SurfaceElevated
    val border = if (selected) OrpheusColors.AccentCoral else OrpheusColors.HairlineBorder
    val borderWidth = if (selected) 1.5.dp else 1.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CONSOLE_SHAPE)
            .background(bg)
            .border(borderWidth, border, CONSOLE_SHAPE)
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .border(
                        width = if (selected) 2.dp else 1.5.dp,
                        color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                        shape = CircleShape,
                    ),
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(OrpheusColors.AccentCoral),
                    )
                }
            }
            Text(
                text = title,
                color = if (selected) OrpheusColors.TextPrimary else Color(0xFFD0D6E4),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Spacer(Modifier.height(10.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (style == ScrubberStyle.WAVE_96) 28.dp else 22.dp),
        ) {
            when (style) {
                ScrubberStyle.WAVE_96 -> drawWave64Scrubber(
                    fraction = 0.44f,
                    barCount = com.music.spotui.data.preferences.ScrubberGeometry.WAVE_96_BAR_COUNT,
                    unplayedColor = Color(0xFF2B344D),
                )
                ScrubberStyle.CLEAN_RAIL -> drawCleanRailScrubber(
                    fraction = 0.44f,
                    unplayedColor = Color(0xFF2B344D),
                )
            }
        }
    }
}

/**
 * Visual radio selector for Hub playlist/liked collage header layout (`Мозаика 5`, `Галерея 6`, `Классика 3`).
 */
@Composable
private fun CollageStyleCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val current = CollageStylePref.style
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CONSOLE_SHAPE)
            .background(OrpheusColors.Surface)
            .border(1.dp, OrpheusColors.HairlineBorder, CONSOLE_SHAPE)
            .padding(14.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_collage_style_title),
            color = OrpheusColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = stringResource(R.string.settings_collage_style_detail),
            color = OrpheusColors.TextSecondary,
            fontSize = 11.5.sp,
        )
        Spacer(Modifier.height(10.dp))
        listOf(
            CollageStyle.MOSAIC_5 to R.string.settings_collage_mosaic_5,
            CollageStyle.GALLERY_6 to R.string.settings_collage_gallery_6,
            CollageStyle.CLASSIC_3 to R.string.settings_collage_classic_3,
        ).forEachIndexed { idx, (style, labelRes) ->
            if (idx > 0) Spacer(Modifier.height(8.dp))
            val selected = current == style
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CONSOLE_SHAPE)
                    .background(if (selected) CONSOLE_ACTIVE_BG else OrpheusColors.SurfaceElevated)
                    .border(if (selected) 1.5.dp else 1.dp, if (selected) OrpheusColors.AccentCoral else OrpheusColors.HairlineBorder, CONSOLE_SHAPE)
                    .clickable { CollageStylePref.set(ctx, style) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .border(
                            width = if (selected) 2.dp else 1.5.dp,
                            color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                            shape = CircleShape,
                        ),
                ) {
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(OrpheusColors.AccentCoral),
                        )
                    }
                }
                Text(
                    text = stringResource(labelRes),
                    color = if (selected) OrpheusColors.TextPrimary else Color(0xFFD0D6E4),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = when (style) {
                        CollageStyle.MOSAIC_5 -> "5x"
                        CollageStyle.GALLERY_6 -> "6x"
                        CollageStyle.CLASSIC_3 -> "3x"
                    },
                    color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.14f) else OrpheusColors.Surface)
                        .border(1.dp, if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.4f) else OrpheusColors.HairlineBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsCardDivider() {
    HorizontalDivider(
        color = OrpheusColors.Divider,
        thickness = 1.dp,
    )
}

@Composable
private fun SettingsAccountRow(
    dotColor: Color,
    title: String,
    subtitle: String,
    subtitleColor: Color,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = subtitleColor,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = OrpheusColors.TextMuted,
        )
    }
}

@Composable
private fun SettingsCardRow(
    title: String,
    subtitle: String,
    subtitleColor: Color = OrpheusColors.TextSecondary,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
        ) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = subtitleColor,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = OrpheusColors.TextMuted,
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChecked)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = OrpheusColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = OrpheusColors.AccentCoral,
                uncheckedThumbColor = OrpheusColors.TextSecondary,
                uncheckedTrackColor = OrpheusColors.SurfaceRaised,
                uncheckedBorderColor = OrpheusColors.HairlineBorder,
            ),
        )
    }
}

@Composable
private fun SourcesBlock(action: Action, navController: NavController) {
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val audio = action == Action.AUDIO_SOURCE
    if (remember(registry) { Extensions.sources(action).isEmpty() }) return
    Section(if (audio) R.string.sources_audio_title else R.string.sources_download_title)
    SourceOrderList(action, spotifyLast = audio, look = SourceLook.Classic, onOpen = { navController.navigate(installedRoute(it)) })
    Text(
        stringResource(if (audio) R.string.sources_audio_footer else R.string.sources_download_footer),
        color = AppMuted,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    if (audio) HorizontalDivider(color = OrpheusColors.Divider, modifier = Modifier.padding(top = 8.dp))
}

@Composable
internal fun Section(title: Int) {
    Text(
        stringResource(title).uppercase(),
        color = OrpheusColors.AccentCoral,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun TransitionsLink(onOpen: () -> Unit) {
    val seconds = CrossfadePref.seconds
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_transitions_title), color = AppText, fontSize = 16.sp)
            Text(stringResource(R.string.settings_transitions_detail), color = AppMuted, fontSize = 12.sp)
        }
        Text(
            when (TransitionPref.mode) {
                TransitionMode.AUTOMIX -> stringResource(R.string.settings_automix_title)
                TransitionMode.CROSSFADE -> stringResource(R.string.settings_transition_crossfade_value, seconds)
                TransitionMode.OFF -> stringResource(R.string.settings_crossfade_off)
            },
            color = OrpheusColors.AccentCoral,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 12.dp),
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = AppMuted)
    }
}

@Composable
private fun TransitionModeCard(
    title: String,
    badge: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(8.dp)
    val bg = if (selected) Color(0xFF191E2D) else OrpheusColors.Surface
    val border = if (selected) OrpheusColors.AccentCoral else OrpheusColors.HairlineBorder
    val borderWidth = if (selected) 1.5.dp else 1.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(borderWidth, border, shape)
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .border(
                        width = if (selected) 2.dp else 1.5.dp,
                        color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                        shape = CircleShape,
                    ),
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(OrpheusColors.AccentCoral),
                    )
                }
            }
            Text(
                text = title,
                color = if (selected) OrpheusColors.TextPrimary else Color(0xFFD0D6E4),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = badge,
                color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.14f) else OrpheusColors.SurfaceRaised)
                    .border(
                        width = 1.dp,
                        color = if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.4f) else OrpheusColors.HairlineBorder,
                        shape = RoundedCornerShape(6.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Text(
            text = description,
            color = if (selected) OrpheusColors.TextSecondary else OrpheusColors.TextMuted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 28.dp, top = 6.dp),
        )
        if (selected && extraContent != null) {
            HorizontalDivider(
                color = OrpheusColors.Divider,
                thickness = 1.dp,
                modifier = Modifier.padding(top = 12.dp, bottom = 10.dp),
            )
            extraContent()
        }
    }
}

@Composable
private fun TransitionsRow() {
    val ctx = LocalContext.current
    val transition = TransitionPref
    val automix = AutoMix
    val mode = transition.mode
    var intro by remember { mutableStateOf(false) }

    val studioShape = RoundedCornerShape(8.dp)

    @Composable
    fun ConsoleChip(label: String, selected: Boolean, onClick: () -> Unit) = Text(
        label,
        color = if (selected) Color.White else OrpheusColors.TextPrimary,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .clip(studioShape)
            .background(if (selected) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
            .border(
                width = 1.dp,
                color = if (selected) OrpheusColors.AccentCoral else OrpheusColors.HairlineBorder,
                shape = studioShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_transitions_detail),
            color = OrpheusColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )

        TransitionModeCard(
            title = stringResource(R.string.settings_crossfade_off),
            badge = "0 s",
            description = stringResource(R.string.settings_transition_off_detail),
            selected = mode == TransitionMode.OFF,
            onClick = { transition.set(ctx, TransitionMode.OFF) },
        )

        TransitionModeCard(
            title = stringResource(R.string.settings_transition_crossfade_short),
            badge = if (mode == TransitionMode.CROSSFADE) {
                stringResource(R.string.settings_crossfade_seconds, CrossfadePref.seconds)
            } else {
                "1–${CrossfadePref.MAX} s"
            },
            description = stringResource(R.string.settings_transition_crossfade_detail),
            selected = mode == TransitionMode.CROSSFADE,
            onClick = { transition.set(ctx, TransitionMode.CROSSFADE) },
            extraContent = {
                CrossfadeSlider(
                    accent = OrpheusColors.AccentCoral,
                    text = OrpheusColors.TextPrimary,
                    muted = OrpheusColors.TextSecondary,
                )
            },
        )

        TransitionModeCard(
            title = stringResource(R.string.settings_automix_title),
            badge = "DJ",
            description = stringResource(R.string.settings_transition_automix_detail),
            selected = mode == TransitionMode.AUTOMIX,
            onClick = {
                transition.set(ctx, TransitionMode.AUTOMIX)
                if (!AutoMixIntro.seen) intro = true
            },
            extraContent = {
                Text(
                    text = stringResource(R.string.settings_automix_detail),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
                autoMixReasonText(automix.whyNot())?.let {
                    Text(
                        text = stringResource(it),
                        color = OrpheusColors.AccentCoral,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
        )
    }
    if (mode == TransitionMode.AUTOMIX) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(studioShape)
                .background(OrpheusColors.Surface)
                .border(1.dp, OrpheusColors.HairlineBorder, studioShape),
        ) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_session),
                subtitle = stringResource(R.string.settings_automix_session_detail),
                checked = automix.sessionDj,
                onChecked = automix::changeSessionDj,
            )
            SettingsCardDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_segue),
                subtitle = stringResource(R.string.settings_automix_segue_detail),
                checked = automix.segue,
                onChecked = automix::changeSegue,
            )
            SettingsCardDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_album_order),
                subtitle = stringResource(R.string.settings_automix_album_order_detail),
                checked = automix.albumOrder,
                onChecked = automix::changeAlbumOrder,
            )
            if (com.music.spotui.data.api.Features.PODCASTS) {
                SettingsCardDivider()
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_automix_podcasts),
                    subtitle = stringResource(R.string.settings_automix_podcasts_detail),
                    checked = automix.mixPodcasts,
                    onChecked = automix::changeMixPodcasts,
                )
            }
            SettingsCardDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_harmonic),
                subtitle = stringResource(R.string.settings_automix_harmonic_detail),
                checked = automix.harmonic,
                onChecked = automix::changeHarmonic,
            )
            SettingsCardDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_eq),
                subtitle = stringResource(R.string.settings_automix_eq_detail),
                checked = automix.djEq,
                onChecked = automix::changeDjEq,
            )
            SettingsCardDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_show),
                subtitle = stringResource(R.string.settings_automix_show_detail),
                checked = automix.showInPlayer,
                onChecked = automix::changeShowInPlayer,
            )
            SettingsCardDivider()
            SettingsSwitchRow(
                title = stringResource(R.string.settings_automix_mobile_data),
                subtitle = stringResource(R.string.settings_automix_mobile_data_detail),
                checked = automix.analyzeOnMobileData,
                onChecked = automix::changeAnalyzeOnMobileData,
            )
        }

        @OptIn(ExperimentalLayoutApi::class)
        @Composable
        fun Choices(title: Int, detail: Int?, labels: List<Int>, selected: Int, pick: (Int) -> Unit) =
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(stringResource(title), color = OrpheusColors.TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                detail?.let {
                    Text(stringResource(it), color = OrpheusColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 10.dp),
                ) {
                    labels.forEachIndexed { i, l -> ConsoleChip(stringResource(l), selected == i) { pick(i) } }
                }
            }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(studioShape)
                .background(OrpheusColors.Surface)
                .border(1.dp, OrpheusColors.HairlineBorder, studioShape),
        ) {
            Choices(
                R.string.settings_automix_on_next,
                R.string.settings_automix_on_next_detail,
                listOf(R.string.settings_automix_next_cut, R.string.settings_automix_next_quick, R.string.settings_automix_next_full),
                automix.nextStyle,
                automix::changeNextStyle,
            )
            SettingsCardDivider()
            Choices(
                R.string.settings_automix_style,
                R.string.settings_automix_style_detail,
                listOf(R.string.settings_automix_style_blend, R.string.settings_automix_style_cut, R.string.settings_automix_style_fade),
                automix.style,
                automix::changeStyle,
            )
            SettingsCardDivider()
            Choices(
                R.string.settings_automix_length,
                R.string.settings_automix_length_detail,
                listOf(R.string.settings_automix_length_short, R.string.settings_automix_length_auto, R.string.settings_automix_length_long),
                automix.mixLength,
                automix::changeMixLength,
            )
            SettingsCardDivider()
            Choices(
                R.string.settings_automix_tempo,
                R.string.settings_automix_tempo_detail,
                listOf(R.string.settings_automix_tempo_strict, R.string.settings_automix_tempo_normal, R.string.settings_automix_tempo_wide),
                automix.tempoRange,
                automix::changeTempoRange,
            )
            if (automix.showInPlayer) {
                SettingsCardDivider()
                Choices(
                    R.string.settings_automix_pulse,
                    null,
                    listOf(R.string.settings_crossfade_off, R.string.settings_automix_pulse_subtle, R.string.settings_automix_pulse_strong),
                    automix.pulseLevel,
                    automix::changePulseLevel,
                )
            }
            SettingsCardDivider()
            AutoMixCacheRow()
        }
    }
    if (intro) {
        AlertDialog(
            onDismissRequest = { intro = false; AutoMixIntro.markSeen() },
            containerColor = OrpheusColors.SurfaceRaised,
            title = { Text(stringResource(R.string.settings_automix_intro_title), color = AppText) },
            text = { Text(stringResource(R.string.settings_automix_intro_text), color = AppMuted) },
            confirmButton = {
                TextButton(onClick = { intro = false; AutoMixIntro.markSeen() }) {
                    Text(stringResource(R.string.settings_automix_intro_ok), color = OrpheusColors.AccentCoral)
                }
            },
        )
    }
}

@Composable
private fun AutoMixCacheRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val bytes by produceState<Long?>(null, refresh) {
        value = withContext(Dispatchers.IO) { AutoMix.cacheBytes() }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_automix_cache), color = AppText, fontSize = 16.sp)
            Text(
                bytes?.let { stringResource(R.string.settings_automix_cache_detail, Formatter.formatShortFileSize(ctx, it)) }.orEmpty(),
                color = AppMuted,
                fontSize = 12.sp,
            )
        }
        TextButton(
            enabled = (bytes ?: 0L) > 0L,
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { AutoMix.clearCache() }
                    refresh++
                }
            },
        ) { Text(stringResource(R.string.settings_automix_cache_clear), color = OrpheusColors.AccentCoral) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageRow() {
    val ctx = LocalContext.current
    val current = remember { AppLanguage.current(ctx) }
    var picking by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.language_auto)
    fun label(tag: String) = if (tag == AppLanguage.SYSTEM) auto else AppLanguage.nativeName(tag)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { picking = true }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_item_app_language_title), color = AppText, fontSize = 16.sp)
        Text(label(current), color = AppMuted, fontSize = 12.sp)
    }
    if (picking) {
        ModalBottomSheet(
            onDismissRequest = { picking = false },
            containerColor = OrpheusColors.Surface,
        ) {
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                item {
                    Text(
                        stringResource(R.string.settings_item_app_language_title),
                        color = AppText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    Text(
                        stringResource(R.string.language_partial_note),
                        color = AppMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                    )
                }
                items(AppLanguage.AVAILABLE.size) { i ->
                    val tag = AppLanguage.AVAILABLE[i]
                    val selected = tag == current
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable {
                                picking = false
                                if (!selected) {
                                    AppLanguage.apply(ctx, tag)
                                    generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
                                        .filterIsInstance<Activity>().firstOrNull()?.recreate()
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(label(tag), color = if (selected) OrpheusColors.AccentCoral else AppText, fontSize = 16.sp)
                            if (tag == AppLanguage.SYSTEM) {
                                Text(stringResource(R.string.language_auto_detail), color = AppMuted, fontSize = 12.sp)
                            }
                        }
                        if (selected) Icon(Icons.Default.Check, null, tint = OrpheusColors.AccentCoral)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsTranslationRow() {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getLyricTranslateLang(ctx)) }
    var picking by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.language_auto)
    fun label(tag: String) = if (tag == AppLanguage.SYSTEM) auto else AppLanguage.nativeName(tag)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { picking = true }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.lyrics_translation_title), color = AppText, fontSize = 16.sp)
        Text(label(current), color = AppMuted, fontSize = 12.sp)
    }
    if (picking) {
        ModalBottomSheet(
            onDismissRequest = { picking = false },
            containerColor = OrpheusColors.Surface,
        ) {
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                item {
                    Text(
                        stringResource(R.string.lyrics_translation_title),
                        color = AppText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    Text(
                        stringResource(R.string.lyrics_translation_detail),
                        color = AppMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                    )
                }
                items(AppLanguage.AVAILABLE.size) { i ->
                    val tag = AppLanguage.AVAILABLE[i]
                    val selected = tag == current
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable {
                                picking = false
                                if (!selected) {
                                    current = tag
                                    setLyricTranslateLang(ctx, tag)
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Text(label(tag), color = if (selected) OrpheusColors.AccentCoral else AppText, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (selected) Icon(Icons.Default.Check, null, tint = OrpheusColors.AccentCoral)
                    }
                }
            }
        }
    }
}

@Composable
internal fun cacheSizeLabel(mb: Int): String =
    if (mb >= 1024) stringResource(R.string.settings_storage_gb, mb / 1024) else stringResource(R.string.settings_storage_mb, mb)

@Composable
private fun StorageRows() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = AppStorage
    var refresh by remember { mutableIntStateOf(0) }
    var clearing by remember { mutableStateOf(false) }
    val usage by produceState<AppStorage.Usage?>(null, refresh) { value = storage.usage(ctx) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_storage_media_cache), color = AppText, fontSize = 16.sp)
        val open = storage.mediaCacheMbOpen
        Text(
            stringResource(if (open != null && open != storage.mediaCacheMb) R.string.settings_storage_media_cache_restart else R.string.settings_storage_media_cache_detail),
            color = AppMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            for (mb in storage.MEDIA_CACHE_CHOICES) {
                val selected = storage.mediaCacheMb == mb
                Text(
                    cacheSizeLabel(mb),
                    color = if (selected) Color.White else AppText,
                    fontSize = 13.5.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier
                        .clip(CONSOLE_SHAPE)
                        .background(if (selected) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
                        .border(1.dp, if (selected) OrpheusColors.AccentCoral else OrpheusColors.HairlineBorder, CONSOLE_SHAPE)
                        .clickable { storage.chooseMediaCacheMb(mb) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !clearing) {
                clearing = true
                scope.launch {
                    storage.clearCaches(ctx)
                    clearing = false
                    refresh++
                    Toast.makeText(ctx, ctx.getString(R.string.settings_storage_cleared), Toast.LENGTH_SHORT).show()
                }
            }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_storage_clear_cache), color = AppText, fontSize = 16.sp)
        Text(
            usage?.let { stringResource(R.string.settings_storage_clear_cache_detail, Formatter.formatShortFileSize(ctx, it.caches)) }.orEmpty(),
            color = AppMuted,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun RemoveDownloadsRow() {
    val ctx = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    val size = Formatter.formatShortFileSize(ctx, OfflineStore.totalBytes())
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { ask = true }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_item_remove_downloads_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.downloads_size, size), color = AppMuted, fontSize = 12.sp)
    }
    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            containerColor = OrpheusColors.SurfaceRaised,
            title = { Text(stringResource(R.string.settings_storage_remove_downloads_dialog_title), color = AppText) },
            text = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_description), color = AppMuted) },
            confirmButton = {
                TextButton(
                    onClick = {
                        ask = false
                        OfflineDownloader.removeAll()
                    },
                ) { Text(stringResource(R.string.playlist_entity_remove_download_dialog_positive_button), color = OrpheusColors.AccentCoral) }
            },
            dismissButton = {
                TextButton(onClick = { ask = false }) {
                    Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
                }
            },
        )
    }
}

@Composable
internal fun OptionRow(
    label: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChecked: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChecked)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = AppText, fontSize = 16.sp)
            Text(detail, color = AppMuted, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = OrpheusColors.AccentCoral,
                uncheckedThumbColor = OrpheusColors.TextSecondary,
                uncheckedTrackColor = OrpheusColors.SurfaceRaised,
                uncheckedBorderColor = OrpheusColors.HairlineBorder,
            ),
        )
    }
}

/**
 * Hands the exported diagnostic report to the share sheet.
 */
internal fun shareDiagnosticReport(context: Context, file: File) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Orpheus diagnostic report")
    }
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
    if (uri != null) {
        send.type = "application/octet-stream"
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } else {
        send.putExtra(Intent.EXTRA_TEXT, "Orpheus diagnostic report: ${file.absolutePath}")
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
