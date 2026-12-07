package com.music.spotui.data.preferences

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

/**
 * Pure JVM-testable store logic for recent search query history (deduplicated, ordered most-recent first).
 */
object SearchHistoryStore {
    const val MAX_ITEMS = 20

    fun add(current: List<String>, query: String, maxItems: Int = MAX_ITEMS): List<String> {
        val clean = query.trim()
        if (clean.isBlank()) return current
        val rest = current.filterNot { it.equals(clean, ignoreCase = true) }
        return (listOf(clean) + rest).take(maxItems.coerceAtLeast(1))
    }

    fun remove(current: List<String>, query: String): List<String> {
        val clean = query.trim()
        if (clean.isBlank()) return current
        return current.filterNot { it.equals(clean, ignoreCase = true) }
    }

    fun clear(): List<String> = emptyList()

    fun serialize(items: List<String>): String = JSONArray(items).toString()

    fun parse(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val seen = HashSet<String>()
            buildList {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i).trim()
                    if (value.isNotBlank() && seen.add(value.lowercase())) {
                        add(value)
                    }
                    if (size >= MAX_ITEMS) break
                }
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * SharedPreferences-backed persistent recent search queries for Hub and native YouTube Music search.
 */
object SearchHistoryPrefs {
    private const val PREF = "search_history_prefs"
    private const val KEY_QUERIES = "recent_queries_v1"

    private fun prefs(context: Context = com.music.spotui.di.Graph.app) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private val _queries = MutableStateFlow(
        runCatching { SearchHistoryStore.parse(prefs().getString(KEY_QUERIES, null)) }.getOrDefault(emptyList()),
    )
    val queries: StateFlow<List<String>> = _queries

    private fun save(context: Context, next: List<String>) {
        _queries.value = next
        runCatching {
            prefs(context).edit().putString(KEY_QUERIES, SearchHistoryStore.serialize(next)).apply()
        }
    }

    fun record(context: Context, query: String) {
        save(context, SearchHistoryStore.add(_queries.value, query))
    }

    fun remove(context: Context, query: String) {
        save(context, SearchHistoryStore.remove(_queries.value, query))
    }

    fun clear(context: Context) {
        save(context, SearchHistoryStore.clear())
    }
}
