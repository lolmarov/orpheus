package com.music.spotui.ai

import org.json.JSONObject

/** The model supplies copy only. Identity, artwork, reason and expiration stay local. */
internal fun parseDjIdeaCopy(raw: String, seeds: List<DjIdea>): List<DjIdea> {
    if (raw.length > 8192) return emptyList()
    val rows = runCatching { JSONObject(raw).optJSONArray("ideas") }.getOrNull() ?: return emptyList()
    val byId = seeds.associateBy { it.id }
    val accepted = mutableMapOf<String, DjIdea>()
    val unsafe = Regex("""(?i)https?://|www\.|[\p{Cc}]""")
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val seed = byId[row.opt("id") as? String ?: continue] ?: continue
        if (seed.id in accepted) continue
        val title = (row.opt("title") as? String)?.trim() ?: continue
        val prompt = (row.opt("prompt") as? String)?.trim() ?: continue
        if (title.length !in 1..45 || prompt.length !in 1..180 || unsafe.containsMatchIn(title + prompt)) continue
        accepted[seed.id] = seed.copy(title = title, queryPrompt = prompt)
    }
    return seeds.mapNotNull { accepted[it.id] }
}
