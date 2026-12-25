package com.music.spotui.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import com.music.spotui.ai.DjGatewayPrefs
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.AppStorage
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NewReleaseNotifier
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AndroidBackupStorageAdapter
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.BackupResult
import com.music.spotui.data.preferences.CollageStyle
import com.music.spotui.data.preferences.CollageStylePref
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.DoubleLikePref
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.data.preferences.FlacDownloadSource
import com.music.spotui.data.preferences.FlacFallbackMode
import com.music.spotui.data.preferences.ImportPreview
import com.music.spotui.data.preferences.LoudnessNormPref
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.preferences.MiniPlayerStyle
import com.music.spotui.data.preferences.MiniPlayerStylePref
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.data.preferences.SettingsBackup
import com.music.spotui.data.preferences.SingleCoverStyle
import com.music.spotui.data.preferences.SingleCoverStylePref
import com.music.spotui.data.preferences.StreamingQuality
import com.music.spotui.data.preferences.TransitionPref
import com.music.spotui.data.preferences.TransitionPref.Mode as TransitionMode
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.getFlacDownloadSource
import com.music.spotui.data.preferences.getFlacFallbackMode
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.data.preferences.isLyricsAiTranslate
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.isLyricsHumanTranslate
import com.music.spotui.data.preferences.isLyricsWordSync
import com.music.spotui.data.preferences.isWifiFlacUpgradeEnabled
import com.music.spotui.data.preferences.isYtmAccountPlaybackEnabled
import com.music.spotui.data.preferences.setFlacFallbackMode
import com.music.spotui.data.preferences.setLyricTranslateLang
import com.music.spotui.data.preferences.setLyricsAiTranslate
import com.music.spotui.data.preferences.setLyricsExtraSources
import com.music.spotui.data.preferences.setLyricsHumanTranslate
import com.music.spotui.data.preferences.setLyricsWordSync
import com.music.spotui.data.preferences.setWifiFlacUpgradeEnabled
import com.music.spotui.data.preferences.setYtmAccountPlaybackEnabled
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.di.Graph
import com.music.spotui.di.SessionActions
import com.music.spotui.di.YtmAudioResolver
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.components.AccountsList
import com.music.spotui.ui.components.AutoMixIntro
import com.music.spotui.ui.components.CrossfadeSlider
import com.music.spotui.ui.components.DownloadNetworkModePicker
import com.music.spotui.ui.components.DownloadQualityPicker
import com.music.spotui.video.YouTubeSource
import com.music.spotui.ui.components.FlacDownloadSourcePicker
import com.music.spotui.ui.components.ProxySection
import com.music.spotui.ui.components.StreamingQualityPicker
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.autoMixReasonText
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.navigateSingleTop
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.OrpheusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

private val SUB_ACCOUNTS get() = SettingsSearch.SUB_ACCOUNTS
private val SUB_AI_API get() = SettingsSearch.SUB_AI_API
private val SUB_AUDIO get() = SettingsSearch.SUB_AUDIO
private val SUB_TRANSITIONS get() = SettingsSearch.SUB_TRANSITIONS
private val SUB_APPEARANCE get() = SettingsSearch.SUB_APPEARANCE
private val SUB_DOWNLOADS get() = SettingsSearch.SUB_DOWNLOADS
private val SUB_DOWNLOAD_QUALITY get() = SettingsSearch.SUB_DOWNLOAD_QUALITY
private val SUB_STORAGE get() = SettingsSearch.SUB_STORAGE
private val SUB_LYRICS get() = SettingsSearch.SUB_LYRICS
private val SUB_SYSTEM get() = SettingsSearch.SUB_SYSTEM
private val SUB_ABOUT get() = SettingsSearch.SUB_ABOUT
private const val SUB_DATA = "data"
private const val SUB_TRANSFER = "transfer"

/** SharedPreferences contract for showing the compact "Моя неделя" stats row on Hub Home (default true). */
internal object HubStatsPrefs {
    const val PREFS_NAME = "orpheus_hub_stats"
    const val KEY_SHOW_HOME_STATS = "show_home_stats"

    fun isHomeStatsVisible(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_HOME_STATS, true)

    fun setHomeStatsVisible(context: Context, visible: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHOW_HOME_STATS, visible)
            .apply()
    }
}

private val TONAL_SURFACE = Color(0xFF15161C)
private val TONAL_SURFACE_ELEVATED = OrpheusColors.SurfaceElevated
private val TONAL_SURFACE_SELECTED = Color(0xFF1D1F28)
private val DOWNLOADS_CARD_BG = Color(0xFF15161C)
private val DOWNLOADS_INNER_BG = Color(0xFF13141B)
private val DOWNLOADS_CARD_BORDER = Color(0x14FFFFFF)
private val DOWNLOADS_CORAL = Color(0xFFFF5474)
private val DOWNLOADS_CORAL_INK = Color(0xFF280910)
private val TONAL_OUTER_RADIUS = 20.dp
private val TONAL_INNER_RADIUS = 6.dp
private val TONAL_GAP = 3.dp

private fun segmentedShape(index: Int, count: Int): RoundedCornerShape = when {
    count <= 1 -> RoundedCornerShape(TONAL_OUTER_RADIUS)
    index == 0 -> RoundedCornerShape(
        topStart = TONAL_OUTER_RADIUS,
        topEnd = TONAL_OUTER_RADIUS,
        bottomStart = TONAL_INNER_RADIUS,
        bottomEnd = TONAL_INNER_RADIUS,
    )
    index == count - 1 -> RoundedCornerShape(
        topStart = TONAL_INNER_RADIUS,
        topEnd = TONAL_INNER_RADIUS,
        bottomStart = TONAL_OUTER_RADIUS,
        bottomEnd = TONAL_OUTER_RADIUS,
    )
    else -> RoundedCornerShape(TONAL_INNER_RADIUS)
}

