package com.music.spotui.data.preferences

import android.content.Context
import com.music.spotui.data.repository.DualHomeMerge
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reference to a pinned Hub Home category shelf chosen by the user in [HubFeedEditorSheet].
 */
data class PinnedShelfRef(
    val service: ServiceSource,
    val key: String,
    val title: String,
)

/**
 * Pure persistence & ordering rules for pinned Hub shelves (JVM-testable).
 */
object HubFeedStore {
    fun add(current: List<PinnedShelfRef>, item: PinnedShelfRef): List<PinnedShelfRef> {
        val normKey = item.key.trim().lowercase()
        if (normKey.isBlank()) return current
        if (current.any { it.service == item.service && it.key.trim().lowercase() == normKey }) {
            return current
        }
        return current + item.copy(key = normKey)
    }

    fun remove(current: List<PinnedShelfRef>, service: ServiceSource, key: String, title: String = ""): List<PinnedShelfRef> {
        val normKey = key.trim().lowercase()
        val normTitle = DualHomeMerge.normalizeShelfTitle(title)
        return current.filterNot {
            it.service == service && (
                it.key.trim().lowercase() == normKey ||
                    (normTitle.isNotBlank() && DualHomeMerge.normalizeShelfTitle(it.title) == normTitle)
                )
        }
    }

    fun toggle(current: List<PinnedShelfRef>, item: PinnedShelfRef): List<PinnedShelfRef> =
        if (isPinned(current, item.service, item.key, item.title)) {
            remove(current, item.service, item.key, item.title)
        } else {
            add(current, item)
        }

    fun move(current: List<PinnedShelfRef>, fromIndex: Int, toIndex: Int): List<PinnedShelfRef> {
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return current
        val out = current.toMutableList()
        val moved = out.removeAt(fromIndex)
        out.add(toIndex, moved)
        return out
    }

    fun isPinned(
        current: List<PinnedShelfRef>,
        service: ServiceSource,
        key: String,
        title: String = "",
    ): Boolean {
        val normKey = key.trim().lowercase()
        if (current.any { it.service == service && it.key.trim().lowercase() == normKey }) return true
        val normTitle = DualHomeMerge.normalizeShelfTitle(title)
        return normTitle.isNotBlank() && current.any {
            it.service == service && DualHomeMerge.normalizeShelfTitle(it.title) == normTitle
        }
    }

    fun serialize(items: List<PinnedShelfRef>): String {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("service", item.service.name)
                    put("key", item.key)
                    put("title", item.title)
                },
            )
        }
        return arr.toString()
    }

    fun parse(raw: String?): List<PinnedShelfRef> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val svc = runCatching { ServiceSource.valueOf(o.optString("service")) }.getOrNull() ?: continue
                    val key = o.optString("key").trim().lowercase()
                    val title = o.optString("title").trim()
                    if (key.isNotBlank() && title.isNotBlank()) {
                        add(PinnedShelfRef(svc, key, title))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * SharedPreferences-backed reactive store of user-pinned shelves on Orpheus Hub Home.
 */
object HubFeedPrefs {
    private const val PREF = "hub_feed_prefs"
    private const val KEY_PINNED = "pinned_shelves_v1"

    private fun prefs(context: Context = com.music.spotui.di.Graph.app) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private val _pinned = MutableStateFlow(
        runCatching { HubFeedStore.parse(prefs().getString(KEY_PINNED, null)) }.getOrDefault(emptyList()),
    )
    val pinned: StateFlow<List<PinnedShelfRef>> = _pinned

    private fun save(context: Context, next: List<PinnedShelfRef>) {
        _pinned.value = next
        runCatching {
            prefs(context).edit().putString(KEY_PINNED, HubFeedStore.serialize(next)).apply()
        }
    }

    fun toggle(context: Context, item: PinnedShelfRef) {
        save(context, HubFeedStore.toggle(_pinned.value, item))
    }

    fun add(context: Context, item: PinnedShelfRef) {
        save(context, HubFeedStore.add(_pinned.value, item))
    }

    fun remove(context: Context, service: ServiceSource, key: String) {
        save(context, HubFeedStore.remove(_pinned.value, service, key))
    }

    fun move(context: Context, fromIndex: Int, toIndex: Int) {
        save(context, HubFeedStore.move(_pinned.value, fromIndex, toIndex))
    }

    fun replaceAll(context: Context, items: List<PinnedShelfRef>) {
        save(context, items)
    }

    fun reload(context: Context = com.music.spotui.di.Graph.app) {
        _pinned.value = runCatching {
            HubFeedStore.parse(prefs(context).getString(KEY_PINNED, null))
        }.getOrDefault(emptyList())
    }
}
