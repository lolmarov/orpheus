package com.music.spotui.ui.screens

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.preferences.EqPreset
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.di.EqBands
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.Spatial
import com.music.spotui.ui.components.AudioRoute
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Settings > Playback > Equalizer: Studio Audio Console Variant B styling over the unified
 * 10-band equalizer and preamp for all modes (Spotify WebView via system DynamicsProcessing +
 * LocalPlayer via 24/32-bit EqualizerProcessor for YTM, extensions, downloads, and local files),
 * plus LocalPlayer's spatial audio, speed, and silence skipping (see [EqualizerPref]).
 */
@Composable
fun EqualizerScreen(navController: NavController) {
    val ctx = LocalContext.current
    val pref = EqualizerPref
    val studioShape = RoundedCornerShape(8.dp)
    val localActive = LocalPlayer.active.value
    val gains = pref.gains

    Column(
        Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        ) {
            IconButton(onClick = { navController.popBackStack() }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.accessibility_navigate_back),
                    tint = OrpheusColors.TextPrimary,
                )
            }
            Text(
                stringResource(R.string.equalizer_title),
                color = OrpheusColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(studioShape)
                    .background(if (pref.enabled) OrpheusColors.AccentCoral.copy(alpha = 0.14f) else OrpheusColors.SurfaceRaised)
                    .border(
                        1.dp,
                        if (pref.enabled) OrpheusColors.AccentCoral.copy(alpha = 0.5f) else OrpheusColors.HairlineBorder,
                        studioShape,
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (pref.enabled) {
                        if (localActive) "24/32 PCM" else "DYNAMICS"
                    } else {
                        "BYPASS"
                    },
                    color = if (pref.enabled) OrpheusColors.AccentCoral else OrpheusColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
        ) {
            val route = pref.activeDeviceRoute
            val deviceLabel = when (route.kind) {
                AudioRoute.Kind.BLUETOOTH -> route.name.ifBlank { stringResource(R.string.label_bluetooth) }
                AudioRoute.Kind.WIRED -> when {
                    route.isUsb && route.name.isNotBlank() -> "USB · ${route.name}"
                    route.isUsb -> stringResource(R.string.equalizer_device_usb)
                    else -> stringResource(R.string.headphones)
                }
                AudioRoute.Kind.SPEAKER -> stringResource(R.string.equalizer_device_speaker)
            }
            val deviceIcon = when (route.kind) {
                AudioRoute.Kind.BLUETOOTH -> Icons.Filled.BluetoothAudio
                AudioRoute.Kind.WIRED -> Icons.Filled.Headphones
                AudioRoute.Kind.SPEAKER -> Icons.Filled.Speaker
            }

            // Active audio output device chip (per-device EQ profile)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(studioShape)
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, studioShape)
                    .clickable { AudioRoute.pickOutput(ctx) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = deviceIcon,
                    contentDescription = null,
                    tint = OrpheusColors.AccentCoral,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = deviceLabel,
                        color = OrpheusColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.equalizer_device_profile_hint),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(OrpheusColors.SurfaceRaised)
                        .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.equalizer_device_profile_tag),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                    )
                }
            }

            // Live Studio Console EQ response curve monitor
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(studioShape)
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, studioShape)
                    .padding(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (pref.enabled) Color(0xFF4ADE80) else OrpheusColors.TextMuted),
                        )
                        Text(
                            text = "EQ CURVE · ${stringResource(eqPresetLabel(pref.preset)).uppercase()}",
                            color = OrpheusColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                    Text(
                        text = "PRE ${dbText(pref.preamp)} dB",
                        color = if (pref.enabled) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
                Spacer(Modifier.height(10.dp))
                EqCurvePreviewCanvas(
                    gains = gains,
                    enabled = pref.enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.equalizer_scope),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                )
            }

            Spacer(Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(studioShape)
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, studioShape),
            ) {
                OptionRow(
                    label = stringResource(R.string.equalizer_enable),
                    detail = stringResource(R.string.equalizer_enable_detail),
                    checked = pref.enabled,
                    onChecked = { pref.setEnabled(ctx, it) },
                )
            }

            Section(R.string.equalizer_preset)
            Chips(
                EqPreset.entries.filter { it != EqPreset.CUSTOM || pref.preset == EqPreset.CUSTOM },
                { it == pref.preset },
                { stringResource(eqPresetLabel(it)) },
                enabled = pref.enabled,
            ) { pref.setPreset(ctx, it) }

            Section(R.string.equalizer_bands)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(studioShape)
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, studioShape)
                    .padding(vertical = 8.dp),
            ) {
                for (band in 0 until EqBands.COUNT) {
                    DbSlider(
                        eqBandLabel(band),
                        gains[band],
                        EqBands.MIN_DB..EqBands.MAX_DB,
                        pref.enabled,
                        onChange = { pref.setGain(ctx, band, it, save = false) },
                        onDone = { pref.save(ctx) },
                    )
                }
                HorizontalDivider(
                    color = OrpheusColors.Divider,
                    thickness = 1.dp,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                DbSlider(
                    stringResource(R.string.equalizer_preamp),
                    pref.preamp,
                    EqBands.PREAMP_MIN_DB..EqBands.PREAMP_MAX_DB,
                    pref.enabled,
                    onChange = { pref.setPreamp(ctx, it, save = false) },
                    onDone = { pref.save(ctx) },
                )
                Text(
                    stringResource(R.string.equalizer_preamp_detail),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Text(
                    stringResource(R.string.equalizer_reset),
                    color = if (pref.enabled) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .clip(studioShape)
                        .clickable(enabled = pref.enabled) { pref.setPreset(ctx, EqPreset.FLAT) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }

            Section(R.string.spatial_title)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(studioShape)
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, studioShape),
            ) {
                OptionRow(
                    label = stringResource(R.string.spatial_enable),
                    detail = stringResource(R.string.spatial_detail),
                    checked = pref.spatial,
                    onChecked = { pref.setSpatial(ctx, it) },
                )
                HorizontalDivider(color = OrpheusColors.Divider, thickness = 1.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(
                        stringResource(R.string.spatial_width),
                        color = if (pref.spatial) OrpheusColors.TextPrimary else OrpheusColors.TextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.width(64.dp),
                    )
                    Slider(
                        value = pref.spatialWidth,
                        onValueChange = { pref.setSpatialWidth(ctx, widthStep(it), save = false) },
                        onValueChangeFinished = { pref.setSpatialWidth(ctx, pref.spatialWidth) },
                        valueRange = Spatial.MIN_WIDTH..Spatial.MAX_WIDTH,
                        enabled = pref.spatial,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = OrpheusColors.AccentCoral,
                            activeTrackColor = OrpheusColors.AccentCoral,
                            inactiveTrackColor = OrpheusColors.SurfaceRaised,
                        ),
                    )
                    Text(
                        widthText(pref.spatialWidth),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier
                            .width(64.dp)
                            .padding(start = 8.dp),
                    )
                }
            }

            Section(R.string.equalizer_section_playback)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(studioShape)
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, studioShape)
                    .padding(bottom = 4.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        stringResource(R.string.equalizer_speed),
                        color = OrpheusColors.TextPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.equalizer_speed_detail),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Chips(EqualizerPref.SPEEDS, { it == pref.speed }, { speedText(it) }) { pref.setSpeed(ctx, it) }
                HorizontalDivider(color = OrpheusColors.Divider, thickness = 1.dp)
                OptionRow(
                    label = stringResource(R.string.equalizer_skip_silence),
                    detail = stringResource(R.string.equalizer_skip_silence_detail),
                    checked = pref.skipSilence,
                    onChecked = { pref.setSkipSilence(ctx, it) },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun EqCurvePreviewCanvas(
    gains: FloatArray,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val lineColor = if (enabled) OrpheusColors.AccentCoral else OrpheusColors.TextMuted
    val gridColor = OrpheusColors.HairlineBorder
    Canvas(modifier = modifier) {
        val midY = size.height * 0.5f
        drawLine(gridColor, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.dp.toPx())
        if (gains.isEmpty()) return@Canvas
        val step = if (gains.size > 1) size.width / (gains.size - 1) else size.width
        val path = Path()
        val pts = gains.indices.map { i ->
            val norm = (gains[i] / EqBands.MAX_DB).coerceIn(-1f, 1f)
            Offset(i * step, midY - norm * (size.height * 0.42f))
        }
        pts.forEachIndexed { i, pt ->
            if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
        }
        drawPath(
            path = path,
            color = lineColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        pts.forEach { pt ->
            drawCircle(color = lineColor, radius = 2.5.dp.toPx(), center = pt)
        }
    }
}

/** A row of Studio Console chips, scrolling sideways when they do not fit. */
@Composable
private fun <T> Chips(items: List<T>, selected: (T) -> Boolean, label: @Composable (T) -> String, enabled: Boolean = true, onPick: (T) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        for (item in items) {
            val on = selected(item)
            Text(
                label(item),
                color = if (on) Color.White else if (enabled) OrpheusColors.TextPrimary else OrpheusColors.TextMuted,
                fontSize = 13.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier
                    .clip(shape)
                    .background(
                        when {
                            on && enabled -> OrpheusColors.AccentCoral
                            on -> OrpheusColors.SurfaceRaised
                            else -> OrpheusColors.Surface
                        },
                    )
                    .border(
                        1.dp,
                        if (on && enabled) OrpheusColors.AccentCoral else OrpheusColors.HairlineBorder,
                        shape,
                    )
                    .clickable(enabled = enabled) { onPick(item) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
    }
}

/** One band (or the preamp): its name, a slider in 0.5 dB steps and its gain. */
@Composable
private fun DbSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean,
    onChange: (Float) -> Unit, onDone: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            label,
            color = if (enabled) OrpheusColors.TextPrimary else OrpheusColors.TextMuted,
            fontSize = 12.5.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier.width(62.dp),
        )
        Slider(
            value = value,
            onValueChange = { onChange((it * 2).let(Math::round) / 2f) },
            onValueChangeFinished = onDone,
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = OrpheusColors.AccentCoral,
                activeTrackColor = OrpheusColors.AccentCoral,
                inactiveTrackColor = OrpheusColors.SurfaceRaised,
            ),
        )
        Text(
            stringResource(R.string.equalizer_db, dbText(value)),
            color = if (enabled) OrpheusColors.TextSecondary else OrpheusColors.TextMuted,
            fontSize = 12.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier
                .width(62.dp)
                .padding(start = 8.dp),
        )
    }
}

