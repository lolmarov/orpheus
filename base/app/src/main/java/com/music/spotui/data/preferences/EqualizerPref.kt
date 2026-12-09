package com.music.spotui.data.preferences

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.di.EqBands
import com.music.spotui.di.EqTuning
import com.music.spotui.di.Equalizer
import com.music.spotui.di.Graph
import com.music.spotui.di.Spatial
import com.music.spotui.ui.components.AudioRoute

/** The equalizer's ready-made curves: ten band gains and the preamp that keeps them under full scale, in dB. */
enum class EqPreset(val gains: FloatArray, val preamp: Float) {
    FLAT(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), 0f),
    BASS_BOOST(floatArrayOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f), -5f),
    BASS_CUT(floatArrayOf(-6f, -5f, -4f, -2f, 0f, 0f, 0f, 0f, 0f, 0f), 0f),
    TREBLE_BOOST(floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f), -5f),
    TREBLE_CUT(floatArrayOf(0f, 0f, 0f, 0f, 0f, -1f, -2f, -4f, -5f, -6f), 0f),
    VOCAL(floatArrayOf(-2f, -2f, -1f, 0f, 2f, 4f, 4f, 2f, 0f, -1f), -3f),
    ROCK(floatArrayOf(5f, 4f, 2f, -1f, -2f, -1f, 1f, 3f, 4f, 5f), -4f),
    POP(floatArrayOf(-1f, 1f, 3f, 4f, 3f, 0f, -1f, -1f, 1f, 2f), -3f),
    JAZZ(floatArrayOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f), -2f),
    CLASSICAL(floatArrayOf(3f, 2f, 1f, 0f, 0f, 0f, -1f, -1f, 1f, 2f), -2f),
    ELECTRONIC(floatArrayOf(5f, 4f, 1f, 0f, -2f, 1f, 0f, 1f, 4f, 5f), -4f),
    HIP_HOP(floatArrayOf(5f, 4f, 2f, 3f, -1f, -1f, 1f, -1f, 2f, 3f), -4f),
    ACOUSTIC(floatArrayOf(4f, 4f, 3f, 1f, 2f, 1f, 3f, 3f, 3f, 2f), -4f),
    SPOKEN_WORD(floatArrayOf(-4f, -3f, 0f, 1f, 3f, 4f, 4f, 3f, 1f, -2f), -3f),
    /** The user's own curve (a band or the preamp moved by hand). */
    CUSTOM(FloatArray(10), 0f),
}

internal data class EqDeviceProfile(
    val enabled: Boolean = false,
    val preset: EqPreset = EqPreset.FLAT,
    val customGains: FloatArray = FloatArray(EqBands.COUNT),
    val customPreamp: Float = 0f,
) {
    val gains: FloatArray get() = if (preset == EqPreset.CUSTOM) customGains else preset.gains
    val preamp: Float get() = if (preset == EqPreset.CUSTOM) customPreamp else preset.preamp

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EqDeviceProfile) return false
        return enabled == other.enabled &&
            preset == other.preset &&
            customGains.contentEquals(other.customGains) &&
            customPreamp == other.customPreamp
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + preset.hashCode()
        result = 31 * result + customGains.contentHashCode()
        result = 31 * result + customPreamp.hashCode()
        return result
    }
}

/**
 * Pure per-device EQ profile persistence over [SharedPreferences], keeping independent curves
 * for speaker, wired/USB, and named Bluetooth outputs.
 */
internal class EqDeviceProfileStore(private val prefs: SharedPreferences) {
    fun ensureMigrated(initialDeviceKey: String) {
        if (prefs.getBoolean(KEY_PER_DEVICE_MIGRATED, false)) return
        val hasLegacy = prefs.contains("enabled") || prefs.contains("preset") || prefs.contains("preamp") ||
            (0 until EqBands.COUNT).any { prefs.contains("gain$it") }
        if (hasLegacy) {
            val legacy = EqDeviceProfile(
                enabled = prefs.getBoolean("enabled", false),
                preset = runCatching { EqPreset.valueOf(prefs.getString("preset", null) ?: "FLAT") }.getOrDefault(EqPreset.FLAT),
                customGains = FloatArray(EqBands.COUNT) { prefs.getFloat("gain$it", 0f) },
                customPreamp = prefs.getFloat("preamp", 0f),
            )
            save(initialDeviceKey, legacy)
        }
        prefs.edit().putBoolean(KEY_PER_DEVICE_MIGRATED, true).apply()
    }

