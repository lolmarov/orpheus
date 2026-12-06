package com.music.spotui.ai

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.music.spotui.di.Graph
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Abstraction for sealing/unsealing the BYOK API key on device.
 */
interface AiSecretCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String?
}

/**
 * AndroidKeyStore AES-GCM cipher for sealing the BYOK AI API key at rest.
 */
object AndroidKeyStoreAiCipher : AiSecretCipher {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "orpheus_ai_api_master"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH = 12

    @Synchronized
    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, masterKey())
        }
        val payload = cipher.iv + cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    override fun decrypt(cipherText: String): String? {
        val raw = Base64.decode(cipherText, Base64.NO_WRAP)
        if (raw.size <= IV_LENGTH) return null
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(GCM_TAG_BITS, raw.copyOfRange(0, IV_LENGTH)))
        }
        return String(cipher.doFinal(raw, IV_LENGTH, raw.size - IV_LENGTH), Charsets.UTF_8)
    }
}

/**
 * Pure repository helper for persisting [AiConfig] with encrypted API key storage
 * and automatic plaintext fallback only when Keystore is unavailable (e.g. unit tests / broken ROMs).
 */
class AiConfigRepository(
    private val prefs: SharedPreferences,
    private val cipher: AiSecretCipher = AndroidKeyStoreAiCipher,
) {
    fun load(): AiConfig {
        val provider = AiProvider.fromId(prefs.getString(KEY_PROVIDER, null))
        val baseUrl = prefs.getString(KEY_BASE_URL, null)
            ?.takeIf { it.isNotBlank() }
            ?: provider.defaultBaseUrl
        val modelId = prefs.getString(KEY_MODEL_ID, null)
            ?.takeIf { it.isNotBlank() }
            ?: provider.defaultModel
        val apiKey = readApiKey()
        return AiConfig(
            provider = provider,
            baseUrl = baseUrl,
            apiKey = apiKey,
            modelId = modelId,
        )
    }

    fun save(config: AiConfig): AiConfig {
        val clean = AiConfig(
            provider = config.provider,
            baseUrl = LlmClient.normalizeBaseUrl(config.baseUrl),
            apiKey = config.apiKey.trim(),
            modelId = LlmClient.normalizeModelId(config.modelId),
        )
        val editor = prefs.edit()
            .putString(KEY_PROVIDER, clean.provider.id)
            .putString(KEY_BASE_URL, clean.baseUrl)
            .putString(KEY_MODEL_ID, clean.modelId)

        if (clean.apiKey.isEmpty()) {
            editor.remove(KEY_API_KEY_SEALED).remove(KEY_API_KEY_FALLBACK)
        } else {
            val sealed = runCatching { cipher.encrypt(clean.apiKey) }.getOrNull()
            if (sealed != null) {
                editor.putString(KEY_API_KEY_SEALED, sealed).remove(KEY_API_KEY_FALLBACK)
            } else {
                // Fallback when AndroidKeyStore is unavailable.
                editor.putString(KEY_API_KEY_FALLBACK, clean.apiKey).remove(KEY_API_KEY_SEALED)
            }
        }
        editor.apply()
        return clean
    }

    private fun readApiKey(): String {
        val sealed = prefs.getString(KEY_API_KEY_SEALED, null)
        if (!sealed.isNullOrBlank()) {
            val decrypted = runCatching { cipher.decrypt(sealed) }.getOrNull()
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        return prefs.getString(KEY_API_KEY_FALLBACK, null).orEmpty()
    }

    companion object {
        internal const val PREF_NAME = "ai_api_prefs"
        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_BASE_URL = "ai_base_url"
        private const val KEY_MODEL_ID = "ai_model_id"
        private const val KEY_API_KEY_SEALED = "ai_api_key_sealed"
        private const val KEY_API_KEY_FALLBACK = "ai_api_key_fallback"
    }
}

/**
 * Process-wide reactive store for Orpheus AI DJ BYOK configuration.
 */
object AiConfigStore {
    private val mutableConfig = MutableStateFlow(AiConfig())
    val config: StateFlow<AiConfig> = mutableConfig.asStateFlow()

    @Volatile
    private var initialized = false

    fun init(context: Context = Graph.app): AiConfig {
        val repo = repo(context.applicationContext)
        val loaded = repo.load()
        mutableConfig.value = loaded
        initialized = true
        return loaded
    }

    fun current(context: Context = Graph.app): AiConfig {
        if (!initialized) return init(context)
        return mutableConfig.value
    }

    fun save(context: Context, config: AiConfig): AiConfig {
        val saved = repo(context.applicationContext).save(config)
        mutableConfig.value = saved
        initialized = true
        return saved
    }

    private fun repo(context: Context): AiConfigRepository =
        AiConfigRepository(context.getSharedPreferences(AiConfigRepository.PREF_NAME, Context.MODE_PRIVATE))
}
