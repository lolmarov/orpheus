package com.music.spotui.ai

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiConfigStoreTest {

    private class MemorySharedPreferences : SharedPreferences {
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
                pending.forEach { (k, v) ->
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }

    @Test
    fun `save and load seals api key with cipher and preserves provider settings`() {
        val prefs = MemorySharedPreferences()
        val fakeCipher = object : AiSecretCipher {
            override fun encrypt(plainText: String): String = "ENC(${plainText.reversed()})"
            override fun decrypt(cipherText: String): String? =
                cipherText.removePrefix("ENC(").removeSuffix(")").reversed()
        }
        val repo = AiConfigRepository(prefs, fakeCipher)
        val saved = repo.save(
            AiConfig(
                provider = AiProvider.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/",
                apiKey = " AIza-secret-123 ",
                modelId = "models/gemini-2.5-flash",
            ),
        )
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", saved.baseUrl)
        assertEquals("AIza-secret-123", saved.apiKey)
        assertEquals("gemini-2.5-flash", saved.modelId)
        assertEquals("ENC(321-terces-azIA)", prefs.getString("ai_api_key_sealed", null))
        assertNull(prefs.getString("ai_api_key_fallback", null))

        val loaded = repo.load()
        assertEquals(AiProvider.GEMINI, loaded.provider)
        assertEquals("AIza-secret-123", loaded.apiKey)
        assertEquals("gemini-2.5-flash", loaded.modelId)
    }

    @Test
    fun `falls back gracefully when keystore cipher throws`() {
        val prefs = MemorySharedPreferences()
        val brokenCipher = object : AiSecretCipher {
            override fun encrypt(plainText: String): String = error("No KeyStore")
            override fun decrypt(cipherText: String): String? = error("No KeyStore")
        }
        val repo = AiConfigRepository(prefs, brokenCipher)
        repo.save(
            AiConfig(
                provider = AiProvider.CUSTOM,
                baseUrl = "http://localhost:11434/v1",
                apiKey = "local-key",
                modelId = "qwen2.5",
            ),
        )
        val loaded = repo.load()
        assertEquals(AiProvider.CUSTOM, loaded.provider)
        assertEquals("http://localhost:11434/v1", loaded.baseUrl)
        assertEquals("local-key", loaded.apiKey)
        assertEquals("qwen2.5", loaded.modelId)
    }
}
