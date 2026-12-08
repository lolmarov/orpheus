package com.music.spotui.extensions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-scoped cache for resolved stream quality badges (`SP · AAC 128 kbit/s`,
 * `YM · OPUS 131 kbit/s`, `MC · FLAC 24/44.1`) keyed by normalized `trackUri`.
 *
 * Lives outside [com.music.spotui.ui.screens.PlayerScreen] composition lifecycle so collapsing
 * and reopening the player for the same track renders the badge immediately without waiting
 * for bridge/format re-resolution.
 */
class StreamQualityStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxEntries
    }
    private val _entries = MutableStateFlow<Map<String, String>>(emptyMap())
    val entries: StateFlow<Map<String, String>> = _entries.asStateFlow()

    fun get(trackUri: String): String? {
        val key = normalizeUri(trackUri)
        if (key.isBlank()) return null
        synchronized(lock) {
            return cache[key]
        }
    }

    fun put(trackUri: String, label: String) {
        val key = normalizeUri(trackUri)
        val cleanLabel = label.trim()
        if (key.isBlank() || cleanLabel.isBlank()) return
        synchronized(lock) {
            if (cache[key] == cleanLabel) return
            cache[key] = cleanLabel
            _entries.value = cache.toMap()
        }
    }

    fun invalidate(trackUri: String) {
        val key = normalizeUri(trackUri)
        if (key.isBlank()) return
        synchronized(lock) {
            if (cache.remove(key) != null) {
                _entries.value = cache.toMap()
            }
        }
    }

    fun invalidatePrefix(prefix: String) {
        if (prefix.isBlank()) return
        synchronized(lock) {
            val removed = cache.keys.removeAll { it.startsWith(prefix) }
            if (removed) {
                _entries.value = cache.toMap()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (cache.isEmpty()) return
            cache.clear()
            _entries.value = emptyMap()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256

        fun normalizeUri(rawUri: String): String {
            val trimmed = rawUri.trim()
            if (trimmed.isBlank()) return ""
            return when {
                trimmed.startsWith("ytmusic://track/") -> {
                    val vid = trimmed.removePrefix("ytmusic://track/")
                        .substringBefore('?')
                        .substringBefore('|')
                        .trim()
                    if (vid.isBlank()) "" else "ytmusic:track:$vid"
                }
                trimmed.startsWith("ytmusic:track:") -> {
                    val vid = trimmed.removePrefix("ytmusic:track:")
                        .substringBefore('?')
                        .substringBefore('|')
                        .trim()
                    if (vid.isBlank()) "" else "ytmusic:track:$vid"
                }
                else -> trimmed.substringBefore('?').substringBefore('|').trim()
            }
        }

        fun codecName(mime: String): String = when {
            "mp4a" in mime -> "AAC"
            "flac" in mime -> "FLAC"
            "opus" in mime -> "Opus"
            "vorbis" in mime -> "Ogg Vorbis"
            "mpeg" in mime -> "MP3"
            else -> mime.substringBefore(';').substringAfter('/').uppercase()
        }

        fun formatSpotifyLabel(bitrateBps: Int, mime: String): String? {
            if (bitrateBps <= 0) return null
            val codec = codecName(mime).trim()
            val kbps = bitrateBps / 1000
            return if (codec.isNotBlank()) "SP · $codec $kbps kbit/s" else "SP · $kbps kbit/s"
        }
    }
}

object StreamQualityCache {
    private val store = StreamQualityStore()

    val entries: StateFlow<Map<String, String>> get() = store.entries

    fun normalizeUri(rawUri: String): String = StreamQualityStore.normalizeUri(rawUri)

    fun get(trackUri: String): String? = store.get(trackUri)

    fun put(trackUri: String, label: String) = store.put(trackUri, label)

    fun invalidate(trackUri: String) = store.invalidate(trackUri)

    fun invalidatePrefix(prefix: String) = store.invalidatePrefix(prefix)

    fun clear() = store.clear()

    fun codecName(mime: String): String = StreamQualityStore.codecName(mime)

    fun formatSpotifyLabel(bitrateBps: Int, mime: String): String? =
        StreamQualityStore.formatSpotifyLabel(bitrateBps, mime)
}
