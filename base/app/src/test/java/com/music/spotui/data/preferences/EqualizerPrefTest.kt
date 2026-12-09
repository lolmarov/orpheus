package com.music.spotui.data.preferences

import android.content.SharedPreferences
import com.music.spotui.ui.components.AudioRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerPrefTest {

    private class MemoryPrefs : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    @Test
    fun deviceProfileKeysDifferentiateSpeakerWiredUsbAndNamedBluetooth() {
        assertEquals("speaker", AudioRoute(AudioRoute.Kind.SPEAKER, "").deviceProfileKey())
        assertEquals("bt:realme_buds_air8", AudioRoute(AudioRoute.Kind.BLUETOOTH, "realme Buds Air8").deviceProfileKey())
        assertEquals("bt:default", AudioRoute(AudioRoute.Kind.BLUETOOTH, "").deviceProfileKey())
        assertEquals("wired:default", AudioRoute(AudioRoute.Kind.WIRED, "Phone Model", isUsb = false).deviceProfileKey())
        assertEquals("usb:fiio_ka11", AudioRoute(AudioRoute.Kind.WIRED, "FiiO KA11", isUsb = true).deviceProfileKey())
        assertEquals("usb:default", AudioRoute(AudioRoute.Kind.WIRED, "", isUsb = true).deviceProfileKey())
    }

    @Test
    fun perDeviceStoreSavesAndRestoresIndependentProfilesPerDevice() {
        val prefs = MemoryPrefs()
        val store = EqDeviceProfileStore(prefs)
        val btKey = AudioRoute(AudioRoute.Kind.BLUETOOTH, "realme Buds Air8").deviceProfileKey()
        val usbKey = AudioRoute(AudioRoute.Kind.WIRED, "FiiO KA11", isUsb = true).deviceProfileKey()
        val speakerKey = AudioRoute(AudioRoute.Kind.SPEAKER, "").deviceProfileKey()

        store.ensureMigrated(speakerKey)
        assertFalse(store.load(speakerKey).enabled)
        assertEquals(EqPreset.FLAT, store.load(speakerKey).preset)

        // Save custom curve for Bluetooth buds
        val btGains = floatArrayOf(4f, 3f, 1f, 0f, -1f, 0f, 1f, 2f, 3f, 2f)
        store.save(btKey, EqDeviceProfile(enabled = true, preset = EqPreset.CUSTOM, customGains = btGains, customPreamp = -2.5f))

        // Save Vocal preset for USB DAC
        store.save(usbKey, EqDeviceProfile(enabled = true, preset = EqPreset.VOCAL, customGains = FloatArray(10), customPreamp = 0f))

        // Speaker remains untouched
        val loadedSpeaker = store.load(speakerKey)
        assertFalse(loadedSpeaker.enabled)
        assertEquals(EqPreset.FLAT, loadedSpeaker.preset)

        // Re-read from a fresh store instance over same SharedPreferences
        val reloaded = EqDeviceProfileStore(prefs)
        val loadedBt = reloaded.load(btKey)
        assertTrue(loadedBt.enabled)
        assertEquals(EqPreset.CUSTOM, loadedBt.preset)
        assertArrayEquals(btGains, loadedBt.customGains, 0f)
        assertEquals(-2.5f, loadedBt.customPreamp, 0f)

        val loadedUsb = reloaded.load(usbKey)
        assertTrue(loadedUsb.enabled)
        assertEquals(EqPreset.VOCAL, loadedUsb.preset)
    }

    @Test
    fun perDeviceStoreMigratesLegacyGlobalProfileToInitialDeviceOnly() {
        val prefs = MemoryPrefs()
        prefs.edit()
            .putBoolean("enabled", true)
            .putString("preset", EqPreset.ROCK.name)
            .putFloat("gain0", 5f)
            .putFloat("preamp", -4f)
            .apply()

        val store = EqDeviceProfileStore(prefs)
        store.ensureMigrated("speaker")

        val speaker = store.load("speaker")
        assertTrue(speaker.enabled)
        assertEquals(EqPreset.ROCK, speaker.preset)
        assertEquals(5f, speaker.customGains[0], 0f)
        assertEquals(-4f, speaker.customPreamp, 0f)

        // New Bluetooth device starts clean instead of inheriting speaker's Rock preset
        val newBt = store.load("bt:sony_wh_1000xm5")
        assertFalse(newBt.enabled)
        assertEquals(EqPreset.FLAT, newBt.preset)
    }
}