/**
 * Orpheus Settings — Variant B ("Warm Tonal Surfaces", FigCraft `3_Settings_B_Root` & `4_Settings_B_Appearance`):
 * Clean two-level category architecture with soft borderless tonal blocks (`20 dp` outer / `6 dp` inner / `3 dp` gap),
 * top `Accounts & services` warm ribbon, borderless search, and dedicated category sub-screens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navController: NavController,
    initialSub: String? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val accountStatus by AccountRepository.status.collectAsStateWithLifecycle()
    val aiConfig by AiConfigStore.config.collectAsStateWithLifecycle()
    val energy by EnergySettings.state.collectAsStateWithLifecycle()

    var sub by rememberSaveable(initialSub) { mutableStateOf(initialSub) }
    var subFromDownloads by rememberSaveable { mutableStateOf(false) }
    var transferFromData by rememberSaveable { mutableStateOf(false) }
    var openedFromSearch by rememberSaveable { mutableStateOf(false) }
    var highlightSettingId by rememberSaveable { mutableStateOf<String?>(null) }

    val handleBack: () -> Unit = {
        when {
            openedFromSearch && sub != null -> {
                sub = null
                openedFromSearch = false
                highlightSettingId = null
                subFromDownloads = false
                transferFromData = false
            }
            sub == SUB_TRANSITIONS -> sub = SUB_AUDIO
            sub == SUB_TRANSFER && transferFromData -> {
                sub = SUB_DATA
                transferFromData = false
            }
            sub == SUB_TRANSFER -> {
                sub = SUB_ABOUT
                transferFromData = false
            }
            (sub == SUB_DOWNLOAD_QUALITY || sub == SUB_STORAGE) && subFromDownloads -> {
                sub = SUB_DOWNLOADS
                subFromDownloads = false
            }
            sub != null -> {
                sub = null
                subFromDownloads = false
                transferFromData = false
            }
            else -> navController.popBackStack()
        }
    }

    BackHandler(enabled = sub != null) { handleBack() }

    if (sub == SUB_AI_API) {
        SettingsAiApiScreen(onBack = { sub = null })
        return
    }

    var query by rememberSaveable { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty() && sub == null) { query = "" }

    var spotifyAccountsSheetOpen by remember { mutableStateOf(false) }
    var ytmSignInOpen by remember { mutableStateOf(false) }
    var ytmAccountDialogOpen by remember { mutableStateOf(false) }

    val storageSnapshot by AppStorage.usageFlow.collectAsStateWithLifecycle()
    LaunchedEffect(sub) {
        AppStorage.refreshUsage(ctx)
    }
    val storageUsage = remember(storageSnapshot) {
        val m = storageSnapshot.mediaBytes
        val i = storageSnapshot.imagesBytes
        val a = storageSnapshot.automixBytes
        if (m != null && i != null && a != null) AppStorage.Usage(m, a, i) else null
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
                TonalDivider()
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .statusBarsPadding(),
    ) {
        val headerTitle = when (sub) {
            SUB_ACCOUNTS -> stringResource(R.string.settings_group_accounts)
            SUB_AUDIO -> stringResource(R.string.settings_group_playback_video)
            SUB_TRANSITIONS -> stringResource(R.string.settings_transitions_title)
            SUB_APPEARANCE -> stringResource(R.string.settings_group_appearance)
            SUB_DOWNLOADS, SUB_DOWNLOAD_QUALITY -> stringResource(R.string.settings_group_downloads_sources)
            SUB_STORAGE -> stringResource(R.string.settings_offline_cache_title)
            SUB_LYRICS -> stringResource(R.string.settings_lyrics_row_title)
            SUB_DATA -> "Приватность и данные"
            SUB_TRANSFER -> "Перенос данных"
            SUB_SYSTEM -> stringResource(R.string.settings_language_refresh_title)
            SUB_ABOUT -> stringResource(R.string.settings_group_about)
            else -> stringResource(R.string.settings_title)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 6.dp),
        ) {
            IconButton(onClick = handleBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.accessibility_navigate_back),
                    tint = OrpheusColors.TextPrimary,
                )
            }
            Text(
                text = headerTitle,
                color = OrpheusColors.TextPrimary,
                fontSize = if (sub == null) 24.sp else 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
        }

        if (sub != null) {
            SettingsSubPage(
                sub = sub!!,
                navController = navController,
                storageUsage = storageUsage,
                highlightSettingId = highlightSettingId,
                onHighlightConsumed = { highlightSettingId = null },
                onOpenSub = { target ->
                    openedFromSearch = false
                    subFromDownloads = sub == SUB_DOWNLOADS || sub == SUB_DOWNLOAD_QUALITY
                    transferFromData = sub == SUB_DATA && target == SUB_TRANSFER
                    sub = target
                },
                onOpenSpotifyAccount = {
                    if (accountStatus.spotifyConnected) spotifyAccountsSheetOpen = true
                    else SessionActions.requestSpotifyLogin()
                },
                onOpenYtmAccount = {
                    if (accountStatus.ytmConnected) ytmAccountDialogOpen = true
                    else ytmSignInOpen = true
                },
            )
            return@Column
        }

        // Borderless Warm Tonal Search Bar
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
            shape = RoundedCornerShape(18.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = TONAL_SURFACE,
                unfocusedContainerColor = TONAL_SURFACE,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                focusedTextColor = OrpheusColors.TextPrimary,
                unfocusedTextColor = OrpheusColors.TextPrimary,
                cursorColor = OrpheusColors.AccentCoral,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
        )

        val trimmedQuery = query.trim()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
        ) {
            if (trimmedQuery.isEmpty()) {
                Spacer(Modifier.height(6.dp))

                // Top warm tonal ribbon: Подключения / Accounts & Services
                TonalGroupHeader("Подключения")
                AccountsWarmRibbon(
                    accountStatus = accountStatus,
                    doubleLikeOn = DoubleLikePref.on,
                    onClick = { sub = SUB_ACCOUNTS },
                )

                // Segmented Tonal Group 1: Музыка (Playback, Quality & Downloads, Lyrics)
                TonalGroupHeader("Музыка")

                val streamSummary = when (getStreamingQuality(ctx, DataSaver.metered)) {
                    StreamingQuality.VERY_HIGH -> "320k"
                    StreamingQuality.HIGH -> "160k"
                    StreamingQuality.NORMAL -> "96k"
                    StreamingQuality.LOW -> "24k"
                    StreamingQuality.AUTO -> "Auto"
                }
                val transSummary = when (TransitionPref.mode) {
                    TransitionMode.AUTOMIX -> stringResource(R.string.settings_automix_title)
                    TransitionMode.CROSSFADE -> stringResource(R.string.settings_transition_crossfade_value, CrossfadePref.seconds)
                    TransitionMode.OFF -> "Переходы: ${stringResource(R.string.settings_crossfade_off).lowercase()}"
                }
                val eqSummary = if (EqualizerPref.enabled) {
                    stringResource(eqPresetLabel(EqualizerPref.preset))
                } else {
                    stringResource(R.string.equalizer_title)
                }

                val dlQuality = getDownloadQuality(ctx)
                val flacSource = getFlacDownloadSource(ctx)
                val flacSourceLabel = when (flacSource) {
                    FlacDownloadSource.AUTO -> "Сервер + телефон"
                    FlacDownloadSource.SERVER_ONLY -> stringResource(R.string.flac_source_server_only)
                    FlacDownloadSource.PHONE_ONLY -> stringResource(R.string.flac_source_phone_only)
                }
                val registry by Extensions.registry.collectAsStateWithLifecycle()
                val statuses by Extensions.statuses.collectAsStateWithLifecycle()
                val errors by Extensions.errors.collectAsStateWithLifecycle()
                val logTick by Extensions.logTick.collectAsStateWithLifecycle()
                val provided by Extensions.provided.collectAsStateWithLifecycle()
                val losslessRunning = remember(registry, logTick, provided, statuses, errors) {
                    Extensions.isRunning(Extensions.BUNDLED_LOSSLESS_ID)
                }
                val dlReadiness = stringResource(downloadSourcesStatusRes(registry, statuses, errors, losslessRunning))
                val dlSubtitle = formatDownloadQualitySummary(
                    quality = dlQuality,
                    flacSourceLabel = flacSourceLabel,
                    mediumLabel = stringResource(R.string.quality_download_medium),
                    lossyLabel = stringResource(R.string.quality_download_lossy),
                    offLabel = stringResource(R.string.quality_download_off),
                    readiness = dlReadiness,
                )
                val lyricsSummary = buildList {
                    if (isLyricsWordSync(ctx)) add("По словам")
                    if (isLyricsHumanTranslate(ctx) || isLyricsAiTranslate(ctx)) add("Перевод")
                    if (LyricsOfflinePref.on) add("Офлайн")
                }.joinToString(" · ").ifBlank { stringResource(R.string.settings_lyrics_row_detail) }

                Column(verticalArrangement = Arrangement.spacedBy(TONAL_GAP)) {
                    TonalCategoryRow(
                        icon = Icons.Outlined.GraphicEq,
                        iconTint = OrpheusColors.AccentCoral,
                        title = stringResource(R.string.settings_group_playback_video),
                        subtitle = "$streamSummary · $transSummary · $eqSummary",
                        shape = segmentedShape(0, 3),
                        onClick = { sub = SUB_AUDIO },
                    )
                    TonalCategoryRow(
                        icon = Icons.Outlined.Download,
                        iconTint = Color(0xFF60A5FA),
                        title = stringResource(R.string.settings_group_downloads_sources),
                        subtitle = dlSubtitle,
                        shape = segmentedShape(1, 3),
                        onClick = { sub = SUB_DOWNLOADS },
                    )
                    TonalCategoryRow(
                        icon = Icons.Outlined.Lyrics,
                        iconTint = Color(0xFFFBBF24),
                        title = stringResource(R.string.settings_lyrics_row_title),
                        subtitle = lyricsSummary,
                        shape = segmentedShape(2, 3),
                        onClick = { sub = SUB_LYRICS },
                    )
                }

                // Segmented Tonal Group 2: Персонализация (Appearance, AI DJ)
                TonalGroupHeader("Персонализация")

                val appearanceSummary = buildString {
                    append(
                        when (MiniPlayerStylePref.style) {
                            MiniPlayerStyle.FROSTED_PILL -> "Плавающий мини-плеер"
                            MiniPlayerStyle.GLASS_STAGE -> "Стеклянный мини-плеер"
                        },
                    )
                    append(" · ")
                    append(
                        when (CollageStylePref.style) {
                            CollageStyle.MOSAIC_5 -> "Мозаика 5"
                            CollageStyle.GALLERY_6 -> "Галерея 6"
                            CollageStyle.CLASSIC_3 -> "Классика 3"
                        },
                    )
                }
                val aiSubtitle = if (aiConfig.isConfigured) {
                    "${aiConfig.provider.displayName} · ${aiConfig.modelId}"
                } else {
                    stringResource(R.string.settings_ai_api_not_configured)
                }

                Column(verticalArrangement = Arrangement.spacedBy(TONAL_GAP)) {
                    TonalCategoryRow(
                        icon = Icons.Outlined.Palette,
                        iconTint = Color(0xFFB794F4),
                        title = stringResource(R.string.settings_group_appearance),
                        subtitle = appearanceSummary,
                        shape = segmentedShape(0, 2),
                        onClick = { sub = SUB_APPEARANCE },
                    )
                    TonalCategoryRow(
                        icon = Icons.Outlined.AutoAwesome,
                        iconTint = if (aiConfig.isConfigured) OrpheusColors.SpotifyBrand else OrpheusColors.TextSecondary,
                        title = stringResource(R.string.settings_ai_api_title),
                        subtitle = aiSubtitle,
                        subtitleColor = if (aiConfig.isConfigured) Color(0xFF4ADE80) else OrpheusColors.TextSecondary,
                        shape = segmentedShape(1, 2),
                        onClick = { sub = SUB_AI_API },
                    )
                }

                // Segmented Tonal Group 3: Приватность и дополнительно
                TonalGroupHeader("Приватность и дополнительно")

                val privacySummary = if (ListenHistory.privateSession) {
                    "Приватная сессия включена"
                } else {
                    val ytmHist = if (com.music.spotui.data.preferences.YtmHistorySyncPref.on) "История YTM: вкл." else "История YTM: выкл."
                    "История в Orpheus · $ytmHist"
                }
                val langTag = remember { AppLanguage.current(ctx) }
                val langLabel = if (langTag == AppLanguage.SYSTEM) stringResource(R.string.language_auto) else AppLanguage.nativeName(langTag)
                val sysSubtitle = buildString {
                    append(langLabel)
                    if (DataSaver.enabled) append(" · Экономия трафика")
                    if (energy.manualSaver) append(" · Экономия энергии")
                }
                val updateStateRoot by com.music.spotui.update.AppUpdateManager.state.collectAsState()
                val updateAvailVer = when (val st = updateStateRoot) {
                    is com.music.spotui.update.UpdateState.Available -> st.release.versionName
                    is com.music.spotui.update.UpdateState.Downloading -> st.release.versionName
                    is com.music.spotui.update.UpdateState.Verifying -> st.release.versionName
                    is com.music.spotui.update.UpdateState.ReadyToInstall -> st.release.versionName
                    is com.music.spotui.update.UpdateState.NeedsInstallPermission -> st.release.versionName
                    else -> null
                }
                val aboutSubtitle = if (updateAvailVer != null) {
                    "${stringResource(R.string.update_settings_root_available)} · $updateAvailVer"
                } else {
                    "Orpheus ${app.myspoti.engine.BuildConfig.VERSION_NAME}"
                }

                Column(verticalArrangement = Arrangement.spacedBy(TONAL_GAP)) {
                    TonalCategoryRow(
                        icon = Icons.Outlined.Storage,
                        iconTint = Color(0xFFFF657E),
                        title = "Приватность и данные",
                        subtitle = privacySummary,
                        shape = segmentedShape(0, 3),
                        onClick = { sub = SUB_DATA },
                    )
                    TonalCategoryRow(
                        icon = Icons.Outlined.Settings,
                        iconTint = OrpheusColors.TextSecondary,
                        title = stringResource(R.string.settings_language_refresh_title),
                        subtitle = sysSubtitle,
                        shape = segmentedShape(1, 3),
                        onClick = { sub = SUB_SYSTEM },
                    )
                    TonalCategoryRow(
                        icon = Icons.Outlined.Info,
                        iconTint = if (updateAvailVer != null) DOWNLOADS_CORAL else OrpheusColors.TextSecondary,
                        title = stringResource(R.string.settings_group_about),
                        subtitle = aboutSubtitle,
                        subtitleColor = if (updateAvailVer != null) Color(0xFFFF8AA0) else OrpheusColors.TextSecondary,
                        shape = segmentedShape(2, 3),
                        onClick = { sub = SUB_ABOUT },
                    )
                }
            } else {
                // Live search across all settings & sub-screens
                val hits = remember(trimmedQuery) {
                    SettingsSearch.search(SettingsSearch.classic, trimmedQuery) { ctx.getString(it) }
                }
                if (hits.isNotEmpty()) {
                    TonalGroupHeader(stringResource(R.string.settings_search))
                    Column(verticalArrangement = Arrangement.spacedBy(TONAL_GAP)) {
                        hits.forEachIndexed { idx, hit ->
                            TonalListRow(
                                title = stringResource(hit.title),
                                subtitle = if (hit.detail != 0) stringResource(hit.detail) else "",
                                shape = segmentedShape(idx, hits.size),
                                onClick = {
                                    subFromDownloads = false
                                    openedFromSearch = true
                                    highlightSettingId = hit.id.takeIf { it.isNotBlank() }
                                    sub = SettingsSearch.subScreenForPlace(hit.place)
                                },
                            )
                        }
                    }
                } else {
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
private fun AccountsWarmRibbon(
    accountStatus: com.music.spotui.data.repository.AccountStatus,
    doubleLikeOn: Boolean,
    onClick: () -> Unit,
) {
    val spLabel = if (accountStatus.spotifyConnected) {
        accountStatus.spotifyUser?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.settings_account_connected_suffix)
    } else {
        stringResource(R.string.settings_account_tap_to_sign_in)
    }
    val ytmLabel = if (accountStatus.ytmConnected) {
        accountStatus.ytmUser?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.settings_account_connected_suffix)
    } else {
        stringResource(R.string.settings_account_tap_to_sign_in)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF211B2E), TONAL_SURFACE),
                ),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.settings_group_accounts),
                color = OrpheusColors.TextPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    if (doubleLikeOn) R.string.settings_double_like_on_short
                    else R.string.settings_double_like_off_short,
                ),
                color = if (doubleLikeOn) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (doubleLikeOn) OrpheusColors.AccentCoral.copy(alpha = 0.16f)
                        else OrpheusColors.SurfaceRaised,
                    )
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = OrpheusColors.TextMuted,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ServiceStatusPill(
                dotColor = if (accountStatus.spotifyConnected) OrpheusColors.SpotifyBrand else OrpheusColors.TextMuted,
                name = "Spotify",
                status = spLabel,
                connected = accountStatus.spotifyConnected,
                modifier = Modifier.weight(1f),
            )
            ServiceStatusPill(
                dotColor = if (accountStatus.ytmConnected) OrpheusColors.YouTubeMusicBrand else OrpheusColors.TextMuted,
                name = "YT Music",
                status = ytmLabel,
                connected = accountStatus.ytmConnected,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ServiceStatusPill(
    dotColor: Color,
    name: String,
    status: String,
    connected: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1C1826))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = OrpheusColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = status,
                color = if (connected) OrpheusColors.TextSecondary else OrpheusColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TonalGroupHeader(title: String) {
    Text(
        text = title,
        color = OrpheusColors.TextSecondary,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
        modifier = Modifier.padding(top = 18.dp, bottom = 8.dp, start = 4.dp),
    )
}

@Composable
private fun TonalCategoryRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    shape: Shape,
    subtitleColor: Color = OrpheusColors.TextSecondary,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TONAL_SURFACE)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(iconTint.copy(alpha = 0.14f)),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        ) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
private fun TonalListRow(
    title: String,
    subtitle: String,
    shape: Shape,
    subtitleColor: Color = OrpheusColors.TextSecondary,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TONAL_SURFACE)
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
                fontSize = 15.sp,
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
        if (trailing != null) {
            trailing()
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = OrpheusColors.TextMuted,
            )
        }
    }
}

@Composable
private fun TonalStatusInfoRow(
    title: String,
    subtitle: String,
    badge: String,
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TONAL_SURFACE)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = title,
                color = OrpheusColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text(
                    text = badge,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            color = OrpheusColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

internal fun formatDownloadQualitySummary(
    quality: DownloadQuality,
    flacSourceLabel: String,
    mediumLabel: String = "320 kbps (MP3/AAC)",
    lossyLabel: String = "AAC (низкое качество)",
    offLabel: String,
    readiness: String,
): String = when (quality) {
    DownloadQuality.FLAC -> "FLAC · $flacSourceLabel"
    DownloadQuality.MEDIUM -> "$mediumLabel · $readiness"
    DownloadQuality.LOSSY -> "$lossyLabel · YouTube Music"
    DownloadQuality.OFF -> "$offLabel · $readiness"
}

@Composable
private fun TonalSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    shape: Shape,
    subtitleMaxLines: Int = 2,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onChecked: (Boolean) -> Unit,
) {
    val bgColor = if (highlighted) OrpheusColors.AccentCoral.copy(alpha = 0.16f) else TONAL_SURFACE
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(bgColor)
            .then(if (highlighted) Modifier.border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.65f), shape) else Modifier)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChecked)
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
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = OrpheusColors.AccentCoral,
                uncheckedThumbColor = OrpheusColors.TextSecondary,
                uncheckedTrackColor = OrpheusColors.SurfaceRaised,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun TonalAccountRow(
    dotColor: Color,
    title: String,
    subtitle: String,
    subtitleColor: Color,
    shape: Shape,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TONAL_SURFACE)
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
                fontSize = 15.sp,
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
private fun TonalDivider() {
    HorizontalDivider(
        color = OrpheusColors.Divider,
        thickness = 1.dp,
    )
}

@Composable
private fun SettingsSubPage(
    sub: String,
    navController: NavController,
    storageUsage: AppStorage.Usage?,
    highlightSettingId: String? = null,
    onHighlightConsumed: () -> Unit = {},
    onOpenSub: (String) -> Unit,
    onOpenSpotifyAccount: () -> Unit,
    onOpenYtmAccount: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val accountStatus by AccountRepository.status.collectAsStateWithLifecycle()
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val session by Extensions.sessionSource.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val anchorRequesters = remember(sub) { mutableMapOf<String, androidx.compose.foundation.relocation.BringIntoViewRequester>() }
    fun requesterFor(id: String) = anchorRequesters.getOrPut(id) { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var activeHighlight by remember(sub, highlightSettingId) { mutableStateOf(highlightSettingId) }

    LaunchedEffect(sub, highlightSettingId) {
        if (highlightSettingId.isNullOrBlank()) return@LaunchedEffect
        delay(120L)
        anchorRequesters[highlightSettingId]?.bringIntoView()
        delay(1800L)
        activeHighlight = null
        onHighlightConsumed()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(scrollState)
            .navigationBarsPadding(),
    ) {
        when (sub) {
            SUB_ACCOUNTS -> {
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
                Column(
                    verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    TonalAccountRow(
                        dotColor = OrpheusColors.SpotifyBrand,
                        title = "Spotify",
                        subtitle = spotifySubtitle,
                        subtitleColor = if (accountStatus.spotifyConnected) Color(0xFF4ADE80) else OrpheusColors.TextSecondary,
                        shape = segmentedShape(0, 3),
                        onClick = onOpenSpotifyAccount,
                    )
                    TonalAccountRow(
                        dotColor = OrpheusColors.YouTubeMusicBrand,
                        title = "YouTube Music",
                        subtitle = ytmSubtitle,
                        subtitleColor = if (accountStatus.ytmConnected) Color(0xFFF06277) else OrpheusColors.TextSecondary,
                        shape = segmentedShape(1, 3),
                        onClick = onOpenYtmAccount,
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_double_like_title),
                        subtitle = stringResource(R.string.settings_double_like_detail),
                        checked = DoubleLikePref.on,
                        shape = segmentedShape(2, 3),
                        onChecked = { DoubleLikePref.set(ctx, it) },
                    )
                }
            }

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

                val eqSubtitle = if (EqualizerPref.enabled) {
                    "${stringResource(eqPresetLabel(EqualizerPref.preset))} · ${dbText(EqualizerPref.preamp)} dB"
                } else {
                    stringResource(R.string.equalizer_settings_detail)
                }
                val transSubtitle = when (TransitionPref.mode) {
                    TransitionMode.AUTOMIX -> stringResource(R.string.settings_automix_title)
                    TransitionMode.CROSSFADE -> stringResource(R.string.settings_transition_crossfade_value, CrossfadePref.seconds)
                    TransitionMode.OFF -> stringResource(R.string.settings_crossfade_off)
                }
                var keepPlaying by remember { mutableStateOf(PlaybackService.keepsPlayingOnClose(ctx)) }
                val ytmSignedIn by YtmSessionManager.signedIn.collectAsStateWithLifecycle()
                var ytmAccountPlayback by remember { mutableStateOf(isYtmAccountPlaybackEnabled(ctx)) }

                Column(
                    verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    TonalListRow(
                        title = stringResource(R.string.equalizer_title),
                        subtitle = eqSubtitle,
                        subtitleColor = if (EqualizerPref.enabled) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                        shape = segmentedShape(0, 8),
                        onClick = { navController.navigate(Routes.Equalizer.route) },
                    )
                    TonalListRow(
                        title = stringResource(R.string.settings_transitions_title),
                        subtitle = transSubtitle,
                        subtitleColor = if (TransitionPref.mode != TransitionMode.OFF) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                        shape = segmentedShape(1, 8),
                        onClick = { onOpenSub(SUB_TRANSITIONS) },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_loudness_norm_title),
                        subtitle = stringResource(R.string.settings_loudness_norm_detail),
                        checked = LoudnessNormPref.on,
                        shape = segmentedShape(2, 8),
                        onChecked = { LoudnessNormPref.set(ctx, it) },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_canvas_clips_title),
                        subtitle = stringResource(R.string.settings_canvas_clips_detail),
                        checked = energy.canvasEnabled && MusicVideoPref.on,
                        shape = segmentedShape(3, 8),
                        onChecked = { enabled ->
                            EnergySettings.setCanvasEnabled(enabled)
                            MusicVideoPref.set(ctx, enabled)
                        },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_autoplay_title),
                        subtitle = stringResource(R.string.settings_autoplay_detail),
                        checked = AutoplayPref.on,
                        shape = segmentedShape(4, 8),
                        onChecked = { AutoplayPref.set(ctx, it) },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_release_notify),
                        subtitle = stringResource(R.string.settings_release_notify_detail),
                        checked = NewReleaseNotifier.on,
                        shape = segmentedShape(5, 8),
                        onChecked = { NewReleaseNotifier.setOn(ctx, it) },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_keep_playing_title),
                        subtitle = stringResource(R.string.settings_keep_playing_detail),
                        checked = keepPlaying,
                        shape = segmentedShape(6, 8),
                        onChecked = {
                            keepPlaying = it
                            PlaybackService.setKeepsPlayingOnClose(ctx, it)
                        },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_ytm_account_playback_title),
                        subtitle = stringResource(
                            if (ytmSignedIn) R.string.settings_ytm_account_playback_detail
                            else R.string.settings_ytm_account_playback_signed_out,
                        ),
                        checked = ytmAccountPlayback && ytmSignedIn,
                        enabled = ytmSignedIn,
                        shape = segmentedShape(7, 8),
                        subtitleMaxLines = 4,
                        modifier = Modifier.bringIntoViewRequester(requesterFor("ytm_account_playback")),
                        highlighted = activeHighlight == "ytm_account_playback",
                        onChecked = { on ->
                            if (ytmSignedIn) {
                                ytmAccountPlayback = on
                                setYtmAccountPlaybackEnabled(ctx, on)
                                YouTubeSource.clearAccountCaches()
                                YtmAudioResolver.forgetAll()
                            }
                        },
                    )
                }
                if (com.music.spotui.data.api.Features.PODCASTS) {
                    SponsorBlockSettings()
                }
            }

            SUB_APPEARANCE -> {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    MiniPlayerStyleCard()
                    CollageStyleCard()
                    SingleCoverStyleCard()
                }
            }

            SUB_DOWNLOADS, SUB_DOWNLOAD_QUALITY -> {
                DownloadsSettingsContent(
                    navController = navController,
                    storageUsage = storageUsage,
                    onOpenSub = onOpenSub,
                )
            }

            SUB_STORAGE -> {
                Section(R.string.settings_section_storage)
                StorageRows()
                Column(
                    verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    val hasDownloads = OfflineStore.tracks.isNotEmpty()
                    val count = if (hasDownloads) 4 else 3
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_download_lyrics_title),
                        subtitle = stringResource(R.string.settings_download_lyrics_detail),
                        checked = LyricsOfflinePref.on,
                        shape = segmentedShape(0, count),
                        onChecked = { LyricsOfflinePref.set(ctx, it) },
                    )
                    // § 5.3: Downloaded Spotify tracks are local-only; never show a misleading parallel-sync toggle.
                    TonalStatusInfoRow(
                        title = stringResource(R.string.settings_download_sync_title),
                        subtitle = stringResource(R.string.settings_download_sync_detail),
                        badge = "Только локально",
                        shape = segmentedShape(1, count),
                        modifier = Modifier.testTag("settings_spotify_download_local_only_row"),
                    )
                    var ytmHistoryExpanded by remember { mutableStateOf(false) }
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_ytm_history_sync_title),
                        subtitle = stringResource(R.string.settings_ytm_history_sync_detail),
                        checked = com.music.spotui.data.preferences.YtmHistorySyncPref.on,
                        subtitleMaxLines = 4,
                        shape = segmentedShape(2, count),
                        modifier = Modifier.bringIntoViewRequester(requesterFor("ytm_history_sync")),
                        highlighted = activeHighlight == "ytm_history_sync",
                        onChecked = { com.music.spotui.data.preferences.YtmHistorySyncPref.set(ctx, it) },
                    )
                    Text(
                        text = if (ytmHistoryExpanded) {
                            "Учитывает приватную сессию и экономию трафика. Приложение не знает, поставлена ли история просмотра на паузу на стороне YouTube, и не гарантирует попадание в Recap. (Скрыть)"
                        } else {
                            "Подробнее о приватности и Recap…"
                        },
                        color = OrpheusColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { ytmHistoryExpanded = !ytmHistoryExpanded }
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    if (hasDownloads) {
                        RemoveDownloadsRow(shape = segmentedShape(3, 4))
                    }
                }
            }

            SUB_LYRICS -> {
                val aiConfig by AiConfigStore.config.collectAsStateWithLifecycle()
                var wordSync by remember { mutableStateOf(isLyricsWordSync(ctx)) }
                var lyricsExtra by remember { mutableStateOf(isLyricsExtraSources(ctx)) }
                var humanTranslate by remember { mutableStateOf(isLyricsHumanTranslate(ctx)) }
                var aiTranslate by remember { mutableStateOf(isLyricsAiTranslate(ctx)) }
                val aiSummary = if (aiConfig.isConfigured) {
                    stringResource(R.string.lyrics_ai_translate_summary_ready, aiConfig.modelId)
                } else {
                    stringResource(R.string.lyrics_ai_translate_summary_unconfigured)
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    LyricsTranslationRow(shape = segmentedShape(0, 6))
                    TonalSwitchRow(
                        title = stringResource(R.string.lyrics_human_translate_title),
                        subtitle = stringResource(R.string.lyrics_human_translate_summary),
                        checked = humanTranslate,
                        shape = segmentedShape(1, 6),
                        onChecked = {
                            humanTranslate = it
                            setLyricsHumanTranslate(ctx, it)
                        },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.lyrics_ai_translate_title),
                        subtitle = aiSummary,
                        checked = aiTranslate,
                        shape = segmentedShape(2, 6),
                        onChecked = {
                            aiTranslate = it
                            setLyricsAiTranslate(ctx, it)
                        },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.lyrics_word_sync_title),
                        subtitle = stringResource(if (wordSync) R.string.lyrics_word_sync_on else R.string.lyrics_word_sync_off),
                        checked = wordSync,
                        shape = segmentedShape(3, 6),
                        onChecked = {
                            wordSync = it
                            setLyricsWordSync(ctx, it)
                            LyricsApi.wordSync = it
                            LyricsApi.forgetAll()
                        },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.lyrics_extra_title),
                        subtitle = stringResource(R.string.lyrics_extra_summary),
                        checked = lyricsExtra,
                        shape = segmentedShape(4, 6),
                        onChecked = {
                            lyricsExtra = it
                            setLyricsExtraSources(ctx, it)
                            LyricsApi.extraSources = it
                            LyricsApi.extraSourcesOff = !it
                            LyricsApi.forgetAll()
                        },
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.settings_lyrics_keep_awake_title),
                        subtitle = stringResource(R.string.settings_lyrics_keep_awake_detail),
                        checked = LyricsKeepAwakePref.on,
                        shape = segmentedShape(5, 6),
                        onChecked = { LyricsKeepAwakePref.set(ctx, it) },
                    )
                }
            }

            SUB_SYSTEM -> {
                var exempt by remember { mutableStateOf(BatteryExemption.isExempt(ctx)) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    exempt = BatteryExemption.isExempt(ctx)
                }
                val isSamsung = BatteryExemption.isSamsung()
                val itemCount = if (isSamsung) 5 else 4
                Column(
                    verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    LanguageRow(shape = segmentedShape(0, itemCount))
                    TonalSwitchRow(
                        title = stringResource(R.string.energy_saver_title),
                        subtitle = stringResource(R.string.energy_saver_summary),
                        checked = energy.manualSaver,
                        shape = segmentedShape(1, itemCount),
                        onChecked = EnergySettings::setSaver,
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.data_saver_title),
                        subtitle = stringResource(R.string.data_saver_summary),
                        checked = DataSaver.enabled,
                        shape = segmentedShape(2, itemCount),
                        onChecked = DataSaver::set,
                    )
                    TonalSwitchRow(
                        title = stringResource(R.string.background_playback_title),
                        subtitle = stringResource(if (exempt) R.string.background_playback_on else R.string.background_playback_off),
                        checked = exempt,
                        shape = segmentedShape(3, itemCount),
                        onChecked = {
                            if (exempt) ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            else BatteryExemption.request(ctx)
                        },
                    )
                    if (isSamsung) {
                        TonalListRow(
                            title = stringResource(R.string.background_playback_open),
                            subtitle = stringResource(R.string.background_playback_samsung),
                            shape = segmentedShape(4, itemCount),
                            onClick = { BatteryExemption.openAppSettings(ctx) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                TonalDivider()
                Spacer(Modifier.height(6.dp))
                ProxySection()
            }

            SUB_DATA -> {
                var showHomeStats by remember { mutableStateOf(HubStatsPrefs.isHomeStatsVisible(ctx)) }
                var privateSession by remember { mutableStateOf(ListenHistory.privateSession) }
                var gatewayEnabled by remember { mutableStateOf(DjGatewayPrefs.isEnabled(ctx)) }
                var gatewayUrl by remember { mutableStateOf(DjGatewayPrefs.baseUrl(ctx)) }
                var gatewayError by remember { mutableStateOf<String?>(null) }

                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    DataAndPrivacyControls(
                        showHomeStats = showHomeStats,
                        onShowHomeStatsChange = {
                            showHomeStats = it
                            HubStatsPrefs.setHomeStatsVisible(ctx, it)
                        },
                        privateSession = privateSession,
                        onPrivateSessionChange = {
                            com.music.spotui.di.SongPlayer.flushListenSession()
                            privateSession = it
                            ListenHistory.privateSession = it
                            com.music.spotui.di.ConnectMirror.settingChanged()
                            if (it) com.music.spotui.di.YtmHistorySync.reset()
                        },
                        onOpenTransfer = { onOpenSub(SUB_TRANSFER) },
                    )
                    if (DjGatewayPrefs.allowCustom || gatewayUrl.isNotEmpty()) ListenBrainzGatewaySettingsCard(
                        enabled = gatewayEnabled,
                        baseUrl = gatewayUrl,
                        errorMessage = gatewayError,
                        onToggle = { on ->
                            if (!on) {
                                gatewayEnabled = false
                                gatewayError = null
                                DjGatewayPrefs.save(ctx, false, gatewayUrl)
                            } else {
                                gatewayEnabled = true
                                if (gatewayUrl.isNotBlank()) {
                                    val saved = DjGatewayPrefs.save(ctx, true, gatewayUrl)
                                    gatewayError = if (saved) null else "Нужен публичный HTTPS-адрес без логина и параметров."
                                }
                            }
                        },
                        onUrlChange = { next ->
                            gatewayUrl = next
                            gatewayError = null
                        },
                        onSaveUrl = {
                            val ok = DjGatewayPrefs.save(ctx, gatewayEnabled, gatewayUrl)
                            if (ok) {
                                gatewayError = null
                                Toast.makeText(ctx, "Адрес шлюза сохранён", Toast.LENGTH_SHORT).show()
                            } else {
                                gatewayError = "Нужен публичный HTTPS-адрес без логина и параметров."
                            }
                        },
                    )
                }
            }

            SUB_TRANSFER -> {
                DataTransferHost(modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
            }

            SUB_ABOUT -> {
                val updateState by com.music.spotui.update.AppUpdateManager.state.collectAsState()
                var awaitingManualCheck by remember { mutableStateOf(false) }
                LaunchedEffect(updateState, awaitingManualCheck) {
                    if (!awaitingManualCheck) return@LaunchedEffect
                    when (updateState) {
                        is com.music.spotui.update.UpdateState.UpToDate -> {
                            awaitingManualCheck = false
                            Toast.makeText(ctx, ctx.getString(R.string.update_settings_latest), Toast.LENGTH_SHORT).show()
                        }
                        is com.music.spotui.update.UpdateState.Available,
                        is com.music.spotui.update.UpdateState.Error -> {
                            awaitingManualCheck = false
                        }
                        else -> Unit
                    }
                }
                val ruLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]?.language == "ru"
                val updateRowSubtitle = when (val st = updateState) {
                    is com.music.spotui.update.UpdateState.Checking -> stringResource(R.string.update_settings_checking)
                    is com.music.spotui.update.UpdateState.Available -> {
                        val sz = if (st.release.apk.sizeBytes > 0L) " · ${com.music.spotui.update.formatMb(st.release.apk.sizeBytes, ruLocale)}" else ""
                        "${stringResource(R.string.update_available_title, st.release.versionName)}$sz"
                    }
                    is com.music.spotui.update.UpdateState.Downloading ->
                        stringResource(R.string.update_banner_downloading, st.release.versionName, st.percent)
                    is com.music.spotui.update.UpdateState.Verifying -> stringResource(R.string.update_verifying)
                    is com.music.spotui.update.UpdateState.ReadyToInstall ->
                        stringResource(R.string.update_ready_title, st.release.versionName)
                    is com.music.spotui.update.UpdateState.NeedsInstallPermission ->
                        stringResource(R.string.update_ready_title, st.release.versionName)
                    is com.music.spotui.update.UpdateState.Error -> st.message
                    is com.music.spotui.update.UpdateState.UpToDate,
                    com.music.spotui.update.UpdateState.Idle -> stringResource(R.string.update_settings_latest)
                }
                val hasActionableUpdate = updateState is com.music.spotui.update.UpdateState.Available ||
                    updateState is com.music.spotui.update.UpdateState.ReadyToInstall ||
                    updateState is com.music.spotui.update.UpdateState.NeedsInstallPermission
                Column(
                    verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(segmentedShape(0, 5))
                            .background(if (hasActionableUpdate) Color(0xFF181922) else TONAL_SURFACE)
                            .border(
                                1.dp,
                                if (hasActionableUpdate) Color(0x4DFF5474) else DOWNLOADS_CARD_BORDER,
                                segmentedShape(0, 5),
                            )
                            .clickable {
                                when (val st = updateState) {
                                    is com.music.spotui.update.UpdateState.Available,
                                    is com.music.spotui.update.UpdateState.Downloading,
                                    is com.music.spotui.update.UpdateState.Verifying,
                                    is com.music.spotui.update.UpdateState.ReadyToInstall,
                                    is com.music.spotui.update.UpdateState.NeedsInstallPermission ->
                                        com.music.spotui.update.AppUpdateManager.openUpdateSheet(ctx)
                                    else -> {
                                        awaitingManualCheck = true
                                        com.music.spotui.update.AppUpdateManager.checkForUpdates(ctx, manual = true)
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.update_settings_title),
                                    color = OrpheusColors.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (hasActionableUpdate) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(DOWNLOADS_CORAL),
                                    )
                                }
                            }
                            Text(
                                text = updateRowSubtitle,
                                color = if (hasActionableUpdate) Color(0xFFFF8AA0) else OrpheusColors.TextSecondary,
                                fontSize = 12.5.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (hasActionableUpdate) {
                            val pillLabel = if (updateState is com.music.spotui.update.UpdateState.ReadyToInstall) {
                                stringResource(R.string.update_action_install_short)
                            } else {
                                stringResource(R.string.update_action_update)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(DOWNLOADS_CORAL)
                                    .clickable {
                                        when (val st = updateState) {
                                            is com.music.spotui.update.UpdateState.ReadyToInstall ->
                                                com.music.spotui.update.AppUpdateManager.installNow(ctx, st.release, st.apkFile)
                                            else ->
                                                com.music.spotui.update.AppUpdateManager.openUpdateSheet(ctx)
                                        }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = pillLabel,
                                    color = DOWNLOADS_CORAL_INK,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                    TonalListRow(
                        title = stringResource(R.string.update_whats_new_in, app.myspoti.engine.BuildConfig.VERSION_NAME),
                        subtitle = stringResource(R.string.update_settings_changelog_sub),
                        shape = segmentedShape(1, 5),
                        onClick = { com.music.spotui.update.AppUpdateManager.openCurrentWhatsNew(ctx) },
                    )
                    TonalListRow(
                        title = stringResource(R.string.settings_about_orpheus_version),
                        subtitle = stringResource(R.string.update_settings_version_tap, app.myspoti.engine.BuildConfig.VERSION_NAME),
                        shape = segmentedShape(2, 5),
                        onClick = {
                            awaitingManualCheck = true
                            com.music.spotui.update.AppUpdateManager.checkForUpdates(ctx, manual = true)
                        },
                    )
                    TonalListRow(
                        title = "Перенос данных",
                        subtitle = "Экспорт и восстановление настроек, категорий и истории",
                        shape = segmentedShape(3, 5),
                        onClick = { onOpenSub(SUB_TRANSFER) },
                    )
                    TonalListRow(
                        title = stringResource(R.string.diagnostic_export_title),
                        subtitle = stringResource(R.string.diagnostic_export_detail),
                        shape = segmentedShape(4, 5),
                        onClick = {
                            val file = runCatching { Logbook.export(ctx) }.getOrNull()
                            if (file != null) shareDiagnosticReport(ctx, file)
                            else Toast.makeText(ctx, ctx.getString(R.string.diagnostic_export_failed), Toast.LENGTH_SHORT).show()
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    TonalListRow(
                        title = stringResource(R.string.restart_player_title),
                        subtitle = stringResource(R.string.restart_player_detail),
                        shape = segmentedShape(0, 1),
                        onClick = {
                            MyspotiRuntime.host.reload()
                            Toast.makeText(ctx, ctx.getString(R.string.restart_player_done), Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(bottomBarsSpace()))
    }
}

@Composable
private fun TonalRadioDot(selected: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.22f) else OrpheusColors.SurfaceRaised),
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
}

/**
 * Hub MiniPlayer style (`FROSTED_PILL` Variant A default / `GLASS_STAGE` Variant B) with previews.
 */
