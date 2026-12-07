package com.music.spotui.data.preferences

import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubFeedPrefsTest {

    @Test
    fun addRemoveMoveAndRoundTripSerialization() {
        val sp = PinnedShelfRef(ServiceSource.SPOTIFY, "spotify:section:made_for_you", "Персональные подборки")
        val yt1 = PinnedShelfRef(ServiceSource.YTM, "ytm:миксы из треков", "Миксы из треков")
        val yt2 = PinnedShelfRef(ServiceSource.YTM, "ytm:видеоклипы для вас", "Видеоклипы для вас")

        var list = emptyList<PinnedShelfRef>()
        list = HubFeedStore.add(list, sp)
        list = HubFeedStore.add(list, yt1)
        list = HubFeedStore.add(list, sp) // idempotent
        list = HubFeedStore.add(list, yt2)

        assertEquals(3, list.size)
        assertTrue(HubFeedStore.isPinned(list, ServiceSource.SPOTIFY, "SPOTIFY:SECTION:MADE_FOR_YOU"))

        // Reorder yt2 up to index 1
        list = HubFeedStore.move(list, 2, 1)
        assertEquals(listOf(sp, yt2, yt1), list)

        // Round-trip JSON
        val json = HubFeedStore.serialize(list)
        val restored = HubFeedStore.parse(json)
        assertEquals(list, restored)

        // Remove yt2
        list = HubFeedStore.remove(restored, ServiceSource.YTM, "ytm:видеоклипы для вас")
        assertEquals(listOf(sp, yt1), list)
        assertFalse(HubFeedStore.isPinned(list, ServiceSource.YTM, "ytm:видеоклипы для вас"))
    }

    @Test
    fun moveHandlesBoundaryAndInvalidIndicesSafely() {
        val sp = PinnedShelfRef(ServiceSource.SPOTIFY, "sp:1", "One")
        val yt1 = PinnedShelfRef(ServiceSource.YTM, "yt:2", "Two")
        val yt2 = PinnedShelfRef(ServiceSource.YTM, "yt:3", "Three")
        val items = listOf(sp, yt1, yt2)

        assertEquals(emptyList<PinnedShelfRef>(), HubFeedStore.move(emptyList(), 0, 0))
        assertEquals(listOf(sp), HubFeedStore.move(listOf(sp), 0, 0))
        assertEquals(items, HubFeedStore.move(items, 1, 1))
        assertEquals(items, HubFeedStore.move(items, -1, 1))
        assertEquals(items, HubFeedStore.move(items, 1, -1))
        assertEquals(items, HubFeedStore.move(items, 0, 3))
        assertEquals(items, HubFeedStore.move(items, 3, 0))

        // First to last and back
        val firstToLast = HubFeedStore.move(items, 0, 2)
        assertEquals(listOf(yt1, yt2, sp), firstToLast)
        val lastToFirst = HubFeedStore.move(firstToLast, 2, 0)
        assertEquals(items, lastToFirst)
    }

    @Test
    fun isPinnedAndToggleMatchNormalizedTitlesAcrossDifferentSectionIdsPerService() {
        val current = listOf(
            PinnedShelfRef(ServiceSource.SPOTIFY, "spotify:section:old_mfy", "Только для тебя, lolMarov"),
            PinnedShelfRef(ServiceSource.SPOTIFY, "spotify:section:old_st", "Soundtrack your Monday morning"),
        )

        assertTrue(HubFeedStore.isPinned(current, ServiceSource.SPOTIFY, "spotify:section:new_mfy", "Только для тебя"))
        assertTrue(HubFeedStore.isPinned(current, ServiceSource.SPOTIFY, "spotify:section:new_st", "Soundtrack your Monday late night"))
        assertFalse(HubFeedStore.isPinned(current, ServiceSource.YTM, "ytm:только для тебя", "Только для тебя"))

        val afterUntoggle = HubFeedStore.toggle(
            current,
            PinnedShelfRef(ServiceSource.SPOTIFY, "spotify:section:new_mfy", "Только для тебя"),
        )
        assertEquals(1, afterUntoggle.size)
        assertEquals("spotify:section:old_st", afterUntoggle.single().key)
    }
}
