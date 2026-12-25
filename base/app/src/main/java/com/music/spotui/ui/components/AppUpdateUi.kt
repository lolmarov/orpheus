package com.music.spotui.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.update.ChangelogGroup
import com.music.spotui.update.ChangelogTag
import com.music.spotui.update.UpdateRelease
import com.music.spotui.update.UpdateState
import com.music.spotui.update.formatMb
import com.music.spotui.update.formatReleaseDate
import com.music.spotui.update.parseChangelogGroups

private val UpdateSheetBg = Color(0xFF15161C)
private val UpdateCardBg = Color(0xFF13141B)
private val UpdateRaisedBg = Color(0xFF1D1F28)
private val UpdateBorder = Color(0x14FFFFFF)
private val UpdateCoral = Color(0xFFFF5474)
private val UpdateCoralInk = Color(0xFF1A060B)
private val UpdateGreen = Color(0xFF34D399)
private val UpdateAmberBg = Color(0x1FF5B84B)
private val UpdateAmberBorder = Color(0x47F5B84B)
private val UpdateAmber = Color(0xFFF5B84B)
private val UpdateFrostBg = Color(0x9E0C0B12)
private val UpdateFrostBorder = Color(0x29FFFFFF)

@Composable
private fun UpdateAppIcon(sizeDp: Int = 44) {
    Image(
        painter = painterResource(R.drawable.ic_launcher_foreground),
        contentDescription = null,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF13121C))
            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun ChangelogTagChip(tag: ChangelogTag) {
    val (bg, fg, labelRes) = when (tag) {
        ChangelogTag.NEW -> Triple(Color(0x26FF5474), Color(0xFFFF829A), R.string.update_tag_new)
        ChangelogTag.IMPROVED -> Triple(Color(0x2160A5FA), Color(0xFF8AC0FF), R.string.update_tag_improved)
        ChangelogTag.FIXED -> Triple(Color(0x2134D399), Color(0xFF5EE7B5), R.string.update_tag_fixed)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 2.5.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            color = fg,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
        )
    }
}