    fun hasProfile(deviceKey: String): Boolean = prefs.getBoolean(savedKey(deviceKey), false)

    fun load(deviceKey: String): EqDeviceProfile {
        if (!hasProfile(deviceKey)) return EqDeviceProfile()
        val pfx = prefix(deviceKey)
        return EqDeviceProfile(
            enabled = prefs.getBoolean("${pfx}enabled", false),
            preset = runCatching { EqPreset.valueOf(prefs.getString("${pfx}preset", null) ?: "FLAT") }.getOrDefault(EqPreset.FLAT),
            customGains = FloatArray(EqBands.COUNT) { prefs.getFloat("${pfx}gain$it", 0f) },
            customPreamp = prefs.getFloat("${pfx}preamp", 0f),
        )
    }

    fun save(deviceKey: String, profile: EqDeviceProfile) {
        val pfx = prefix(deviceKey)
        prefs.edit().apply {
            putBoolean(KEY_PER_DEVICE_MIGRATED, true)
            putBoolean(savedKey(deviceKey), true)
            putBoolean("${pfx}enabled", profile.enabled)
            putString("${pfx}preset", profile.preset.name)
            profile.customGains.forEachIndexed { i, v -> putFloat("${pfx}gain$i", v) }
            putFloat("${pfx}preamp", profile.customPreamp)
            // Keep legacy keys mirrored for backwards compatibility with the active profile.
            putBoolean("enabled", profile.enabled)
            putString("preset", profile.preset.name)
            profile.customGains.forEachIndexed { i, v -> putFloat("gain$i", v) }
            putFloat("preamp", profile.customPreamp)
        }.apply()
    }

    private fun prefix(deviceKey: String): String = "dev_${deviceKey}_"
    private fun savedKey(deviceKey: String): String = "${prefix(deviceKey)}saved"

    private companion object {
        const val KEY_PER_DEVICE_MIGRATED = "per_device_migrated"
    }
}

/**
 * The unified equalizer (all modes: Spotify WebView via [com.music.spotui.di.SystemEqBridge]
 * `DynamicsProcessing`, plus [com.music.spotui.di.LocalPlayer] via `EqualizerProcessor` for
 * YouTube Music, extensions, downloads, and local files), per-output-device EQ profiles via
 * [AudioDeviceCallback], and the local player's spatial audio, speed, and silence skipping.
 */
object EqualizerPref {
    private const val PREF = "equalizer_prefs"
    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun store(c: Context) = EqDeviceProfileStore(prefs(c))

    val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

    var activeDeviceRoute by mutableStateOf(AudioRoute(AudioRoute.Kind.SPEAKER, ""))
        private set
    private var activeDeviceKey: String = activeDeviceRoute.deviceProfileKey()
    @Volatile private var callbackRegistered = false
    @Volatile private var initialized = false

    var enabled by mutableStateOf(false)
        private set
    var preset by mutableStateOf(EqPreset.FLAT)
        private set
    private var customGains by mutableStateOf(FloatArray(EqBands.COUNT))
    private var customPreamp by mutableStateOf(0f)
    var speed by mutableStateOf(1f)
        private set
    var skipSilence by mutableStateOf(false)
        private set
    var spatial by mutableStateOf(false)
        private set
    var spatialWidth by mutableStateOf(Spatial.DEFAULT_WIDTH)
        private set

    /** The gains shown and heard: the preset's, or the user's own. */
    val gains: FloatArray get() = if (preset == EqPreset.CUSTOM) customGains else preset.gains
    val preamp: Float get() = if (preset == EqPreset.CUSTOM) customPreamp else preset.preamp

    init {
        if (Graph.isInitialized) init(Graph.app)
    }

    fun init(context: Context) {
        val app = context.applicationContext ?: context
        if (!initialized) {
            initialized = true
            val p = prefs(app)
            speed = p.getFloat("speed", 1f).coerceIn(0.5f, 2f)
            skipSilence = p.getBoolean("skip_silence", false)
            spatial = p.getBoolean("spatial", false)
            spatialWidth = p.getFloat("spatial_width", Spatial.DEFAULT_WIDTH).coerceIn(Spatial.MIN_WIDTH, Spatial.MAX_WIDTH)
        }
        val route = AudioRoute.current(app)
        val key = route.deviceProfileKey()
        activeDeviceRoute = route
        activeDeviceKey = key
        val st = store(app)
        st.ensureMigrated(key)
        applyProfile(st.load(key))
        push()
        registerDeviceCallback(app)
    }

