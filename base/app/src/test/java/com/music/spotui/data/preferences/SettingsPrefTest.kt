package com.music.spotui.data.preferences

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPrefTest {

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

    private fun fakeContext(): Context {
        val prefs = MemoryPrefs()
        return object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        }
    }

    @Test
    fun lyricsExtraSourcesDefaultsToTrueAndPersistsToggle() {
        val ctx = fakeContext()
        assertTrue(isLyricsExtraSources(ctx))
        assertFalse(isLyricsExtraSourcesOff(ctx))

        setLyricsExtraSources(ctx, false)
        assertFalse(isLyricsExtraSources(ctx))
        assertTrue(isLyricsExtraSourcesOff(ctx))

        setLyricsExtraSources(ctx, true)
        assertTrue(isLyricsExtraSources(ctx))
        assertFalse(isLyricsExtraSourcesOff(ctx))
    }

    @Test
    fun collageAndScrubberDefaultsMatchTicket06Spec() {
        assertEquals(CollageStyle.MOSAIC_5, CollageStyle.parse(null))
        assertEquals(ScrubberStyle.WAVE_96, ScrubberStyle.parse(null))
    }

    @Test
    fun miniPlayerAndSingleCoverDefaultsAndParsingMatchTicket03Spec() {
        assertEquals(MiniPlayerStyle.FROSTED_PILL, MiniPlayerStyle.parse(null))
        assertEquals(MiniPlayerStyle.FROSTED_PILL, MiniPlayerStyle.parse("unknown"))
        assertEquals(MiniPlayerStyle.FROSTED_PILL, MiniPlayerStyle.parse("FROSTED_PILL"))
        assertEquals(MiniPlayerStyle.GLASS_STAGE, MiniPlayerStyle.parse("glass_stage"))
        assertEquals(MiniPlayerStyle.GLASS_STAGE, MiniPlayerStyle.parse("GLASS_STAGE"))

        assertEquals(SingleCoverStyle.FULL_BLEED, SingleCoverStyle.parse(null))
        assertEquals(SingleCoverStyle.FULL_BLEED, SingleCoverStyle.parse("unknown"))
        assertEquals(SingleCoverStyle.FULL_BLEED, SingleCoverStyle.parse("FULL_BLEED"))
        assertEquals(SingleCoverStyle.CENTERED, SingleCoverStyle.parse("centered"))
        assertEquals(SingleCoverStyle.CENTERED, SingleCoverStyle.parse("CENTERED"))
    }

    @Test
    fun loudnessNormDefaultsToFalseAndPersistsUnderKeyLoudnessNorm() {
        val ctx = fakeContext()
        assertFalse(isLoudnessNorm(ctx))

        setLoudnessNorm(ctx, true)
        assertTrue(isLoudnessNorm(ctx))
        assertTrue(ctx.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).getBoolean(KEY_LOUDNESS_NORM, false))

        setLoudnessNorm(ctx, false)
        assertFalse(isLoudnessNorm(ctx))
    }

    @Test
    fun humanAndAiLyricsTranslatePrefsDefaultToTrueAndPersist() {
        val ctx = fakeContext()
        assertTrue(isLyricsHumanTranslate(ctx))
        assertTrue(isLyricsAiTranslate(ctx))

        setLyricsHumanTranslate(ctx, false)
        setLyricsAiTranslate(ctx, false)
        assertFalse(isLyricsHumanTranslate(ctx))
        assertFalse(isLyricsAiTranslate(ctx))

        setLyricsHumanTranslate(ctx, true)
        setLyricsAiTranslate(ctx, true)
        assertTrue(isLyricsHumanTranslate(ctx))
        assertTrue(isLyricsAiTranslate(ctx))
    }
}