@Composable
private fun MiniPlayerStyleCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val current = MiniPlayerStylePref.style
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
            .background(TONAL_SURFACE)
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_mini_player_style_title),
            color = OrpheusColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = stringResource(R.string.settings_mini_player_style_detail),
            color = OrpheusColors.TextSecondary,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
        MiniPlayerStyleOptionRow(
            title = stringResource(R.string.settings_mini_player_frosted_pill),
            style = MiniPlayerStyle.FROSTED_PILL,
            selected = current == MiniPlayerStyle.FROSTED_PILL,
            onClick = { MiniPlayerStylePref.set(ctx, MiniPlayerStyle.FROSTED_PILL) },
        )
        Spacer(Modifier.height(8.dp))
        MiniPlayerStyleOptionRow(
            title = stringResource(R.string.settings_mini_player_glass_stage),
            style = MiniPlayerStyle.GLASS_STAGE,
            selected = current == MiniPlayerStyle.GLASS_STAGE,
            onClick = { MiniPlayerStylePref.set(ctx, MiniPlayerStyle.GLASS_STAGE) },
        )
    }
}

@Composable
private fun MiniPlayerStyleOptionRow(
    title: String,
    style: MiniPlayerStyle,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isPill = style == MiniPlayerStyle.FROSTED_PILL
    val previewShape = if (isPill) {
        RoundedCornerShape(14.dp)
    } else {
        RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 9.dp, bottomEnd = 9.dp)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) TONAL_SURFACE_SELECTED else TONAL_SURFACE_ELEVATED)
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TonalRadioDot(selected)
            Text(
                text = title,
                color = if (selected) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(10.dp))

        // Miniature Hub MiniPlayer preview
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isPill) 6.dp else 0.dp)
                .height(46.dp)
                .clip(previewShape)
                .background(if (isPill) Color(0xFF0F1016) else Color(0xFF101219))
                .border(0.75.dp, Color.White.copy(alpha = if (isPill) 0.12f else 0.06f), previewShape),
        ) {
            if (isPill) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFF281A33), Color(0xFF0F1016), Color(0xFF1A2438)),
                                start = Offset.Zero,
                                end = Offset(500f, 120f),
                            ),
                        ),
                )
                // Subtle top specular highlight
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .height(1.dp)
                        .background(Color.White.copy(alpha = 0.22f)),
                )
            } else {
                // FigCraft GlassStage diagonal color gradient + 2 bokeh spots + 0.38 dark glass veil
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val c0 = Color(0xFFE11D48)
                    val c1 = Color(0xFF9F1239)
                    drawRect(
                        brush = Brush.linearGradient(
                            colorStops = arrayOf(
                                0.0f to c0.copy(alpha = 0.52f),
                                0.42f to c1.copy(alpha = 0.36f),
                                1.0f to Color(0xF5101219),
                            ),
                            start = Offset(0f, size.height * 0.15f),
                            end = Offset(size.width, size.height * 0.85f),
                        ),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c0.copy(alpha = 0.58f), c1.copy(alpha = 0.25f), Color.Transparent),
                            center = Offset(size.width * 0.22f, size.height * 0.54f),
                            radius = size.width * 0.34f,
                        ),
                        radius = size.width * 0.34f,
                        center = Offset(size.width * 0.22f, size.height * 0.54f),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c1.copy(alpha = 0.22f), Color.Transparent),
                            center = Offset(size.width * 0.70f, size.height * 0.86f),
                            radius = size.width * 0.34f,
                        ),
                        radius = size.width * 0.34f,
                        center = Offset(size.width * 0.70f, size.height * 0.86f),
                    )
                    drawRect(Color(0xFF0A0B10).copy(alpha = 0.38f))
                }
                // Top-edge progress bar (White -> Coral #FF4F6D)
                Canvas(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(2.2.dp),
                ) {
                    drawRect(Color.White.copy(alpha = 0.14f))
                    val fillW = size.width * 0.55f
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.White.copy(alpha = 0.90f), OrpheusColors.AccentCoral),
                            startX = 0f,
                            endX = fillW,
                        ),
                        size = size.copy(width = fillW),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 9.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(OrpheusColors.AccentCoral, Color(0xFF7C3AED)),
                            ),
                        ),
                )
                Spacer(Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.58f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.White.copy(alpha = 0.85f)),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.36f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(Color.White.copy(alpha = 0.45f)),
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.FavoriteBorder,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(if (isPill) Color.White.copy(alpha = 0.16f) else Color.Transparent),
                ) {
                    Icon(
                        imageVector = Icons.Default.Pause,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            if (isPill) {
                // Inset bottom progress bar
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.5.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(999.dp)),
                ) {
                    Box(Modifier.weight(0.55f).fillMaxHeight().background(Color.White.copy(alpha = 0.9f)))
                    Box(Modifier.weight(0.45f).fillMaxHeight().background(Color.White.copy(alpha = 0.18f)))
                }
            }
        }
    }
}