    private fun registerDeviceCallback(appContext: Context) {
        if (callbackRegistered) return
        callbackRegistered = true
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val handler = Handler(Looper.getMainLooper())
            am.registerAudioDeviceCallback(
                object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) {
                        refreshOutputDevice(appContext)
                    }

                    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) {
                        refreshOutputDevice(appContext)
                    }
                },
                handler,
            )
        }
    }

    /** Refreshes the active audio output device and applies its saved EQ profile when changed. */
    fun refreshOutputDevice(c: Context) {
        val app = c.applicationContext ?: c
        val route = AudioRoute.current(app)
        val newKey = route.deviceProfileKey()
        activeDeviceRoute = route
        if (newKey != activeDeviceKey) {
            activeDeviceKey = newKey
            applyProfile(store(app).load(newKey))
            push()
        }
    }

    private fun applyProfile(profile: EqDeviceProfile) {
        enabled = profile.enabled
        preset = profile.preset
        customGains = profile.customGains.copyOf()
        customPreamp = profile.customPreamp
    }

    private fun currentProfile(): EqDeviceProfile =
        EqDeviceProfile(enabled = enabled, preset = preset, customGains = customGains.copyOf(), customPreamp = customPreamp)

    fun setEnabled(c: Context, on: Boolean) {
        enabled = on
        store(c).save(activeDeviceKey, currentProfile())
        push()
    }

    fun setPreset(c: Context, value: EqPreset) {
        // Custom picked from the list: the curve last made by hand.
        preset = value
        store(c).save(activeDeviceKey, currentProfile())
        push()
    }

    /**
     * A band moved by hand: the curve shown becomes the user's own, from where it was. Heard at
     * once; kept when [save] (a slider saves once, at the end of its drag, see [save]).
     */
    fun setGain(c: Context, band: Int, db: Float, save: Boolean = true) {
        if (band !in 0 until EqBands.COUNT) return
        val g = gains.copyOf().also { it[band] = db.coerceIn(EqBands.MIN_DB, EqBands.MAX_DB) }
        custom(c, g, preamp, save)
    }

    fun setPreamp(c: Context, db: Float, save: Boolean = true) =
        custom(c, gains.copyOf(), db.coerceIn(EqBands.PREAMP_MIN_DB, EqBands.PREAMP_MAX_DB), save)

    private fun custom(c: Context, g: FloatArray, pre: Float, save: Boolean) {
        customGains = g; customPreamp = pre; preset = EqPreset.CUSTOM
        push()
        if (save) save(c)
    }

    /** Keeps the active device's curve as it is now. */
    fun save(c: Context) {
        store(c).save(activeDeviceKey, currentProfile())
    }

    fun setSpeed(c: Context, value: Float) {
        speed = value.coerceIn(0.5f, 2f)
        prefs(c).edit().putFloat("speed", speed).apply()
        com.music.spotui.di.LocalPlayer.applyPlayback()
        // Spotify's page plays at 1× only: the mirror stops off 1×, and starts again at 1×.
        com.music.spotui.di.ConnectMirror.settingChanged()
    }

    fun setSkipSilence(c: Context, on: Boolean) {
        skipSilence = on
        prefs(c).edit().putBoolean("skip_silence", on).apply()
        com.music.spotui.di.LocalPlayer.applyPlayback()
    }

    fun setSpatial(c: Context, on: Boolean) {
        spatial = on
        prefs(c).edit().putBoolean("spatial", on).apply()
        push()
    }

    /** Heard at once, gliding; kept when [save] (a slider saves once, at the end of its drag). */
    fun setSpatialWidth(c: Context, value: Float, save: Boolean = true) {
        spatialWidth = value.coerceIn(Spatial.MIN_WIDTH, Spatial.MAX_WIDTH)
        push()
        if (save) prefs(c).edit().putFloat("spatial_width", spatialWidth).apply()
    }

    /** Hands the curve and the width to the players' audio stages and system EQ bridge. */
    private fun push() {
        Equalizer.current = if (enabled) EqTuning(gains, preamp) else null
        Spatial.current = if (spatial) spatialWidth else null
        com.music.spotui.di.SystemEqBridge.sync()
    }
}