@Composable
private fun ChangelogGroupsList(groups: List<ChangelogGroup>) {
    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
        groups.forEach { group ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ChangelogTagChip(group.tag)
                group.items.forEach { item ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 7.dp)
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(Color(0x4DFFFFFF)),
                        )
                        Text(
                            text = item,
                            color = Color(0xFFDBD9E3),
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bottom sheet for announcing, downloading, and installing an app update.
 * Follows the approved Orpheus 0.7.0 Sheet 1 layout (no technical SHA-256 banner in UI).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateSheet(
    state: UpdateState,
    release: UpdateRelease,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenInstallSettings: () -> Unit,
    onSnooze: () -> Unit,
    onMinimize: () -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isDownloading = state is UpdateState.Downloading
    val isVerifying = state is UpdateState.Verifying
    val isReady = state is UpdateState.ReadyToInstall
    val needsPerm = state is UpdateState.NeedsInstallPermission
    val isError = state is UpdateState.Error
    var expanded by remember(release.versionCode) { mutableStateOf(false) }

    val ruLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]?.language == "ru"
    val highlights = remember(release) {
        if (release.highlights.isNotEmpty()) release.highlights.take(3)
        else parseChangelogGroups(release.changelogMd).flatMap { it.items }.take(3)
    }
    val groups = remember(release) { parseChangelogGroups(release.changelogMd, release.highlights) }
    val sizeText = remember(release.apk.sizeBytes, ruLocale) {
        if (release.apk.sizeBytes > 0L) formatMb(release.apk.sizeBytes, ruLocale) else ""
    }
    val dateText = remember(release.publishedAt, ruLocale) { formatReleaseDate(release.publishedAt, ruLocale) }

    LookSheet(
        onDismissRequest = { if (isDownloading || isVerifying) onMinimize() else onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = UpdateSheetBg,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                UpdateAppIcon(46)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isReady || needsPerm) {
                            stringResource(R.string.update_ready_title, release.versionName)
                        } else {
                            stringResource(R.string.update_available_title, release.versionName)
                        },
                        color = OrpheusColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0x0FFFFFFF))
                                .border(1.dp, Color(0x17FFFFFF), RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "${BuildConfig.VERSION_NAME} → ${release.versionName}",
                                color = Color(0xFFE2E1E8),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        val meta = if (isReady || needsPerm) {
                            stringResource(R.string.update_data_preserved)
                        } else {
                            sizeText
                        }
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                color = OrpheusColors.TextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }

            // Changelog card (shown when not yet ready to install)
            if (!isReady && !needsPerm && (highlights.isNotEmpty() || groups.isNotEmpty())) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(UpdateCardBg)
                        .border(1.dp, UpdateBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(if (expanded) R.string.update_whats_new_full else R.string.update_whats_new),
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (dateText.isNotBlank()) {
                            Text(
                                text = dateText,
                                color = Color(0xFF716F7C),
                                fontSize = 11.5.sp,
                            )
                        }
                    }

                    if (!expanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            highlights.forEach { item ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 7.dp)
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(UpdateCoral),
                                    )
                                    Text(
                                        text = item,
                                        color = Color(0xFFE7E6EE),
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = expanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            ChangelogGroupsList(groups)
                        }
                    }

                    HorizontalDivider(color = Color(0x0FFFFFFF))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = !expanded }
                            .padding(vertical = 2.dp),
                    ) {
                        if (expanded && !release.mandatory) {
                            Text(
                                text = stringResource(R.string.update_skip_version),
                                color = Color(0xFF9E9CA8),
                                fontSize = 12.sp,
                                modifier = Modifier.clickable(onClick = onSkip),
                            )
                        } else {
                            Text(
                                text = stringResource(
                                    if (expanded) R.string.update_collapse else R.string.update_whats_new_more,
                                ),
                                color = UpdateCoral,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (expanded && !release.mandatory) {
                                Text(
                                    text = stringResource(R.string.update_collapse),
                                    color = OrpheusColors.TextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                            Icon(
                                imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = if (expanded && !release.mandatory) OrpheusColors.TextSecondary else UpdateCoral,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            // Downloading box
            if (isDownloading) {
                val dl = state as UpdateState.Downloading
                val readTxt = formatMb(dl.bytesRead, ruLocale)
                val totalTxt = if (dl.totalBytes > 0L) formatMb(dl.totalBytes, ruLocale) else sizeText.ifBlank { "?" }
                Column(
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(UpdateRaisedBg)
                        .border(1.dp, UpdateBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.update_downloading_progress, readTxt, totalTxt, dl.percent),
                            color = OrpheusColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.update_action_cancel),
                            color = UpdateCoral,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(onClick = onCancelDownload),
                        )
                    }
                    LinearProgressIndicator(
                        progress = { dl.progress },
                        color = UpdateCoral,
                        trackColor = Color(0x1AFFFFFF),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(99.dp)),
                    )
                    Text(
                        text = stringResource(R.string.update_downloading_bg_hint),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.5.sp,
                    )
                }
            }

            // Preparing file silently
            if (isVerifying) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(UpdateRaisedBg)
                        .border(1.dp, UpdateBorder, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        text = stringResource(R.string.update_verifying),
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // First-time install permission prompt
            if (needsPerm) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(UpdateAmberBg)
                        .border(1.dp, UpdateAmberBorder, RoundedCornerShape(14.dp))
                        .padding(13.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color(0x33F5B84B)),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PriorityHigh,
                                contentDescription = null,
                                tint = UpdateAmber,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.update_perm_title),
                                color = Color(0xFFFAD68F),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(R.string.update_perm_desc),
                                color = Color(0xCCFAd68F),
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .padding(start = 29.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0x29F5B84B))
                            .border(1.dp, Color(0x59F5B84B), RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenInstallSettings)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.update_action_open_settings),
                            color = Color(0xFFFDE3AC),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // Friendly error banner
            if (isError) {
                val err = state as UpdateState.Error
                Text(
                    text = err.message,
                    color = Color(0xFFFF8AA0),
                    fontSize = 12.5.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x1AFF5474))
                        .border(1.dp, Color(0x40FF5474), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }

            // Primary / Secondary actions
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    isDownloading || isVerifying -> {
                        SecondaryPillButton(
                            text = stringResource(R.string.update_action_minimize),
                            onClick = onMinimize,
                        )
                    }
                    isReady -> {
                        PrimaryCoralButton(
                            text = stringResource(R.string.update_action_install, release.versionName),
                            onClick = onInstall,
                        )
                        SecondaryPillButton(
                            text = stringResource(R.string.update_action_later),
                            onClick = onDismiss,
                        )
                    }
                    needsPerm -> {
                        PrimaryCoralButton(
                            text = stringResource(R.string.update_action_install, release.versionName),
                            onClick = onInstall,
                        )
                        SecondaryPillButton(
                            text = stringResource(R.string.update_action_later),
                            onClick = onDismiss,
                        )
                    }
                    else -> {
                        PrimaryCoralButton(
                            text = stringResource(if (isError) R.string.update_action_retry else R.string.update_action_update),
                            onClick = onStartDownload,
                        )
                        SecondaryPillButton(
                            text = stringResource(R.string.update_action_later),
                            onClick = onSnooze,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrimaryCoralButton(text: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(UpdateCoral)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            color = UpdateCoralInk,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SecondaryPillButton(text: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(999.dp))
            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            color = OrpheusColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Compact frosted top capsule matching the offline banner style (`Color(0x9E0C0B12)`).
 */
@Composable
fun AppUpdateBanner(
    state: UpdateState,
    justUpdatedRelease: UpdateRelease?,
    showReminder: Boolean,
    onOpenSheet: () -> Unit,
    onOpenWhatsNew: (UpdateRelease) -> Unit,
    onInstallNow: (UpdateRelease, java.io.File) -> Unit,
    onDismissReminder: () -> Unit,
    onDismissJustUpdated: () -> Unit,
    onDismissBanner: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val bannerSpec = when {
        state is UpdateState.Downloading -> BannerSpec(
            icon = Icons.Outlined.ArrowDownward,
            iconTint = UpdateCoral,
            text = stringResource(R.string.update_banner_downloading, state.release.versionName, state.percent),
            progress = state.progress,
            closable = true,
            onClick = onOpenSheet,
            onClose = onDismissBanner,
        )
        state is UpdateState.ReadyToInstall -> BannerSpec(
            icon = Icons.Outlined.Check,
            iconTint = UpdateGreen,
            text = stringResource(R.string.update_banner_ready, state.release.versionName),
            progress = null,
            closable = true,
            onClick = { onInstallNow(state.release, state.apkFile) },
            onClose = onDismissBanner,
        )
        state is UpdateState.NeedsInstallPermission -> BannerSpec(
            icon = Icons.Outlined.Check,
            iconTint = UpdateGreen,
            text = stringResource(R.string.update_banner_ready, state.release.versionName),
            progress = null,
            closable = true,
            onClick = onOpenSheet,
            onClose = onDismissBanner,
        )
        justUpdatedRelease != null -> BannerSpec(
            icon = Icons.Outlined.AutoAwesome,
            iconTint = UpdateGreen,
            text = stringResource(R.string.update_banner_updated, justUpdatedRelease.versionName),
            progress = null,
            closable = true,
            onClick = {
                onOpenWhatsNew(justUpdatedRelease)
                onDismissJustUpdated()
            },
            onClose = onDismissJustUpdated,
        )
        showReminder && state is UpdateState.Available -> BannerSpec(
            icon = Icons.Outlined.ArrowUpward,
            iconTint = UpdateCoral,
            text = stringResource(R.string.update_banner_available, state.release.versionName),
            progress = null,
            closable = !state.release.mandatory,
            onClick = onOpenSheet,
            onClose = if (state.release.mandatory) null else onDismissReminder,
        )
        else -> null
    } ?: return

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(UpdateFrostBg)
            .border(1.dp, UpdateFrostBorder, RoundedCornerShape(14.dp)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = bannerSpec.onClick)
                    .padding(start = 12.dp, end = if (bannerSpec.closable) 4.dp else 12.dp, top = 7.dp, bottom = 7.dp),
            ) {
                Icon(
                    imageVector = bannerSpec.icon,
                    contentDescription = null,
                    tint = bannerSpec.iconTint,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = bannerSpec.text,
                    color = OrpheusColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (bannerSpec.closable && bannerSpec.onClose != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = bannerSpec.onClose),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = OrpheusColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        if (bannerSpec.progress != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(Color(0x14FFFFFF)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(bannerSpec.progress.coerceIn(0f, 1f))
                        .height(2.5.dp)
                        .background(
                            Brush.horizontalGradient(listOf(Color(0xFFFF4F72), Color(0xFFFF8368))),
                        ),
                )
            }
        }
    }
}

private data class BannerSpec(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val iconTint: Color,
    val text: String,
    val progress: Float?,
    val closable: Boolean,
    val onClick: () -> Unit,
    val onClose: (() -> Unit)?,
)

/**
 * Clean changelog sheet opened from Settings → «Что нового» or the post-update banner.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsNewSheet(
    release: UpdateRelease,
    onDismiss: () -> Unit,
) {
    val ruLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]?.language == "ru"
    val dateText = remember(release.publishedAt, ruLocale) { formatReleaseDate(release.publishedAt, ruLocale) }
    val sizeText = remember(release.apk.sizeBytes, ruLocale) {
        if (release.apk.sizeBytes > 0L) formatMb(release.apk.sizeBytes, ruLocale) else ""
    }
    val groups = remember(release) { parseChangelogGroups(release.changelogMd, release.highlights) }

    LookSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = UpdateSheetBg,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                UpdateAppIcon(44)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.update_whats_new_in, release.versionName.ifBlank { BuildConfig.VERSION_NAME }),
                        color = OrpheusColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    val meta = listOfNotNull(
                        dateText.takeIf { it.isNotBlank() },
                        sizeText.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            color = OrpheusColors.TextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            val changelogScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(UpdateCardBg)
                    .border(1.dp, UpdateBorder, RoundedCornerShape(16.dp)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(changelogScroll)
                        .padding(14.dp),
                ) {
                    if (groups.isEmpty()) {
                        Text(
                            text = stringResource(R.string.update_settings_latest),
                            color = OrpheusColors.TextSecondary,
                            fontSize = 13.sp,
                        )
                    } else {
                        ChangelogGroupsList(groups)
                    }
                }
                if (changelogScroll.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(24.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, UpdateCardBg),
                                ),
                            ),
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(UpdateRaisedBg)
                    .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(999.dp))
                    .clickable(onClick = onDismiss),
            ) {
                Text(
                    text = stringResource(R.string.update_action_got_it),
                    color = OrpheusColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
