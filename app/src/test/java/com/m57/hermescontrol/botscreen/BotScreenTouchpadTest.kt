package com.m57.hermescontrol.botscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotScreenTouchpadTest {
    private class Recorder {
        val moves = mutableListOf<Pair<Float, Float>>()
        val clicks = mutableListOf<TouchpadButton>()
        val buttonEvents = mutableListOf<Pair<TouchpadButton, Boolean>>()
        val scrolls = mutableListOf<Pair<Int, Int>>()
        val dragStates = mutableListOf<Boolean>()

        val tracker =
            TouchpadGestureTracker(
                onMove = { dx, dy -> moves += dx to dy },
                onClick = { button -> clicks += button },
                onButtonChanged = { button, down -> buttonEvents += button to down },
                onScroll = { dx, dy -> scrolls += dx to dy },
                onDraggingChanged = { dragging -> dragStates += dragging },
            )
    }

    @Test
    fun acceleratedDeltaAppliesGainCurveAndClampsDt() {
        val (zeroDx, zeroDy) = TouchpadMath.acceleratedDelta(0f, 0f, 16L)
        assertEquals(0f, zeroDx, 0.0001f)
        assertEquals(0f, zeroDy, 0.0001f)

        val (slowDx, _) = TouchpadMath.acceleratedDelta(5f, 0f, 100L)
        assertEquals(5f * 1.25f, slowDx, 0.05f)

        val (fastDx, _) = TouchpadMath.acceleratedDelta(80f, 0f, 100L)
        assertEquals(80f * 3.8f, fastDx, 0.01f)
    }

    @Test
    fun consumeScrollStepsExtractsWholeStepsAndPreservesRemainder() {
        val (s1, r1) = TouchpadMath.consumeScrollSteps(25f, 18f)
        assertEquals(1, s1)
        assertEquals(7f, r1, 0.001f)

        val (s2, r2) = TouchpadMath.consumeScrollSteps(-37f, 18f)
        assertEquals(-2, s2)
        assertEquals(-1f, r2, 0.001f)

        val (s3, r3) = TouchpadMath.consumeScrollSteps(10f, 18f)
        assertEquals(0, s3)
        assertEquals(10f, r3, 0.001f)
    }

    @Test
    fun singleTapClicksLeftWithoutMoveAndLongPressDoesNotClick() {
        val rec = Recorder()
        rec.tracker.update(listOf(TouchPointer(1L, 50f, 50f)), 0L)
        rec.tracker.update(emptyList(), 90L)
        assertEquals(listOf(TouchpadButton.LEFT), rec.clicks)
        assertTrue(rec.moves.isEmpty())

        val longRec = Recorder()
        longRec.tracker.update(listOf(TouchPointer(1L, 50f, 50f)), 0L)
        longRec.tracker.update(emptyList(), 400L)
        assertTrue(longRec.clicks.isEmpty())
    }

    @Test
    fun oneFingerMoveIgnoresDeadzoneThenEmitsAcceleratedMoves() {
        val rec = Recorder()
        rec.tracker.update(listOf(TouchPointer(1L, 10f, 10f)), 0L)
        rec.tracker.update(listOf(TouchPointer(1L, 12f, 11f)), 16L)
        assertTrue(rec.moves.isEmpty())

        rec.tracker.update(listOf(TouchPointer(1L, 25f, 10f)), 32L)
        rec.tracker.update(listOf(TouchPointer(1L, 40f, 12f)), 48L)
        rec.tracker.update(emptyList(), 64L)
        assertEquals(2, rec.moves.size)
        assertTrue(rec.moves.all { it.first > 0f })
        assertTrue(rec.clicks.isEmpty())
    }

    @Test
    fun quickDoubleTapClicksTwiceAndDoubleTapHoldDragsUntilRelease() {
        val doubleTap = Recorder()
        doubleTap.tracker.update(listOf(TouchPointer(1L, 40f, 40f)), 0L)
        doubleTap.tracker.update(emptyList(), 50L)
        doubleTap.tracker.update(listOf(TouchPointer(2L, 42f, 41f)), 130L)
        doubleTap.tracker.update(emptyList(), 180L)
        assertEquals(listOf(TouchpadButton.LEFT, TouchpadButton.LEFT), doubleTap.clicks)
        assertTrue(doubleTap.buttonEvents.isEmpty())

        val drag = Recorder()
        drag.tracker.update(listOf(TouchPointer(1L, 40f, 40f)), 0L)
        drag.tracker.update(emptyList(), 50L)
        drag.tracker.update(listOf(TouchPointer(2L, 41f, 40f)), 130L)
        drag.tracker.update(listOf(TouchPointer(2L, 52f, 40f)), 150L)
        drag.tracker.update(listOf(TouchPointer(2L, 65f, 42f)), 170L)
        drag.tracker.update(emptyList(), 200L)

        assertEquals(listOf(TouchpadButton.LEFT), drag.clicks)
        assertEquals(
            listOf(TouchpadButton.LEFT to true, TouchpadButton.LEFT to false),
            drag.buttonEvents,
        )
        assertEquals(listOf(true, false), drag.dragStates)
        assertEquals(2, drag.moves.size)
    }

    @Test
    fun twoFingerStaggeredTapClicksRightAfterBothFingersLift() {
        val rec = Recorder()
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 40f)), 0L)
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 40f), TouchPointer(2L, 60f, 40f)), 15L)
        rec.tracker.update(listOf(TouchPointer(2L, 60f, 40f)), 90L)
        assertTrue(rec.clicks.isEmpty())

        rec.tracker.update(emptyList(), 110L)
        assertEquals(listOf(TouchpadButton.RIGHT), rec.clicks)
    }

    @Test
    fun twoFingerNaturalScrollAndSingleFingerLiftGuardWorkCorrectly() {
        val rec = Recorder()
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 80f), TouchPointer(2L, 60f, 80f)), 0L)
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 60f), TouchPointer(2L, 60f, 60f)), 20L)
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 80f), TouchPointer(2L, 60f, 80f)), 40L)
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 80f)), 60L)
        rec.tracker.update(listOf(TouchPointer(1L, 30f, 120f)), 80L)
        rec.tracker.update(emptyList(), 100L)

        assertEquals(listOf(0 to 1, 0 to -1), rec.scrolls)
        assertTrue(rec.moves.isEmpty())
        assertTrue(rec.clicks.isEmpty())
    }

    @Test
    fun cancelReleasesHeldDragButton() {
        val rec = Recorder()
        rec.tracker.update(listOf(TouchPointer(1L, 20f, 20f)), 0L)
        rec.tracker.update(emptyList(), 40L)
        rec.tracker.update(listOf(TouchPointer(2L, 20f, 20f)), 110L)
        rec.tracker.update(listOf(TouchPointer(2L, 35f, 20f)), 130L)
        assertEquals(listOf(TouchpadButton.LEFT to true), rec.buttonEvents)

        rec.tracker.cancel()
        assertEquals(
            listOf(TouchpadButton.LEFT to true, TouchpadButton.LEFT to false),
            rec.buttonEvents,
        )
        assertFalse(rec.dragStates.last())
    }
}
