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
}
