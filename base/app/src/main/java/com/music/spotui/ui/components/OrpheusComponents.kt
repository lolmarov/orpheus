package com.music.spotui.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.ai.AiDjSessionManager
import com.music.spotui.ai.AiNotConfiguredException
import com.music.spotui.ui.navigation.Routes
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusLyreMark
import com.music.spotui.ui.theme.SpotifyBadge
import com.music.spotui.ui.theme.YouTubeMusicBadge

/**
 * 22×22 dp rounded square badge (`cornerRadius: 6 dp`, `#0A0C12EB`) placed at bottom-left (`8 dp`)
 * on Hub recommendation covers and video thumbnails per DESIGN.md.
 */
@Composable
fun ServiceCornerBadge(
    service: ServiceSource,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(22.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xEB0A0C12)),
    ) {
        when (service) {
            ServiceSource.SPOTIFY -> SpotifyBadge(modifier = Modifier.size(13.dp))
            ServiceSource.YTM -> YouTubeMusicBadge(modifier = Modifier.size(13.dp))
        }
    }
}

@Composable
fun ServiceInlineIcon(service: ServiceSource, size: Dp = 18.dp) {
    when (service) {
        ServiceSource.SPOTIFY -> SpotifyBadge(modifier = Modifier.size(size))
        ServiceSource.YTM -> YouTubeMusicBadge(modifier = Modifier.size(size))
    }
}

/**
 * Clean top header: brand mark + title on the left, ONLY the 34 dp profile avatar on the right
 * (opens Settings). No oval "Хаб" tag and no duplicate settings button.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun OrpheusHeader(
    title: String,
    showLyreLogo: Boolean = false,
    showYtmLogo: Boolean = false,
    avatarUrl: String? = null,
    initial: String = "M",
    avatarBg: Color = OrpheusColors.SurfaceRaised,
    textColor: Color = OrpheusColors.TextPrimary,
    onSearchClick: (() -> Unit)? = null,
    onAvatarClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            if (showLyreLogo) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF151926)),
                ) {
                    OrpheusLyreMark(modifier = Modifier.size(19.dp), strokeWidth = 32f)
                }
            } else if (showYtmLogo) {
                YouTubeMusicBadge(modifier = Modifier.size(24.dp))
            }
            Text(
                text = title,
                color = textColor,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (onSearchClick != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .pressable(0.92f, onClick = onSearchClick),
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Поиск",
                        tint = textColor,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(avatarBg)
                    .pressable(0.92f, onClick = onAvatarClick),
            ) {
                if (!avatarUrl.isNullOrBlank()) {
                    GlideImage(
                        transition = CrossFade,
                        model = avatarUrl,
                        contentDescription = "Настройки",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                } else {
                    Text(
                        text = initial.ifBlank { "M" }.take(1).uppercase(),
                        color = textColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun DualCoverBox(
    coverUri: String,
    fallbackColorArgb: Long,
    fallbackTitle: String = "",
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    badge: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(Color(fallbackColorArgb)),
    ) {
        if (coverUri.isNotBlank()) {
            GlideImage(
                transition = CrossFade,
                model = coverUri,
                contentDescription = fallbackTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (fallbackTitle.isNotBlank()) {
            Text(
                text = fallbackTitle.uppercase(),
                color = OrpheusColors.TextPrimary.copy(alpha = 0.88f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(13.dp),
            )
        }
        if (badge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            ) {
                badge()
            }
        }
    }
}

@Composable
fun HeartGlyph(color: Color, modifier: Modifier = Modifier.size(15.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.90f)
            cubicTo(w * 0.12f, h * 0.62f, w * 0.04f, h * 0.36f, w * 0.04f, h * 0.30f)
            cubicTo(w * 0.04f, h * 0.14f, w * 0.16f, h * 0.05f, w * 0.30f, h * 0.05f)
            cubicTo(w * 0.40f, h * 0.05f, w * 0.47f, h * 0.11f, w * 0.50f, h * 0.19f)
            cubicTo(w * 0.53f, h * 0.11f, w * 0.60f, h * 0.05f, w * 0.70f, h * 0.05f)
            cubicTo(w * 0.84f, h * 0.05f, w * 0.96f, h * 0.14f, w * 0.96f, h * 0.30f)
            cubicTo(w * 0.96f, h * 0.36f, w * 0.88f, h * 0.62f, w * 0.50f, h * 0.90f)
            close()
        }
        drawPath(path, color = color)
    }
}

@Composable
fun AiWaveformGlyph(color: Color = OrpheusColors.AccentCoral, modifier: Modifier = Modifier.size(20.dp, 15.dp)) {
    Canvas(modifier = modifier) {
        val heights = floatArrayOf(0.45f, 0.95f, 0.65f, 0.82f, 0.40f)
        val stroke = (size.width / 10f).coerceAtLeast(2f)
        heights.forEachIndexed { idx, frac ->
            val x = size.width * (0.08f + idx * 0.21f)
            val barH = size.height * frac
            val top = (size.height - barH) / 2f
            drawLine(
                color = color,
                start = Offset(x, top),
                end = Offset(x, top + barH),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Handles tapping the AI DJ trigger across Hub Home, Explore, and YTM Home:
 * - If no BYOK AI API key is configured, opens a clean dialog routing straight to Screen 09.
 * - Otherwise opens [AiDjPromptSheet] and launches a live ephemeral [AiDjSessionManager] stream.
 */
