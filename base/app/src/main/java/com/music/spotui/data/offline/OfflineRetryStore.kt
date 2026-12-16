package com.music.spotui.data.offline

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Small offline-only JSON store for retryable failed download requests. It lives beside
 * pending.json in the offline folder, so a retry tapped after an app restart can rebuild
 * the request from persisted metadata instead of silently doing nothing.
 */
internal object OfflineRetryStore {
    private fun file(name: String): File? =
        runCatching { OfflineStore.pendingFile.parentFile?.let { File(it, name) } }.getOrNull()

    fun musicFile(): File? = file("music-retry.json")
    fun podcastFile(): File? = file("podcasts-retry.json")

    fun read(file: File?): List<JSONObject> {
        if (file == null || !file.isFile) return emptyList()
        return runCatching {
            val a = JSONArray(file.readText())
            (0 until a.length()).mapNotNull { i -> runCatching { a.getJSONObject(i) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    fun write(file: File?, objects: List<JSONObject>) {
        if (file == null) return
        runCatching {
            val a = JSONArray()
            objects.forEach { a.put(it) }
            com.music.spotui.data.writeTextSafely(file, a.toString())
        }
    }

    fun clear(file: File?) {
        runCatching { file?.delete() }
    }
}