/**
 * 3) Hub playlist/liked collage header layout (`MOSAIC_5`, `GALLERY_6`, `CLASSIC_3`).
 */
@Composable
private fun CollageStyleCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val current = CollageStylePref.style
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
            .background(TONAL_SURFACE)
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_collage_style_title),
            color = OrpheusColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = stringResource(R.string.settings_collage_style_detail),
            color = OrpheusColors.TextSecondary,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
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
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) TONAL_SURFACE_SELECTED else TONAL_SURFACE_ELEVATED)
                    .clickable { CollageStylePref.set(ctx, style) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                TonalRadioDot(selected)
                CollageMiniPreview(style)
                Text(
                    text = stringResource(labelRes),
                    color = if (selected) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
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
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.16f) else TONAL_SURFACE)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun CollageMiniPreview(style: CollageStyle) {
    val tileA = Color(0xFF5D468A)
    val tileB = Color(0xFFA8446C)
    val tileC = Color(0xFF345E8C)
    val tileD = Color(0xFF7D5342)
    val tileE = Color(0xFF3E7268)
    Box(
        modifier = Modifier
            .size(width = 58.dp, height = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A090E)),
    ) {
        when (style) {
            CollageStyle.MOSAIC_5 -> {
                // Mirrors Mosaic5Backdrop: 5 asymmetric tilted editorial cards
                Box(
                    Modifier
                        .size(22.dp)
                        .offset(x = (-3).dp, y = (-3).dp)
                        .graphicsLayer { rotationZ = -11f }
                        .clip(RoundedCornerShape(4.dp))
                        .background(tileA),
                )
                Box(
                    Modifier
                        .size(20.dp)
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-2).dp)
                        .graphicsLayer { rotationZ = 10f }
                        .clip(RoundedCornerShape(4.dp))
                        .background(tileC),
                )
                Box(
                    Modifier
                        .size(18.dp)
                        .align(Alignment.BottomStart)
                        .offset(x = 2.dp, y = 4.dp)
                        .graphicsLayer { rotationZ = 6.5f }
                        .clip(RoundedCornerShape(3.dp))
                        .background(tileD),
                )
                Box(
                    Modifier
                        .size(19.dp)
                        .align(Alignment.BottomEnd)
                        .offset(x = (-1).dp, y = 3.dp)
                        .graphicsLayer { rotationZ = -7.5f }
                        .clip(RoundedCornerShape(3.dp))
                        .background(tileE),
                )
                Box(
                    Modifier
                        .size(23.dp)
                        .align(Alignment.TopCenter)
                        .offset(y = 5.dp)
                        .graphicsLayer { rotationZ = -2f }
                        .clip(RoundedCornerShape(4.dp))
                        .background(tileB),
                )
            }
            CollageStyle.GALLERY_6 -> {
                // Mirrors Gallery6Backdrop: 3x2 grid scaled & tilted -3°
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.12f
                            scaleY = 1.12f
                            rotationZ = -3f
                        }
                        .padding(3.dp),
                ) {
                    val palette = listOf(tileA, tileB, tileC, tileD, tileE, tileA)
                    repeat(2) { r ->
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                            repeat(3) { c ->
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(2.5.dp))
                                        .background(palette[r * 3 + c]),
                                )
                            }
                        }
                    }
                }
            }
            CollageStyle.CLASSIC_3 -> {
                // Mirrors Classic3Backdrop: 3 large tilted overlapping cinema tiles
                Box(
                    Modifier
                        .size(25.dp)
                        .offset(x = (-4).dp, y = (-2).dp)
                        .graphicsLayer { rotationZ = -13f }
                        .clip(RoundedCornerShape(4.dp))
                        .background(tileA),
                )
                Box(
                    Modifier
                        .size(26.dp)
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-3).dp)
                        .graphicsLayer { rotationZ = 12f }
                        .clip(RoundedCornerShape(4.dp))
                        .background(tileC),
                )
                Box(
                    Modifier
                        .size(25.dp)
                        .align(Alignment.TopCenter)
                        .offset(y = 4.dp)
                        .graphicsLayer { rotationZ = -2.5f }
                        .clip(RoundedCornerShape(4.dp))
                        .background(tileB),
                )
            }
        }
        // Subtle bottom scrim + coral glow matching HubCollageCinemaHeader
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.55f to Color(0x660A090E),
                        1.0f to Color(0xCC0A090E),
                    ),
                ),
        )
    }
}

