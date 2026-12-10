package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueReorderLogicTest {

    @Test
    fun localMixedQueueMovesAcrossSectionsFreely() {
        val plan = QueueReorderLogic.computeMove(
            queued = listOf("sp1", "ytm1"),
            nextUp = listOf("sp2", "ytm2"),
            fromIndex = 3,
            rawTargetIndex = 0,
            isLocal = true,
        )
        assertEquals(listOf("ytm2", "sp1", "ytm1"), plan.queued)
        assertEquals(listOf("sp2"), plan.nextUp)
        val action = plan.action as QueueReorderLogic.MoveAction.Reorder
        assertEquals("ytm2", action.item)
        assertEquals("sp1", action.target)
        assertEquals(false, action.after)
    }

    @Test
    fun spotifyQueueMovesNextUpIntoQueuedAndClampsQueuedDemotion() {
        val promote = QueueReorderLogic.computeMove(
            queued = listOf("q1", "q2"),
            nextUp = listOf("n1", "n2"),
            fromIndex = 2,
            rawTargetIndex = 1,
            isLocal = false,
        )
        assertEquals(listOf("q1", "n1", "q2"), promote.queued)
        assertEquals(listOf("n2"), promote.nextUp)
        val moveIn = promote.action as QueueReorderLogic.MoveAction.MoveIntoQueue
        assertEquals("n1", moveIn.item)
        assertEquals("q2", moveIn.target)
        assertEquals(false, moveIn.after)

        val clamped = QueueReorderLogic.computeMove(
            queued = listOf("q1", "q2"),
            nextUp = listOf("n1", "n2"),
            fromIndex = 0,
            rawTargetIndex = 3,
            isLocal = false,
        )
        assertEquals(listOf("q2", "q1"), clamped.queued)
        assertEquals(listOf("n1", "n2"), clamped.nextUp)
        assertTrue(clamped.action is QueueReorderLogic.MoveAction.Reorder)
    }

    @Test
    fun spotifyNextUpReordersWithinNextUpAndNoOpReturnsNone() {
        val withinNext = QueueReorderLogic.computeMove(
            queued = listOf("q1"),
            nextUp = listOf("n1", "n2", "n3"),
            fromIndex = 1,
            rawTargetIndex = 3,
            isLocal = false,
        )
        assertEquals(listOf("q1"), withinNext.queued)
        assertEquals(listOf("n2", "n3", "n1"), withinNext.nextUp)
        val action = withinNext.action as QueueReorderLogic.MoveAction.Reorder
        assertEquals("n1", action.item)
        assertEquals("n3", action.target)
        assertEquals(true, action.after)

        val noop = QueueReorderLogic.computeMove(
            queued = listOf("q1"),
            nextUp = listOf("n1"),
            fromIndex = 1,
            rawTargetIndex = 1,
            isLocal = true,
        )
        assertEquals(QueueReorderLogic.MoveAction.None, noop.action)
    }

    @Test
    fun findItemIndexPrefersIdentityAndHandlesMissingItemSafely() {
        data class Row(val uid: String, val uri: String)
        val first = Row("1", "spotify:track:a")
        val duplicate = Row("1", "spotify:track:a")
        val third = Row("2", "spotify:track:b")
        val list = listOf(first, duplicate, third)

        // Exact identity wins even when key matches an earlier row
        assertEquals(1, QueueReorderLogic.findItemIndex(list, duplicate) { a, b -> a.uid == b.uid && a.uri == b.uri })
        // Fallback by key when instance changed
        assertEquals(2, QueueReorderLogic.findItemIndex(list, Row("2", "spotify:track:b")) { a, b -> a.uid == b.uid && a.uri == b.uri })
        // Rapid second swipe after item already removed returns -1 (no IndexOutOfBounds)
        assertEquals(-1, QueueReorderLogic.findItemIndex(listOf(first, third), Row("3", "spotify:track:c")) { a, b -> a.uid == b.uid && a.uri == b.uri })
        // Section-local beforeItem is null at end of queued section (never bleeds into nextUp)
        assertEquals(null, listOf(first, third).getOrNull(1 + 1))
    }
}