/** "+3", "0", "-1.5": a gain as both looks show it. */
internal fun dbText(db: Float): String {
    val v = Math.round(db * 2) / 2f
    val s = if (v == Math.floor(v.toDouble()).toFloat()) v.toInt().toString() else String.format(java.util.Locale.getDefault(), "%.1f", v)
    return if (v > 0) "+$s" else s
}

/** The spatial width in steps of 5 %. */
internal fun widthStep(width: Float): Float = Math.round(width * 20) / 20f

/** "160 %", "160%": the spatial width as a percentage, in the phone's language. */
internal fun widthText(width: Float): String =
    java.text.NumberFormat.getPercentInstance(java.util.Locale.getDefault()).format(widthStep(width).toDouble())

/** "1×", "1,25×" in the phone's language. */
internal fun speedText(speed: Float): String = com.music.spotui.ui.components.speedLabel(speed.toDouble()) + "×"

/** "31 Hz", "1 kHz", "16 kHz". */
@Composable
internal fun eqBandLabel(band: Int): String {
    val hz = EqBands.FREQUENCIES[band]
    return if (hz >= 1000f) stringResource(R.string.equalizer_khz, com.music.spotui.ui.components.speedLabel(hz / 1000.0))
    else stringResource(R.string.equalizer_hz, hz.toInt().toString())
}

internal fun eqPresetLabel(p: EqPreset): Int = when (p) {
    EqPreset.FLAT -> R.string.eq_preset_flat
    EqPreset.BASS_BOOST -> R.string.eq_preset_bass_boost
    EqPreset.BASS_CUT -> R.string.eq_preset_bass_cut
    EqPreset.TREBLE_BOOST -> R.string.eq_preset_treble_boost
    EqPreset.TREBLE_CUT -> R.string.eq_preset_treble_cut
    EqPreset.VOCAL -> R.string.eq_preset_vocal
    EqPreset.ROCK -> R.string.eq_preset_rock
    EqPreset.POP -> R.string.eq_preset_pop
    EqPreset.JAZZ -> R.string.eq_preset_jazz
    EqPreset.CLASSICAL -> R.string.eq_preset_classical
    EqPreset.ELECTRONIC -> R.string.eq_preset_electronic
    EqPreset.HIP_HOP -> R.string.eq_preset_hip_hop
    EqPreset.ACOUSTIC -> R.string.eq_preset_acoustic
    EqPreset.SPOKEN_WORD -> R.string.eq_preset_spoken_word
    EqPreset.CUSTOM -> R.string.eq_preset_custom
}