/**
 * 4) Sharp unblurred single-cover playlist header style (`FULL_BLEED` / `CENTERED`).
 */
@Composable
private fun SingleCoverStyleCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val current = SingleCoverStylePref.style
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
            .background(TONAL_SURFACE)
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_single_cover_style_title),
            color = OrpheusColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = stringResource(R.string.settings_single_cover_style_detail),
            color = OrpheusColors.TextSecondary,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(12.dp))
        SingleCoverOptionRow(
            title = stringResource(R.string.settings_single_cover_full_bleed),
            style = SingleCoverStyle.FULL_BLEED,
            selected = current == SingleCoverStyle.FULL_BLEED,
            onClick = { SingleCoverStylePref.set(ctx, SingleCoverStyle.FULL_BLEED) },
        )
        Spacer(Modifier.height(8.dp))
        SingleCoverOptionRow(
            title = stringResource(R.string.settings_single_cover_centered),
            style = SingleCoverStyle.CENTERED,
            selected = current == SingleCoverStyle.CENTERED,
            onClick = { SingleCoverStylePref.set(ctx, SingleCoverStyle.CENTERED) },
        )
    }
}

@Composable
private fun SingleCoverOptionRow(
    title: String,
    style: SingleCoverStyle,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isFullBleed = style == SingleCoverStyle.FULL_BLEED
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) TONAL_SURFACE_SELECTED else TONAL_SURFACE_ELEVATED)
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TonalRadioDot(selected)
            Text(
                text = title,
                color = if (selected) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(10.dp))

        // Realistic miniature playlist header preview (← + service pill + artwork + title + action row)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(114.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(OrpheusColors.Background)
                .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)),
        ) {
            if (isFullBleed) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFE05372), Color(0xFF7B3FA0), Color(0xFF212F4D)),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0x660A090E),
                                0.35f to Color(0x140A090E),
                                0.72f to Color(0xCC0A090E),
                                1.0f to OrpheusColors.Background,
                            ),
                        ),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0xFF3B244B),
                                0.60f to Color(0xFF1D1528),
                                1.0f to OrpheusColors.Background,
                            ),
                        ),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                // Top bar: ← circle on left, service pill on right
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color(0xA80B0E17))
                            .border(0.5.dp, Color(0x28FFFFFF), CircleShape),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            tint = OrpheusColors.TextPrimary,
                            modifier = Modifier.size(9.dp),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB30B0E17))
                            .border(0.5.dp, Color(0x24FFFFFF), RoundedCornerShape(6.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Box(
                            Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(OrpheusColors.AccentCoral),
                        )
                        Box(
                            Modifier
                                .width(28.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(1.5.dp))
                                .background(Color.White.copy(alpha = 0.78f)),
                        )
                    }
                }

                if (isFullBleed) {
                    Spacer(Modifier.weight(1f))
                } else {
                    Spacer(Modifier.height(4.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .shadow(6.dp, RoundedCornerShape(5.dp))
                                .clip(RoundedCornerShape(5.dp))
                                .background(
                                    Brush.linearGradient(
                                        colors = listOf(Color(0xFFE05372), Color(0xFF7B3FA0)),
                                    ),
                                ),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }

                // Title + meta bars
                Box(
                    modifier = Modifier
                        .width(if (isFullBleed) 86.dp else 78.dp)
                        .height(5.5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = 0.92f)),
                )
                Spacer(Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .width(52.dp)
                        .height(3.5.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.52f)),
                )
                Spacer(Modifier.height(6.dp))

                // Miniature compact action row: [▶] [♥] [↓] ... [Онлайн|Офлайн]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(OrpheusColors.AccentCoral),
                    )
                    repeat(2) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xB315131C))
                            .border(0.5.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(5.dp)),
                    )
                }
            }
        }
    }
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
private fun TransitionModeCard(
    title: String,
    badge: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    val bg = if (selected) TONAL_SURFACE_SELECTED else TONAL_SURFACE

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TonalRadioDot(selected)
            Text(
                text = title,
                color = if (selected) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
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
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) OrpheusColors.AccentCoral.copy(alpha = 0.16f) else OrpheusColors.SurfaceRaised)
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
            TonalDivider()
            Spacer(Modifier.height(10.dp))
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

    val chipShape = RoundedCornerShape(10.dp)

    @Composable
    fun TonalChip(label: String, selected: Boolean, onClick: () -> Unit) = Text(
        label,
        color = if (selected) Color.White else OrpheusColors.TextPrimary,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .clip(chipShape)
            .background(if (selected) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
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
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
                .background(TONAL_SURFACE),
        ) {
            TonalSwitchContentRow(
                title = stringResource(R.string.settings_automix_session),
                subtitle = stringResource(R.string.settings_automix_session_detail),
                checked = automix.sessionDj,
                onChecked = automix::changeSessionDj,
            )
            TonalDivider()
            TonalSwitchContentRow(
                title = stringResource(R.string.settings_automix_segue),
                subtitle = stringResource(R.string.settings_automix_segue_detail),
                checked = automix.segue,
                onChecked = automix::changeSegue,
            )
            TonalDivider()
            TonalSwitchContentRow(
                title = stringResource(R.string.settings_automix_album_order),
                subtitle = stringResource(R.string.settings_automix_album_order_detail),
                checked = automix.albumOrder,
                onChecked = automix::changeAlbumOrder,
            )
            if (com.music.spotui.data.api.Features.PODCASTS) {
                TonalDivider()
                TonalSwitchContentRow(
                    title = stringResource(R.string.settings_automix_podcasts),
                    subtitle = stringResource(R.string.settings_automix_podcasts_detail),
                    checked = automix.mixPodcasts,
                    onChecked = automix::changeMixPodcasts,
                )
            }
            TonalDivider()
            TonalSwitchContentRow(
                title = stringResource(R.string.settings_automix_harmonic),
                subtitle = stringResource(R.string.settings_automix_harmonic_detail),
                checked = automix.harmonic,
                onChecked = automix::changeHarmonic,
            )
            TonalDivider()
            TonalSwitchContentRow(
                title = stringResource(R.string.settings_automix_eq),
                subtitle = stringResource(R.string.settings_automix_eq_detail),
                checked = automix.djEq,
                onChecked = automix::changeDjEq,
            )
            TonalDivider()
            TonalSwitchContentRow(
                title = stringResource(R.string.settings_automix_show),
                subtitle = stringResource(R.string.settings_automix_show_detail),
                checked = automix.showInPlayer,
                onChecked = automix::changeShowInPlayer,
            )
            TonalDivider()
            TonalSwitchContentRow(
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
                    labels.forEachIndexed { i, l -> TonalChip(stringResource(l), selected == i) { pick(i) } }
                }
            }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
                .background(TONAL_SURFACE),
        ) {
            Choices(
                R.string.settings_automix_on_next,
                R.string.settings_automix_on_next_detail,
                listOf(R.string.settings_automix_next_cut, R.string.settings_automix_next_quick, R.string.settings_automix_next_full),
                automix.nextStyle,
                automix::changeNextStyle,
            )
            TonalDivider()
            Choices(
                R.string.settings_automix_style,
                R.string.settings_automix_style_detail,
                listOf(R.string.settings_automix_style_blend, R.string.settings_automix_style_cut, R.string.settings_automix_style_fade),
                automix.style,
                automix::changeStyle,
            )
            TonalDivider()
            Choices(
                R.string.settings_automix_length,
                R.string.settings_automix_length_detail,
                listOf(R.string.settings_automix_length_short, R.string.settings_automix_length_auto, R.string.settings_automix_length_long),
                automix.mixLength,
                automix::changeMixLength,
            )
            TonalDivider()
            Choices(
                R.string.settings_automix_tempo,
                R.string.settings_automix_tempo_detail,
                listOf(R.string.settings_automix_tempo_strict, R.string.settings_automix_tempo_normal, R.string.settings_automix_tempo_wide),
                automix.tempoRange,
                automix::changeTempoRange,
            )
            if (automix.showInPlayer) {
                TonalDivider()
                Choices(
                    R.string.settings_automix_pulse,
                    null,
                    listOf(R.string.settings_crossfade_off, R.string.settings_automix_pulse_subtle, R.string.settings_automix_pulse_strong),
                    automix.pulseLevel,
                    automix::changePulseLevel,
                )
            }
            TonalDivider()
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
private fun TonalSwitchContentRow(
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
                uncheckedBorderColor = Color.Transparent,
            ),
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
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_automix_cache), color = AppText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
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
private fun LanguageRow(shape: Shape = RoundedCornerShape(TONAL_OUTER_RADIUS)) {
    val ctx = LocalContext.current
    val current = remember { AppLanguage.current(ctx) }
    var picking by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.language_auto)
    fun label(tag: String) = if (tag == AppLanguage.SYSTEM) auto else AppLanguage.nativeName(tag)
    TonalListRow(
        title = stringResource(R.string.settings_item_app_language_title),
        subtitle = label(current),
        shape = shape,
        onClick = { picking = true },
    )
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
private fun LyricsTranslationRow(shape: Shape = RoundedCornerShape(TONAL_OUTER_RADIUS)) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getLyricTranslateLang(ctx)) }
    var picking by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.language_auto)
    fun label(tag: String) = if (tag == AppLanguage.SYSTEM) auto else AppLanguage.nativeName(tag)
    TonalListRow(
        title = stringResource(R.string.lyrics_translation_title),
        subtitle = label(current),
        shape = shape,
        onClick = { picking = true },
    )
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
internal fun cacheSizeLabel(mb: Int): String = AppStorage.formatBudgetMb(mb.toLong())

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageRows() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = AppStorage
    val snap by storage.usageFlow.collectAsStateWithLifecycle()
    var clearing by remember { mutableStateOf(false) }
    var customOpen by remember { mutableStateOf(false) }
    var customUnit by remember { mutableStateOf(storage.budgetUnit) }
    var customText by remember {
        mutableStateOf(
            AppStorage.formatBudgetInputForUnit(
                (storage.budgetBytes / AppStorage.MB_BYTES).coerceAtLeast(AppStorage.MIN_CUSTOM_MB),
                storage.budgetUnit,
            ),
        )
    }

    LaunchedEffect(Unit) { storage.refreshUsage(ctx) }

    val totalUsedText = snap.totalCachesBytes?.let(AppStorage::formatBinaryBytes) ?: if (snap.readError) "ошибка чтения" else "…"
    val limitText = when (snap.activeMode) {
        AppStorage.CacheBudgetMode.UNIFIED_UNLIMITED -> "Без лимита"
        AppStorage.CacheBudgetMode.LEGACY_SPLIT -> snap.activeTotalLimitBytes?.let { "${AppStorage.formatBinaryBytes(it)} (раздельный)" } ?: "—"
        AppStorage.CacheBudgetMode.UNIFIED_FIXED -> snap.activeTotalLimitBytes?.let(AppStorage::formatBinaryBytes) ?: "—"
    }

    if (customOpen) {
        val parsed = AppStorage.parseCustomBudget(customText, customUnit)
        AlertDialog(
            onDismissRequest = { customOpen = false },
            containerColor = OrpheusColors.SurfaceRaised,
            title = { Text("Свой размер кеша", color = AppText) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (unit in AppStorage.BudgetUnit.entries) {
                            val active = customUnit == unit
                            Text(
                                text = if (unit == AppStorage.BudgetUnit.MB) "МБ" else "ГБ",
                                color = if (active) Color.White else AppText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) OrpheusColors.AccentCoral else TONAL_SURFACE)
                                    .clickable {
                                        if (customUnit != unit) {
                                            val curMb = (parsed as? AppStorage.ParsedBudget.Valid)?.mb
                                            customUnit = unit
                                            if (curMb != null) {
                                                customText = AppStorage.formatBudgetInputForUnit(curMb, unit)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { customText = it },
                        singleLine = true,
                        label = { Text(if (customUnit == AppStorage.BudgetUnit.MB) "Размер в МБ" else "Размер в ГБ (можно 1,5)") },
                    )
                    val preview = when (parsed) {
                        is AppStorage.ParsedBudget.Valid -> if (parsed.roundedFromInput) {
                            "Сохранится: ${parsed.mb} МБ (${AppStorage.formatBudgetMb(parsed.mb)})"
                        } else {
                            "Лимит: ${AppStorage.formatBudgetMb(parsed.mb)}"
                        }
                        is AppStorage.ParsedBudget.Invalid -> "Введите число от ${AppStorage.MIN_CUSTOM_MB} МБ до ${AppStorage.MAX_CUSTOM_MB / 1024} ГБ"
                    }
                    Text(
                        preview,
                        color = if (parsed is AppStorage.ParsedBudget.Valid) AppMuted else OrpheusColors.AccentCoral,
                        fontSize = 12.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = parsed is AppStorage.ParsedBudget.Valid,
                    onClick = {
                        val valid = parsed as? AppStorage.ParsedBudget.Valid ?: return@TextButton
                        storage.chooseUnifiedFixedMb(valid.mb, customUnit, ctx)
                        customOpen = false
                        scope.launch { storage.refreshUsage(ctx) }
                    },
                ) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { customOpen = false }) { Text("Отмена") }
            },
        )
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(segmentedShape(0, 2))
                .background(TONAL_SURFACE)
                .padding(16.dp),
        ) {
            Text(
                "Кеш приложения · занято $totalUsedText из $limitText",
                color = AppText,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            Text(
                stringResource(R.string.settings_storage_media_cache_detail),
                color = AppMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            val mediaTxt = snap.mediaBytes?.let(AppStorage::formatBinaryBytes) ?: "—"
            val imgTxt = snap.imagesBytes?.let(AppStorage::formatBinaryBytes) ?: "—"
            val mixTxt = snap.automixBytes?.let(AppStorage::formatBinaryBytes) ?: "—"
            val dlTxt = snap.offlineBytes?.let(AppStorage::formatBinaryBytes) ?: "—"
            Text(
                "Музыка и видео: $mediaTxt · Обложки: $imgTxt · Данные AutoMix: $mixTxt",
                color = AppMuted,
                fontSize = 11.5.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                "Скачанное (вне лимита): $dlTxt",
                color = AppMuted,
                fontSize = 11.5.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (snap.activeMode == AppStorage.CacheBudgetMode.LEGACY_SPLIT) {
                Text(
                    "Сейчас действует прежний раздельный лимит. Выберите вариант ниже, чтобы перейти на общий бюджет.",
                    color = OrpheusColors.TextMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 10.dp),
            ) {
                for (mb in storage.UNIFIED_PRESET_MB) {
                    val selected = storage.budgetMode == AppStorage.CacheBudgetMode.UNIFIED_FIXED &&
                        storage.budgetBytes == mb.toLong() * AppStorage.MB_BYTES
                    Text(
                        cacheSizeLabel(mb),
                        color = if (selected) Color.White else AppText,
                        fontSize = 13.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
                            .clickable {
                                storage.chooseUnifiedFixedMb(mb.toLong(), AppStorage.BudgetUnit.MB, ctx)
                                scope.launch { storage.refreshUsage(ctx) }
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                val unlimitedSelected = storage.budgetMode == AppStorage.CacheBudgetMode.UNIFIED_UNLIMITED
                Text(
                    "Без лимита",
                    color = if (unlimitedSelected) Color.White else AppText,
                    fontSize = 13.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (unlimitedSelected) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
                        .clickable {
                            storage.chooseUnifiedUnlimited(ctx)
                            scope.launch { storage.refreshUsage(ctx) }
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
                val isCustom = storage.budgetMode == AppStorage.CacheBudgetMode.UNIFIED_FIXED &&
                    storage.UNIFIED_PRESET_MB.none { storage.budgetBytes == it.toLong() * AppStorage.MB_BYTES }
                Text(
                    if (isCustom) "Свой: ${AppStorage.formatBinaryBytes(storage.budgetBytes)}" else "Свой размер",
                    color = if (isCustom) Color.White else AppText,
                    fontSize = 13.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isCustom) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised)
                        .clickable {
                            customUnit = storage.budgetUnit
                            customText = AppStorage.formatBudgetInputForUnit(
                                (storage.budgetBytes / AppStorage.MB_BYTES).coerceAtLeast(AppStorage.MIN_CUSTOM_MB),
                                storage.budgetUnit,
                            )
                            customOpen = true
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(segmentedShape(1, 2))
                .background(TONAL_SURFACE)
                .clickable(enabled = !clearing) {
                    clearing = true
                    scope.launch {
                        val res = storage.clearCaches(ctx)
                        clearing = false
                        val msg = if (res.fullSuccess) {
                            ctx.getString(R.string.settings_storage_cleared)
                        } else {
                            "Очищено частично (${res.failedBuckets.joinToString(", ")})"
                        }
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                .padding(16.dp),
        ) {
            Text(stringResource(R.string.settings_storage_clear_cache), color = AppText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                snap.totalCachesBytes?.let { stringResource(R.string.settings_storage_clear_cache_detail, AppStorage.formatBinaryBytes(it)) }.orEmpty(),
                color = AppMuted,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun RemoveDownloadsRow(shape: Shape = RoundedCornerShape(TONAL_OUTER_RADIUS)) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(false) }
    val size = Formatter.formatShortFileSize(ctx, OfflineStore.totalBytes())
    TonalListRow(
        title = stringResource(R.string.settings_item_remove_downloads_title),
        subtitle = stringResource(R.string.downloads_size, size),
        shape = shape,
        onClick = { ask = true },
    )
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
                        scope.launch {
                            val outcome = OfflineDownloader.removeAllVerified()
                            val msg = if (outcome.success) {
                                ctx.getString(R.string.toast_undownload)
                            } else {
                                "Удалено: ${outcome.storeResult.deletedFiles}, осталось: ${outcome.storeResult.remainingTracks}, ошибок: ${outcome.storeResult.failedFiles}"
                            }
                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                        }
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
                uncheckedBorderColor = Color.Transparent,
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

// -----------------------------------------------------------------------------
// Data, Privacy, FLAC Fallback, and Backup/Transfer Flow (PLAN.MD §5, §7, §8)
// -----------------------------------------------------------------------------

@Composable
internal fun DataAndPrivacyControls(
    showHomeStats: Boolean,
    onShowHomeStatsChange: (Boolean) -> Unit,
    privateSession: Boolean,
    onPrivateSessionChange: (Boolean) -> Unit,
    onOpenTransfer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(TONAL_GAP),
        modifier = modifier.fillMaxWidth(),
    ) {
        TonalListRow(
            title = "Перенос данных",
            subtitle = "Сохранить копию в файл или восстановить после переустановки",
            shape = segmentedShape(0, 3),
            onClick = onOpenTransfer,
        )
        TonalSwitchRow(
            title = "Показывать «Моя неделя» на Главной",
            subtitle = "Компактная строка за последние 7 дней под личными категориями",
            checked = showHomeStats,
            shape = segmentedShape(1, 3),
            onChecked = onShowHomeStatsChange,
        )
        TonalSwitchRow(
            title = "Приватная сессия",
            subtitle = "Пауза локальной статистики и обучения вкуса ИИ DJ. Не влияет на историю внутри Spotify и YT Music.",
            checked = privateSession,
            shape = segmentedShape(2, 3),
            onChecked = onPrivateSessionChange,
        )
    }
}

@Composable
private fun ListenBrainzGatewaySettingsCard(
    enabled: Boolean,
    baseUrl: String,
    errorMessage: String?,
    onToggle: (Boolean) -> Unit,
    onUrlChange: (String) -> Unit,
    onSaveUrl: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
            .background(TONAL_SURFACE)
            .padding(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle),
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "Внешний рейтинг для ИИ DJ",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Для оценки популярности DJ отправляет шлюзу ListenBrainz название, исполнителя и альбом или идентификатор записи. Без этого поток тоже работает.",
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = OrpheusColors.AccentCoral,
                    uncheckedThumbColor = OrpheusColors.TextSecondary,
                    uncheckedTrackColor = OrpheusColors.SurfaceRaised,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }
        if (enabled && DjGatewayPrefs.allowCustom) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = baseUrl,
                onValueChange = onUrlChange,
                singleLine = true,
                label = { Text("Публичный HTTPS-адрес шлюза", fontSize = 12.sp) },
                placeholder = { Text("https://example.org", color = OrpheusColors.TextMuted, fontSize = 13.sp) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TONAL_SURFACE_ELEVATED,
                    unfocusedContainerColor = TONAL_SURFACE_ELEVATED,
                    focusedBorderColor = OrpheusColors.AccentCoral,
                    unfocusedBorderColor = OrpheusColors.HairlineBorder,
                    focusedTextColor = OrpheusColors.TextPrimary,
                    unfocusedTextColor = OrpheusColors.TextPrimary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (!errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = errorMessage,
                    color = Color(0xFFFF8C9A),
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(10.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(OrpheusColors.SurfaceRaised)
                    .clickable(onClick = onSaveUrl)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Сохранить адрес",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

internal fun downloadSourcesStatusRes(
    registry: com.music.spotui.extensions.Registry,
    statuses: Map<String, app.myspoti.extensions.ExtensionStatus>,
    errors: Map<String, String>,
    isRunning: Boolean = Extensions.isRunning(Extensions.BUNDLED_LOSSLESS_ID),
): Int {
    val lossless = registry.find(Extensions.BUNDLED_LOSSLESS_ID)
    return when {
        lossless == null || !lossless.enabled -> R.string.downloads_sources_off
        errors[Extensions.BUNDLED_LOSSLESS_ID] != null -> R.string.downloads_sources_error
        statuses[Extensions.BUNDLED_LOSSLESS_ID] != null -> R.string.downloads_sources_limited
        isRunning -> R.string.downloads_sources_ready
        else -> R.string.downloads_sources_starting
    }
}

internal fun isDownloadSourceCheckComplete(
    checkInProgress: Boolean,
    logTick: Long,
    baselineLogTick: Long,
    lastPressedIdx: Int,
    lastResultIdx: Int,
    baselineResultIdx: Int,
    lastResultLine: String?,
    baselineResultLine: String?,
    sawCheckPress: Boolean,
    extError: String?,
): Boolean {
    if (!checkInProgress) return false
    if (extError != null) return true
    if (logTick <= baselineLogTick || lastResultIdx < 0) return false
    val indexAdvanced = lastResultIdx > baselineResultIdx
    val lineChanged = lastResultLine != null && lastResultLine != baselineResultLine
    val resultAfterPress = sawCheckPress && lastPressedIdx >= 0 && lastResultIdx > lastPressedIdx
    return indexAdvanced || lineChanged || resultAfterPress
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadsSettingsContent(
    navController: NavController,
    storageUsage: AppStorage.Usage?,
    onOpenSub: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val statuses by Extensions.statuses.collectAsStateWithLifecycle()
    val errors by Extensions.errors.collectAsStateWithLifecycle()
    val logTick by Extensions.logTick.collectAsStateWithLifecycle()
    val ext = remember(registry) { Extensions.sectionPlacement(SettingSection.DOWNLOADS) }
    val pickPackage = rememberPackagePicker()

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        if (ext?.hidesAppQuality != true) {
            var downloadQuality by remember { mutableStateOf(getDownloadQuality(ctx)) }
            var fallbackMode by remember { mutableStateOf(getFlacFallbackMode(ctx)) }
            var wifiUpgrade by remember { mutableStateOf(isWifiFlacUpgradeEnabled(ctx)) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
                    .background(DOWNLOADS_CARD_BG)
                    .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(TONAL_OUTER_RADIUS))
                    .padding(vertical = 12.dp),
            ) {
                DownloadQualityPicker(
                    onQualityChanged = {
                        downloadQuality = it
                        if (it != DownloadQuality.FLAC && wifiUpgrade) {
                            wifiUpgrade = false
                            setWifiFlacUpgradeEnabled(ctx, false)
                        }
                    },
                )
            }

            if (downloadQuality == DownloadQuality.FLAC || downloadQuality == DownloadQuality.MEDIUM) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
                        .background(DOWNLOADS_CARD_BG)
                        .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(TONAL_OUTER_RADIUS))
                        .padding(vertical = 12.dp),
                ) {
                    FlacDownloadSourcePicker()
                }
            }

            if (downloadQuality != DownloadQuality.OFF) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
                        .background(DOWNLOADS_CARD_BG)
                        .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(TONAL_OUTER_RADIUS))
                        .padding(vertical = 12.dp),
                ) {
                    DownloadNetworkModePicker(
                        onModeChanged = { OfflineDownloader.onDownloadNetworkModeChanged() },
                    )
                }
            }

            FlacFallbackSettingsSection(
                fallbackMode = fallbackMode,
                onSelectFallbackMode = {
                    fallbackMode = it
                    setFlacFallbackMode(ctx, it)
                },
                wifiFlacUpgrade = wifiUpgrade,
                wifiUpgradeAllowed = downloadQuality == DownloadQuality.FLAC,
                onWifiFlacUpgradeChange = {
                    if (downloadQuality != DownloadQuality.FLAC) return@FlacFallbackSettingsSection
                    wifiUpgrade = it
                    setWifiFlacUpgradeEnabled(ctx, it)
                    if (it) {
                        OfflineDownloader.resetWifiFlacUpgradeAttempts()
                        OfflineDownloader.maybeSweepWifiFlacUpgrades(trigger = "toggle")
                    }
                },
            )
        }

        DownloadSourcesCard(
            lossless = registry.find(Extensions.BUNDLED_LOSSLESS_ID),
            extStatus = statuses[Extensions.BUNDLED_LOSSLESS_ID],
            extError = errors[Extensions.BUNDLED_LOSSLESS_ID],
            logTick = logTick,
            onUpdateZip = pickPackage,
            onRestore = {
                scope.launch {
                    if (Extensions.isReady) {
                        Extensions.restoreBundledLossless()
                    }
                }
            },
        )

        Column(verticalArrangement = Arrangement.spacedBy(TONAL_GAP)) {
            Text(
                text = "Память и загрузки",
                color = OrpheusColors.TextSecondary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
            )

            val dlBytes = OfflineStore.totalBytes()
            val dlFmt = Formatter.formatShortFileSize(ctx, dlBytes)
            val cacheText = storageUsage?.let {
                "${Formatter.formatShortFileSize(ctx, it.caches)} · $dlFmt"
            } ?: stringResource(R.string.settings_storage_clear_cache)
            val lyricsNote = if (LyricsOfflinePref.on) " · тексты офлайн" else ""
            val downloadsSubtitle = if (OfflineStore.tracks.isEmpty()) {
                "Скачанные треки и плейлисты"
            } else {
                "${OfflineStore.tracks.size} треков · $dlFmt"
            }

            TonalListRow(
                title = stringResource(R.string.settings_offline_cache_title),
                subtitle = "$cacheText$lyricsNote",
                shape = segmentedShape(0, 2),
                onClick = { onOpenSub(SUB_STORAGE) },
            )
            TonalListRow(
                title = stringResource(R.string.download_channel_name),
                subtitle = downloadsSubtitle,
                shape = segmentedShape(1, 2),
                onClick = { navController.navigateSingleTop(Routes.Downloads.route) },
            )
        }

        ext?.let { ExtensionSectionSettings(it) }
        Spacer(Modifier.height(16.dp))
    }

    InstallPrompt()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadSourcesCard(
    lossless: com.music.spotui.extensions.InstalledExtension?,
    extStatus: app.myspoti.extensions.ExtensionStatus?,
    extError: String?,
    logTick: Long,
    onUpdateZip: () -> Unit,
    onRestore: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val isRunning = remember(lossless, logTick, extStatus, extError) {
        Extensions.isRunning(Extensions.BUNDLED_LOSSLESS_ID)
    }
    val logLines = remember(lossless, logTick) {
        if (Extensions.isReady) Extensions.logLines(Extensions.BUNDLED_LOSSLESS_ID) else emptyList()
    }
    val authStatus by com.music.spotui.extensions.GatewayAuthManager.status.collectAsStateWithLifecycle()

    val lastPressedIdx = logLines.indexOfLast { it.contains("setting check pressed") }
    val lastResultIdx = logLines.indexOfLast { it.contains("sources:") }
    val lastResultLine = logLines.getOrNull(lastResultIdx)
    val lastSourcesSummary = lastResultLine
        ?.substringAfter("sources: ")
        ?.replace(" | ", "\n")
        ?.takeIf { it.isNotBlank() }

    var checkInProgress by remember { mutableStateOf(false) }
    var checkBaselineLogTick by remember { mutableStateOf(0L) }
    var checkBaselineResultIdx by remember { mutableIntStateOf(-1) }
    var checkBaselineResultLine by remember { mutableStateOf<String?>(null) }
    var checkSawPress by remember { mutableStateOf(false) }

    LaunchedEffect(logTick, lastPressedIdx, lastResultIdx, lastResultLine, extError, checkInProgress) {
        if (!checkInProgress) return@LaunchedEffect
        if (logTick > checkBaselineLogTick && lastPressedIdx > lastResultIdx) {
            checkSawPress = true
        }
        if (
            isDownloadSourceCheckComplete(
                checkInProgress = checkInProgress,
                logTick = logTick,
                baselineLogTick = checkBaselineLogTick,
                lastPressedIdx = lastPressedIdx,
                lastResultIdx = lastResultIdx,
                baselineResultIdx = checkBaselineResultIdx,
                lastResultLine = lastResultLine,
                baselineResultLine = checkBaselineResultLine,
                sawCheckPress = checkSawPress,
                extError = extError,
            )
        ) {
            checkInProgress = false
            checkSawPress = false
        }
    }
    LaunchedEffect(checkInProgress) {
        if (checkInProgress) {
            delay(25_000L)
            checkInProgress = false
            checkSawPress = false
        }
    }

    val (statusDotColor, statusText) = when {
        lossless == null -> DOWNLOADS_CORAL to "Источники не установлены"
        lossless.disabledReason != null -> Color(0xFFE5534B) to "Отключено: ${lossless.disabledReason}"
        !lossless.enabled -> Color(0xFFFFA42B) to "Источники отключены"
        extError != null -> Color(0xFFE5534B) to "Ошибка: $extError"
        extStatus != null -> Color(0xFFFFA42B) to (extStatus.detail?.let { "Частично недоступно: $it" } ?: "Источники временно не отвечают")
        isRunning -> Color(0xFF4ADE80) to "Активны · FLAC, 320 и AAC готовы к загрузке"
        else -> OrpheusColors.TextSecondary to "Подготовка источников…"
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
            .background(DOWNLOADS_CARD_BG)
            .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(TONAL_OUTER_RADIUS))
            .padding(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Источники и проверка",
                color = OrpheusColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (lossless != null) {
                val versionLabel = if (lossless.version.startsWith("v")) lossless.version else "v${lossless.version}"
                Text(
                    text = versionLabel,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(DOWNLOADS_INNER_BG)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusDotColor),
            )
            Text(
                text = statusText,
                color = if (lossless?.enabled == true && extError == null && extStatus == null) {
                    OrpheusColors.TextSecondary
                } else {
                    statusDotColor
                },
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        val showProgress = checkInProgress || (lastPressedIdx > lastResultIdx && isRunning)
        if (showProgress || lastSourcesSummary != null) {
            val statusLines = remember(lastSourcesSummary) {
                lastSourcesSummary?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(DOWNLOADS_INNER_BG)
                    .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                if (showProgress) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            color = DOWNLOADS_CORAL,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Проверяем источники…",
                            color = OrpheusColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (statusLines.isNotEmpty()) {
                    Text(
                        text = "Последняя проверка",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    for (line in statusLines) {
                        val low = line.lowercase()
                        val dotColor = when {
                            low.contains("работает") || low.contains("каталог доступен") -> Color(0xFF4ADE80)
                            low.contains("не подключ") || low.contains("не готов") || low.contains("429") -> Color(0xFFFFA42B)
                            else -> Color(0xFFE5534B)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Text(
                                text = line,
                                color = OrpheusColors.TextPrimary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            val canRunCheck = !checkInProgress && Extensions.isReady
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(DOWNLOADS_CORAL)
                    .clickable(enabled = canRunCheck) {
                        if (!Extensions.isReady) return@clickable
                        checkBaselineLogTick = logTick
                        checkBaselineResultIdx = lastResultIdx
                        checkBaselineResultLine = lastResultLine
                        checkSawPress = false
                        checkInProgress = true
                        scope.launch {
                            runCatching {
                                if (lossless == null || !lossless.enabled) {
                                    Extensions.restoreBundledLossless()
                                }
                                kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                                    com.music.spotui.extensions.GatewayAuthManager.ensureReadyForCheck(ctx)
                                }
                                Extensions.pressSetting(Extensions.BUNDLED_LOSSLESS_ID, "check")
                            }.onFailure {
                                checkInProgress = false
                                checkSawPress = false
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Тест источников",
                    color = DOWNLOADS_CORAL_INK,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(DOWNLOADS_INNER_BG)
                    .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(14.dp))
                    .clickable(enabled = !authStatus.busy && !checkInProgress) {
                        checkBaselineLogTick = logTick
                        checkBaselineResultIdx = lastResultIdx
                        checkBaselineResultLine = lastResultLine
                        checkSawPress = false
                        checkInProgress = true
                        scope.launch {
                            runCatching {
                                com.music.spotui.extensions.GatewayAuthManager.reconnectAuto(ctx)
                                if (Extensions.isReady) {
                                    Extensions.pressSetting(Extensions.BUNDLED_LOSSLESS_ID, "check")
                                } else {
                                    checkInProgress = false
                                }
                            }.onFailure {
                                checkInProgress = false
                                checkSawPress = false
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Переподключить",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(DOWNLOADS_INNER_BG)
                    .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(14.dp))
                    .clickable(onClick = onUpdateZip)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Обновить скачивание",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (lossless == null || !lossless.enabled) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(DOWNLOADS_CORAL.copy(alpha = 0.16f))
                        .clickable(onClick = onRestore)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "Восстановить источники",
                        color = DOWNLOADS_CORAL,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/**
 * Download FLAC fallback policy (`PLAN.MD` §5):
 * - "Если нет FLAC": Скачать в AAC (default) / Пропустить (strict mode)
 * - Opt-in Wi-Fi upgrade of AAC copies to FLAC (default off)
 */
@Composable
internal fun FlacFallbackSettingsSection(
    fallbackMode: FlacFallbackMode,
    onSelectFallbackMode: (FlacFallbackMode) -> Unit,
    wifiFlacUpgrade: Boolean,
    onWifiFlacUpgradeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    wifiUpgradeAllowed: Boolean = true,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(TONAL_OUTER_RADIUS))
                .background(DOWNLOADS_CARD_BG)
                .border(1.dp, DOWNLOADS_CARD_BORDER, RoundedCornerShape(TONAL_OUTER_RADIUS))
                .padding(16.dp),
        ) {
            Text(
                text = "Если нет FLAC",
                color = OrpheusColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "Применяется при загрузке в FLAC. Качество онлайн-потока настраивается отдельно.",
                color = OrpheusColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(12.dp))
            FlacPolicyOptionRow(
                title = "Скачать в AAC",
                subtitle = "Если трек не найден во FLAC, скачать его в AAC (низкое качество).",
                selected = fallbackMode == FlacFallbackMode.COMPRESS_FALLBACK,
                onClick = { onSelectFallbackMode(FlacFallbackMode.COMPRESS_FALLBACK) },
            )
            Spacer(Modifier.height(8.dp))
            FlacPolicyOptionRow(
                title = "Пропустить",
                subtitle = "Строгий режим: пропускать треки без подтверждённого FLAC.",
                selected = fallbackMode == FlacFallbackMode.SKIP_STRICT,
                onClick = { onSelectFallbackMode(FlacFallbackMode.SKIP_STRICT) },
            )
        }

        val effectiveWifiUpgrade = wifiFlacUpgrade && wifiUpgradeAllowed
        TonalSwitchRow(
            title = "Улучшать AAC до FLAC",
            subtitle = if (wifiUpgradeAllowed) {
                "Заменяет скачанные AAC на FLAC сразу после включения, при подключении к Wi-Fi, новых загрузках или восстановлении источников."
            } else {
                "Недоступно для среднего и низкого качества. Выберите «Высокое качество» (FLAC), чтобы включить улучшение."
            },
            checked = effectiveWifiUpgrade,
            enabled = wifiUpgradeAllowed,
            shape = RoundedCornerShape(TONAL_OUTER_RADIUS),
            subtitleMaxLines = 5,
            onChecked = { if (wifiUpgradeAllowed) onWifiFlacUpgradeChange(it) },
        )
    }
}

@Composable
private fun FlacPolicyOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) TONAL_SURFACE_SELECTED else DOWNLOADS_INNER_BG)
            .border(1.dp, if (selected) DOWNLOADS_CORAL.copy(alpha = 0.35f) else DOWNLOADS_CARD_BORDER, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        TonalRadioDot(selected)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (selected) OrpheusColors.TextPrimary else OrpheusColors.TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = OrpheusColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }
    }
}

internal sealed class DataTransferStep {
    data object Home : DataTransferStep()
    data object Export : DataTransferStep()
    data class PasswordPrompt(
        val fileName: String,
        val rawPayload: String,
        val wrongPassword: Boolean,
    ) : DataTransferStep()
    data class Preview(
        val fileName: String,
        val preview: ImportPreview,
    ) : DataTransferStep()
    data class Feedback(
        val isError: Boolean,
        val message: String,
    ) : DataTransferStep()
}

private val TransferCoral = Color(0xFFFF657E)
private val TransferCoralDarkInk = Color(0xFF280910)
private val TransferPillBg = Color(0xFF1C1924)
private val TransferNoteBg = Color(0xFF1A1721)

@Composable
private fun DataTransferHost(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<DataTransferStep>(DataTransferStep.Home) }
    var pendingExportPassword by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val exportSummary by produceState("") {
        value = withContext(Dispatchers.IO) {
            val events = ListenHistory.allEvents(includeMigratedLegacy = true)
            val profile = ListenHistory.currentProfileId()
            val mine = events.filter { it.profileId == profile }
            if (mine.isEmpty()) {
                "История текущего профиля пока пуста"
            } else {
                val years = mine.mapNotNull { it.localDate.take(4).toIntOrNull() }.distinct().sorted()
                val range = if (years.size > 1) "${years.first()}–${years.last()}" else years.firstOrNull()?.toString().orEmpty()
                if (range.isNotBlank()) "История за $range · ${mine.size} событий" else "${mine.size} событий"
            }
        }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pwd = pendingExportPassword
        pendingExportPassword = null
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                SettingsBackup.exportToUri(
                    context = ctx,
                    uri = uri,
                    password = pwd?.takeIf { it.isNotEmpty() }?.toCharArray(),
                )
            }
            busy = false
            step = when (res) {
                is BackupResult.Success -> DataTransferStep.Feedback(
                    isError = false,
                    message = if (!pwd.isNullOrEmpty()) {
                        "Зашифрованная копия сохранена. Запомните пароль — без него файл не расшифровать."
                    } else {
                        "Копия сохранена в выбранный файл вне папки приложения."
                    },
                )
                is BackupResult.Error -> DataTransferStep.Feedback(
                    isError = true,
                    message = formatTransferErrorMessage(res.message, res.cause),
                )
                else -> DataTransferStep.Feedback(
                    isError = true,
                    message = "Не удалось сохранить копию.",
                )
            }
        }
    }

    fun inspectRawPayload(raw: String, fileName: String, password: String?) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val storage = AndroidBackupStorageAdapter(ctx)
                val existingIds = storage.readListeningEvents().map { it.eventId }.toSet()
                SettingsBackup.inspectBackup(
                    raw = raw,
                    password = password?.takeIf { it.isNotEmpty() }?.toCharArray(),
                    existingEventIds = existingIds,
                    currentProfileId = storage.currentProfileId(),
                )
            }
            busy = false
            step = when (result) {
                is BackupResult.PasswordRequired -> DataTransferStep.PasswordPrompt(
                    fileName = fileName,
                    rawPayload = raw,
                    wrongPassword = false,
                )
                is BackupResult.WrongPassword -> DataTransferStep.PasswordPrompt(
                    fileName = fileName,
                    rawPayload = raw,
                    wrongPassword = true,
                )
                is BackupResult.CorruptArchive -> DataTransferStep.Feedback(
                    isError = true,
                    message = "Файл повреждён или не является копией Orpheus (${result.reason}). Данные не изменены.",
                )
                is BackupResult.Error -> DataTransferStep.Feedback(
                    isError = true,
                    message = formatTransferErrorMessage(result.message, result.cause),
                )
                is BackupResult.Success -> DataTransferStep.Preview(
                    fileName = fileName,
                    preview = result.value,
                )
            }
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val (fileName, readRes) = withContext(Dispatchers.IO) {
                resolveDisplayName(ctx, uri) to SettingsBackup.readFromUri(ctx, uri)
            }
            when (readRes) {
                is BackupResult.Success -> inspectRawPayload(readRes.value, fileName, null)
                is BackupResult.Error -> {
                    busy = false
                    step = DataTransferStep.Feedback(
                        isError = true,
                        message = formatTransferErrorMessage(readRes.message, readRes.cause),
                    )
                }
                else -> {
                    busy = false
                    step = DataTransferStep.Feedback(isError = true, message = "Не удалось прочитать выбранный файл.")
                }
            }
        }
    }

    DataTransferContent(
        step = step,
        exportYearsSummary = exportSummary,
        busy = busy,
        onOpenExport = { step = DataTransferStep.Export },
        onStartImportPicker = {
            openDocumentLauncher.launch(arrayOf("application/octet-stream", "application/json", "*/*"))
        },
        onConfirmExport = { password ->
            pendingExportPassword = password.takeIf { it.isNotEmpty() }
            val dateStr = java.time.LocalDate.now().toString()
            createDocumentLauncher.launch("Orpheus-$dateStr.orpheus")
        },
        onSubmitPassword = { prompt, password ->
            inspectRawPayload(prompt.rawPayload, prompt.fileName, password)
        },
        onConfirmRestore = { preview ->
            busy = true
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    SettingsBackup.restoreFromPreview(preview, AndroidBackupStorageAdapter(ctx))
                }
                busy = false
                step = when (res) {
                    is BackupResult.Success -> {
                        val added = res.value
                        val detail = if (preview.isLegacySettingsOnly) {
                            "Настройки из старой копии восстановлены."
                        } else {
                            "Восстановление завершено. Добавлено новых событий: $added."
                        }
                        DataTransferStep.Feedback(isError = false, message = detail)
                    }
                    is BackupResult.Error -> DataTransferStep.Feedback(
                        isError = true,
                        message = formatTransferErrorMessage(res.message, res.cause),
                    )
                    else -> DataTransferStep.Feedback(isError = true, message = "Восстановление прервано. Изменения отменены.")
                }
                if (res is BackupResult.Success) {
                    withContext(Dispatchers.Main.immediate) {
                        SettingsBackup.applyRestoredLanguageIfChanged(ctx, preview.archive.settings.appLanguage)
                    }
                }
            }
        },
        onCancelToHome = { step = DataTransferStep.Home },
        modifier = modifier,
    )
}

private fun resolveDisplayName(context: Context, uri: android.net.Uri): String {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = c.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "Orpheus.orpheus"
}

private fun formatTransferErrorMessage(raw: String, cause: Throwable?): String {
    val combined = "${raw.lowercase()} ${cause?.message?.lowercase().orEmpty()}"
    return if ("enospc" in combined || "no space" in combined || "storage" in combined) {
        "Недостаточно свободного места на устройстве. Освободите место и повторите попытку — текущие данные не повреждены."
    } else {
        raw.ifBlank { "Операция не выполнена. Текущие данные не изменены." }
    }
}

@Composable
internal fun DataTransferContent(
    step: DataTransferStep,
    exportYearsSummary: String,
    busy: Boolean = false,
    onOpenExport: () -> Unit,
    onStartImportPicker: () -> Unit,
    onConfirmExport: (password: String) -> Unit,
    onSubmitPassword: (DataTransferStep.PasswordPrompt, password: String) -> Unit,
    onConfirmRestore: (ImportPreview) -> Unit,
    onCancelToHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = "Настройки / Данные",
            color = OrpheusColors.TextSecondary,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Перенос данных",
            color = OrpheusColors.TextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
        )
        Spacer(Modifier.height(10.dp))

        if (busy) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TransferNoteBg)
                    .padding(16.dp),
            ) {
                CircularProgressIndicator(
                    color = TransferCoral,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Обрабатываем файл…",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 14.sp,
                )
            }
            return
        }

        when (step) {
            DataTransferStep.Home -> {
                Text(
                    text = "Перед переустановкой сохраните копию в файле. После входа в тот же профиль выберите её для восстановления.",
                    color = OrpheusColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(18.dp))
                TransferPillButton(
                    label = "Экспорт данных",
                    primary = false,
                    onClick = onOpenExport,
                )
                Spacer(Modifier.height(10.dp))
                TransferPillButton(
                    label = "Импорт из файла",
                    primary = false,
                    onClick = onStartImportPicker,
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "Пароли, ключи ИИ, токены, приватные адреса, кэш и скачанная музыка в копию не входят.",
                    color = OrpheusColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            }

            DataTransferStep.Export -> {
                var password by remember { mutableStateOf("") }
                var showPassword by remember { mutableStateOf(false) }

                Text(
                    text = "Экспорт данных",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(TransferNoteBg)
                        .padding(14.dp),
                ) {
                    Text(
                        text = "Войдёт в копию:",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "• Настройки воспроизведения, оформления и загрузок",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                    Text(
                        text = "• Мои категории и скрытые темы",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                    Text(
                        text = "• События прослушиваний текущего профиля" +
                            if (exportYearsSummary.isNotBlank()) " ($exportYearsSummary)" else "",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        text = "• Сигналы и предпочтения ИИ DJ",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }

                Spacer(Modifier.height(10.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1F161D))
                        .padding(14.dp),
                ) {
                    Text(
                        text = "Не включается в файл:",
                        color = Color(0xFFFFB4C2),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Пароли, токены, API-ключи, приватные URL, кэш и скачанные аудиофайлы. Сохраните файл вне папки приложения.",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                    )
                }

                Spacer(Modifier.height(14.dp))

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text("Зашифровать копию паролем (необязательно)", fontSize = 12.sp) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (showPassword) "Скрыть пароль" else "Показать пароль",
                                tint = OrpheusColors.TextSecondary,
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = TONAL_SURFACE,
                        unfocusedContainerColor = TONAL_SURFACE,
                        focusedBorderColor = TransferCoral,
                        unfocusedBorderColor = OrpheusColors.HairlineBorder,
                        focusedTextColor = OrpheusColors.TextPrimary,
                        unfocusedTextColor = OrpheusColors.TextPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("transfer_export_password"),
                )

                Spacer(Modifier.height(14.dp))
                TransferPillButton(
                    label = "Сохранить копию",
                    primary = true,
                    onClick = { onConfirmExport(password) },
                )
                Spacer(Modifier.height(10.dp))
                TransferPillButton(
                    label = "Назад",
                    primary = false,
                    onClick = onCancelToHome,
                )
            }

            is DataTransferStep.PasswordPrompt -> {
                var password by remember(step.fileName) { mutableStateOf("") }
                var showPassword by remember { mutableStateOf(false) }

                Text(
                    text = "Файл защищён паролем",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = step.fileName,
                    color = OrpheusColors.TextSecondary,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text("Пароль от копии", fontSize = 12.5.sp) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (showPassword) "Скрыть пароль" else "Показать пароль",
                                tint = OrpheusColors.TextSecondary,
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = TONAL_SURFACE,
                        unfocusedContainerColor = TONAL_SURFACE,
                        focusedBorderColor = TransferCoral,
                        unfocusedBorderColor = OrpheusColors.HairlineBorder,
                        focusedTextColor = OrpheusColors.TextPrimary,
                        unfocusedTextColor = OrpheusColors.TextPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("transfer_import_password"),
                )

                if (step.wrongPassword) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Неверный пароль. Попробуйте ещё раз.",
                        color = Color(0xFFFF8C9A),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Spacer(Modifier.height(14.dp))
                TransferPillButton(
                    label = "Расшифровать",
                    primary = true,
                    onClick = { onSubmitPassword(step, password) },
                )
                Spacer(Modifier.height(10.dp))
                TransferPillButton(
                    label = "Отмена",
                    primary = false,
                    onClick = onCancelToHome,
                )
            }

            is DataTransferStep.Preview -> {
                val p = step.preview
                val exportedDateStr = p.exportedAtMs?.let { ms ->
                    runCatching {
                        java.time.Instant.ofEpochMilli(ms)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toLocalDate()
                            .toString()
                    }.getOrNull()
                }
                val yearsLabel = when {
                    p.yearsCovered.isEmpty() -> "Нет событий истории"
                    p.yearsCovered.size == 1 -> p.yearsCovered.first().toString()
                    else -> "${p.yearsCovered.last()}–${p.yearsCovered.first()}"
                }

                Text(
                    text = "Предварительный просмотр",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = step.fileName,
                    color = OrpheusColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!exportedDateStr.isNullOrBlank()) {
                    Text(
                        text = "Создана: $exportedDateStr · Orpheus ${p.appVersion}",
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }

                if (p.isLegacySettingsOnly && !p.partialWarning.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(0xFF281F1A))
                            .padding(12.dp),
                    ) {
                        Text(
                            text = p.partialWarning,
                            color = Color(0xFFFFC599),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }

                if (p.profileMismatch) {
                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(0xFF281A22))
                            .padding(12.dp),
                    ) {
                        Text(
                            text = "Копия создана для другого профиля (${p.sourceProfileId.orEmpty()}). Проверьте, что вы вошли в нужный аккаунт.",
                            color = Color(0xFFFFB0C0),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(TransferNoteBg)
                        .padding(14.dp),
                ) {
                    if (!p.isLegacySettingsOnly) {
                        PreviewMetricLine("Период истории", yearsLabel)
                        PreviewMetricLine("Событий в файле", p.totalEventsInArchive.toString())
                        PreviewMetricLine("Новых событий", p.newEventsCount.toString())
                        PreviewMetricLine("Повторов (будут пропущены)", p.duplicateEventsCount.toString())
                        HorizontalDivider(
                            color = OrpheusColors.Divider,
                            thickness = 1.dp,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    Text(
                        text = "Будет заменено из копии:",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    p.replacedSettingsSummary.forEach { line ->
                        Text(
                            text = "• $line",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                TransferPillButton(
                    label = "Восстановить",
                    primary = true,
                    onClick = { onConfirmRestore(p) },
                )
                Spacer(Modifier.height(10.dp))
                TransferPillButton(
                    label = "Отмена",
                    primary = false,
                    onClick = onCancelToHome,
                )
            }

            is DataTransferStep.Feedback -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (step.isError) Color(0xFF26161D) else TransferNoteBg)
                        .padding(16.dp),
                ) {
                    Text(
                        text = if (step.isError) "Не удалось выполнить" else "Готово",
                        color = if (step.isError) Color(0xFFFF93A4) else Color(0xFF69E8AD),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = step.message,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                    )
                }
                Spacer(Modifier.height(14.dp))
                TransferPillButton(
                    label = "Назад",
                    primary = false,
                    onClick = onCancelToHome,
                )
            }
        }
    }
}

@Composable
private fun PreviewMetricLine(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            color = OrpheusColors.TextSecondary,
            fontSize = 12.5.sp,
        )
        Text(
            text = value,
            color = OrpheusColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun TransferPillButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(if (primary) TransferCoral else TransferPillBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = label,
            color = if (primary) TransferCoralDarkInk else OrpheusColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
