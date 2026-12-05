package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusLyreMark
import com.music.spotui.ui.theme.SpotifyBadge
import com.music.spotui.ui.theme.YouTubeMusicBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Screen 06: Mandatory sign-in gate shown when neither Spotify nor YouTube Music has an active
 * authenticated session. There is no "Skip" option; continuing into Orpheus unlocks only once
 * `status.hasAnyAccount` (`spotifyConnected || ytmConnected`) is true.
 */
@Composable
fun WelcomeScreen(
    status: AccountStatus,
    onSpotifyLogin: () -> Unit,
    onYtmLogin: () -> Unit,
    onContinue: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tv = remember { com.music.spotui.ui.tv.Tv.isTv(ctx) }
    val continueFocus = remember { FocusRequester() }
    var continueFocused by remember { mutableStateOf(false) }

    val parts = remember { List(4) { Animatable(0f) } }
    LaunchedEffect(Unit) {
        parts.forEachIndexed { i, a ->
            launch {
                delay(100L + i * 110L)
                a.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
            }
        }
    }
    if (tv && status.hasAnyAccount) {
        LaunchedEffect(Unit) { delay(250); runCatching { continueFocus.requestFocus() } }
    }

    fun Modifier.rise(i: Int) = graphicsLayer {
        val v = parts[i].value
        alpha = v
        translationY = (1f - v) * 18.dp.toPx()
    }

    val shakeOffset = remember { Animatable(0f) }
    val requirementMessage = stringResource(R.string.welcome_requirement_hint)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background),
    ) {
        Column(
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 20.dp, vertical = 24.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Header with Orpheus vector lyre mark
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 36.dp)
                        .rise(0),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF151926))
                            .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(20.dp)),
                    ) {
                        OrpheusLyreMark(
                            modifier = Modifier.size(38.dp),
                            strokeWidth = 26f,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "Orpheus",
                        color = OrpheusColors.TextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.welcome_subtitle),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }

                // Service cards (Spotify + YouTube Music)
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ServiceConnectCard(
                        title = "Spotify",
                        connected = status.spotifyConnected,
                        connectedColor = Color(0xFF4ADE80),
                        connectedBg = Color(0xFF111B16),
                        connectedBorder = OrpheusColors.SpotifyBrand.copy(alpha = 0.35f),
                        badgeBg = OrpheusColors.SpotifyBrand.copy(alpha = 0.16f),
                        subtitle = if (status.spotifyConnected) {
                            status.spotifyUser?.takeIf { it.isNotBlank() }
                                ?.let { stringResource(R.string.welcome_connected_user, it) }
                                ?: stringResource(R.string.welcome_connected)
                        } else {
                            stringResource(R.string.welcome_spotify_subtitle)
                        },
                        icon = { SpotifyBadge(modifier = Modifier.size(28.dp)) },
                        onClick = onSpotifyLogin,
                        modifier = Modifier.rise(1),
                    )

                    ServiceConnectCard(
                        title = "YouTube Music",
                        connected = status.ytmConnected,
                        connectedColor = Color(0xFFF06277),
                        connectedBg = Color(0xFF1D1318),
                        connectedBorder = OrpheusColors.YouTubeMusicBrand.copy(alpha = 0.38f),
                        badgeBg = OrpheusColors.YouTubeMusicBrand.copy(alpha = 0.18f),
                        subtitle = if (status.ytmConnected) {
                            status.ytmUser?.takeIf { it.isNotBlank() }
                                ?.let { stringResource(R.string.welcome_connected_user, it) }
                                ?: stringResource(R.string.welcome_connected)
                        } else {
                            stringResource(R.string.welcome_ytm_subtitle)
                        },
                        icon = { YouTubeMusicBadge(modifier = Modifier.size(28.dp)) },
                        onClick = onYtmLogin,
                        modifier = Modifier.rise(2),
                    )
                }
            }

            // Bottom mandatory CTA (active ONLY when at least one service is connected)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .rise(3),
            ) {
                val ctaBg by animateColorAsState(
                    targetValue = if (status.hasAnyAccount) OrpheusColors.AccentCoral else OrpheusColors.SurfaceRaised,
                    animationSpec = tween(220),
                    label = "welcomeCtaBg",
                )
                val ctaTextColor by animateColorAsState(
                    targetValue = if (status.hasAnyAccount) Color.White else OrpheusColors.TextMuted,
                    animationSpec = tween(220),
                    label = "welcomeCtaText",
                )

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .graphicsLayer { translationX = shakeOffset.value }
                        .then(
                            if (tv) Modifier.focusRequester(continueFocus).onFocusChanged { continueFocused = it.isFocused }
                            else Modifier
                        )
                        .clip(RoundedCornerShape(50))
                        .background(ctaBg)
                        .then(
                            if (!status.hasAnyAccount) Modifier.border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(50))
                            else Modifier
                        )
                        .then(if (continueFocused) Modifier.border(2.5.dp, Color.White, RoundedCornerShape(50)) else Modifier)
                        .clickable(role = Role.Button) {
                            if (status.hasAnyAccount) {
                                onContinue()
                            } else {
                                scope.launch {
                                    for (dx in listOf(-14f, 14f, -10f, 10f, -5f, 0f)) {
                                        shakeOffset.animateTo(dx, tween(40))
                                    }
                                }
                                Toast.makeText(ctx, requirementMessage, Toast.LENGTH_SHORT).show()
                            }
                        },
                ) {
                    Text(
                        text = stringResource(R.string.welcome_continue),
                        color = ctaTextColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                }

                Text(
                    text = requirementMessage,
                    color = OrpheusColors.TextMuted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun ServiceConnectCard(
    title: String,
    connected: Boolean,
    connectedColor: Color,
    connectedBg: Color,
    connectedBorder: Color,
    badgeBg: Color,
    subtitle: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg by animateColorAsState(
        targetValue = if (connected) connectedBg else OrpheusColors.Surface,
        animationSpec = tween(200),
        label = "svcBg",
    )
    val border by animateColorAsState(
        targetValue = if (connected) connectedBorder else OrpheusColors.HairlineBorder,
        animationSpec = tween(200),
        label = "svcBorder",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .height(74.dp)
            .pressable(0.98f, onClick = onClick)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        ) {
            icon()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = OrpheusColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = if (connected) connectedColor else OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (connected) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(badgeBg),
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = stringResource(R.string.welcome_connected),
                    tint = connectedColor,
                    modifier = Modifier.size(16.dp),
                )
            }
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(OrpheusColors.SurfaceMuted)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = stringResource(R.string.welcome_sign_in_action),
                    color = OrpheusColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** A soft glow used behind SetupScreen. */
@Composable
internal fun Glow(modifier: Modifier = Modifier, alpha: Float = 0.30f) {
    val reduce = com.music.spotui.ui.look.rememberReduceMotion()
    val phase = if (reduce) 0f else {
        val t = rememberInfiniteTransition(label = "glow")
        val p by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(16_000, easing = LinearEasing)), label = "phase")
        p
    }
    Canvas(modifier) {
        val c = Offset(size.width * (0.5f + 0.12f * sin(phase)), size.height * (0.30f + 0.05f * cos(phase)))
        val r = size.width * 1.05f
        drawCircle(Brush.radialGradient(listOf(AppAccent.copy(alpha = alpha), Color.Transparent), c, r), r, c)
    }
}