@Composable
fun AiDjLaunchHost(
    open: Boolean,
    navController: NavController,
    initialPrompt: String = "",
    onDismiss: () -> Unit,
) {
    if (!open) return
    val scope = rememberCoroutineScope()
    val aiConfig by AiConfigStore.config.collectAsStateWithLifecycle()
    var launching by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var forceSetupDialog by remember { mutableStateOf(false) }

    if (!aiConfig.isConfigured || forceSetupDialog) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = OrpheusColors.SurfaceRaised,
            title = {
                Text(
                    text = "Настройте ИИ API",
                    color = OrpheusColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "Чтобы ИИ DJ запускал живой поток из Spotify и YouTube Music, укажите API-ключ и модель в настройках.",
                    color = OrpheusColors.TextSecondary,
                    fontSize = 13.5.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDismiss()
                        navController.navigate(Routes.SettingsAiApi.route)
                    },
                ) {
                    Text(
                        text = "Настройки ИИ API",
                        color = OrpheusColors.AccentCoral,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "Отмена",
                        color = OrpheusColors.TextSecondary,
                    )
                }
            },
        )
        return
    }

    val providerBadge = "${aiConfig.provider.displayName} · ${aiConfig.modelId}"
    AiDjPromptSheet(
        initialPrompt = initialPrompt,
        providerBadge = providerBadge,
        isLoading = launching,
        errorMessage = errorText,
        onDismiss = {
            if (!launching) onDismiss()
        },
        onLaunch = { prompt ->
            if (launching) return@AiDjPromptSheet
            launching = true
            errorText = null
            scope.launch {
                val res = if (prompt.isBlank()) {
                    AiDjSessionManager.startOpenFlowSession()
                } else {
                    AiDjSessionManager.startPromptSession(prompt)
                }
                launching = false
                if (res.isSuccess) {
                    onDismiss()
                } else {
                    val err = res.exceptionOrNull()
                    if (err is AiNotConfiguredException) {
                        forceSetupDialog = true
                    } else {
                        errorText = err?.message ?: "Не удалось запустить ИИ DJ"
                    }
                }
            }
        },
    )
}

/**
 * Quick-launch prompt sheet for AI DJ (Bento card, Explore moods & YTM Quick Picks).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiDjPromptSheet(
    initialPrompt: String = "",
    providerBadge: String = "ИИ DJ · BYOK API",
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onDismiss: () -> Unit,
    onLaunch: (String) -> Unit,
) {
    var prompt by remember(initialPrompt) { mutableStateOf(initialPrompt) }
    val presets = listOf(
        "Игровые OST" to "ОСТы из Cyberpunk 2077 и NieR:Automata, тёмный синт",
        "Ночной синт" to "Лайтовый вечерний синтвейв и инди без вокала",
        "Под вкус" to "Энергичный поток на основе моих лайков",
    )

    LookSheet(
        onDismissRequest = onDismiss,
        containerColor = OrpheusColors.Surface,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .padding(bottom = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Запустить ИИ DJ",
                    color = OrpheusColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF111B16))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = providerBadge,
                        color = Color(0xFF4ADE80),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = "Напиши настроение, игру, жанр или оставь пустым — ИИ сразу запустит живой поток из Spotify и YT Music.",
                color = OrpheusColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            OutlinedTextField(
                value = prompt,
                onValueChange = { if (!isLoading) prompt = it },
                enabled = !isLoading,
                minLines = 3,
                maxLines = 4,
                placeholder = {
                    Text(
                        text = "Например: ОСТ популярный из аниме или вайбовая лёгкая музыка под работу",
                        color = OrpheusColors.TextMuted,
                        fontSize = 13.sp,
                    )
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = OrpheusColors.SurfaceRaised,
                    unfocusedContainerColor = OrpheusColors.SurfaceRaised,
                    focusedBorderColor = OrpheusColors.AccentCoral,
                    unfocusedBorderColor = OrpheusColors.OrbBorder,
                    focusedTextColor = OrpheusColors.TextPrimary,
                    unfocusedTextColor = OrpheusColors.TextPrimary,
                    cursorColor = OrpheusColors.AccentCoral,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                presets.forEach { (label, full) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(OrpheusColors.SurfaceRaised)
                            .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(16.dp))
                            .clickable(enabled = !isLoading) { prompt = full }
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = label,
                            color = OrpheusColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = OrpheusColors.AccentCoral,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Button(
                onClick = { onLaunch(prompt.trim()) },
                enabled = !isLoading,
                colors = ButtonDefaults.buttonColors(
                    containerColor = OrpheusColors.AccentCoral,
                    contentColor = Color.White,
                    disabledContainerColor = OrpheusColors.AccentCoral.copy(alpha = 0.65f),
                    disabledContentColor = Color.White,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Собираем живую волну…",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                } else {
                    Text(
                        text = "Запустить поток",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
