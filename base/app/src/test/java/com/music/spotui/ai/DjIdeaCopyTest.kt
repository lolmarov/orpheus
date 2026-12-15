package com.music.spotui.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression contract for [parseDjIdeaCopy]: the model may only supply `title` + `prompt` for the seeds
 * it was handed. Identity and context (id, topic, subtitle, cover, expiry, discovery flag, directive)
 * must stay seeded, the result keeps seed order, and any payload that is not a usable copy list is
 * skipped instead of guessed at.
 */
class DjIdeaCopyTest {

    private fun seed(
        id: String,
        title: String,
        subtitle: String = "В вашем вкусе",
        prompt: String = "исходный запрос $id",
        cover: String = "https://img.local/$id.jpg",
        discovery: Boolean = false,
        expiresAtMs: Long = 1_900_000_000_000L,
    ) = DjIdea(
        id = id,
        title = title,
        subtitle = subtitle,
        queryPrompt = prompt,
        coverUri = cover,
        isDiscovery = discovery,
        topicId = "topic-$id",
        expiresAtMs = expiresAtMs,
    )

    private fun copy(id: String, title: String, prompt: String): JSONObject =
        JSONObject().put("id", id).put("title", title).put("prompt", prompt)

    private fun raw(vararg ideas: JSONObject): String {
        val array = JSONArray()
        ideas.forEach { array.put(it) }
        return JSONObject().put("ideas", array).toString()
    }

    @Test
    fun `applies copy to the matching seed and keeps its topic expiry subtitle and cover`() {
        val seeds = listOf(seed("seed-1", "Джаз для вечера"), seed("seed-2", "Быстрый синт"))

        val result = parseDjIdeaCopy(
            raw(copy("seed-1", "Ночной джаз", "Спокойный джаз без вокала")),
            seeds,
        )

        assertEquals(1, result.size)
        val updated = result[0]
        assertEquals("seed-1", updated.id)
        assertEquals("Ночной джаз", updated.title)
        assertEquals("Спокойный джаз без вокала", updated.queryPrompt)
        assertEquals("topic-seed-1", updated.topicId)
        assertEquals("В вашем вкусе", updated.subtitle)
        assertEquals("https://img.local/seed-1.jpg", updated.coverUri)
        assertEquals(1_900_000_000_000L, updated.expiresAtMs)
        assertEquals(false, updated.isDiscovery)
    }

    @Test
    fun `keeps seed order even when the payload lists copies in another order`() {
        val seeds = listOf(seed("a", "А"), seed("b", "Б"))

        val result = parseDjIdeaCopy(
            raw(copy("b", "Би", "би промпт"), copy("a", "Ай", "ай промпт")),
            seeds,
        )

        assertEquals(listOf("a", "b"), result.map { it.id })
        assertEquals(listOf("Ай", "Би"), result.map { it.title })
    }

    @Test
    fun `skips copies for ids that are not among the seeds`() {
        val seeds = listOf(seed("a", "А"))

        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy(raw(copy("ghost", "Призрак", "нет такого сида")), seeds))
    }

    @Test
    fun `keeps the first copy for a duplicated id`() {
        val seeds = listOf(seed("a", "А"))

        val result = parseDjIdeaCopy(
            raw(copy("a", "Первый", "первый промпт"), copy("a", "Второй", "второй промпт")),
            seeds,
        )

        assertEquals(1, result.size)
        assertEquals("Первый", result[0].title)
        assertEquals("первый промпт", result[0].queryPrompt)
    }

    @Test
    fun `skips titles longer than 45 characters`() {
        val seeds = listOf(seed("a", "А"))

        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy(raw(copy("a", "т".repeat(46), "промпт")), seeds))
    }

    @Test
    fun `accepts a title of exactly 45 characters`() {
        val seeds = listOf(seed("a", "А"))
        val boundary = "т".repeat(45)

        val result = parseDjIdeaCopy(raw(copy("a", boundary, "промпт")), seeds)

        assertEquals(boundary, result[0].title)
    }

    @Test
    fun `skips prompts longer than 180 characters`() {
        val seeds = listOf(seed("a", "А"))

        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy(raw(copy("a", "Название", "п".repeat(181))), seeds))
    }

    @Test
    fun `accepts a prompt of exactly 180 characters`() {
        val seeds = listOf(seed("a", "А"))
        val boundary = "п".repeat(180)

        val result = parseDjIdeaCopy(raw(copy("a", "Название", boundary)), seeds)

        assertEquals(boundary, result[0].queryPrompt)
    }

    @Test
    fun `skips blank prompts`() {
        val seeds = listOf(seed("a", "А"))

        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy(raw(copy("a", "Название", "")), seeds))
        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy(raw(copy("a", "Название", "   ")), seeds))
    }

    @Test
    fun `returns nothing for malformed json`() {
        val seeds = listOf(seed("a", "А"))

        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy("""{"ideas":[{"id":"a","title":"X" """, seeds))
        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy("not json at all", seeds))
        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy("", seeds))
    }

    @Test
    fun `returns nothing when the payload is a url`() {
        val seeds = listOf(seed("a", "А"))

        assertEquals(emptyList<DjIdea>(), parseDjIdeaCopy("https://example.com/ideas.json", seeds))
    }

    @Test
    fun `returns nothing when there are no seeds`() {
        assertTrue(parseDjIdeaCopy(raw(copy("a", "А", "промпт")), emptyList()).isEmpty())
    }
}
