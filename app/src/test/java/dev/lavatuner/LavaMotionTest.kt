package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class LavaMotionTest {
    private val quiet = Reading()
    private val lock = Reading(note = 40, measured = 82.4, offset = 0.0, cue = Cue.Verified, heardNote = 40)
    private val wide = lock.copy(offset = 38.0, cue = Cue.Down)
    private val near = lock.copy(offset = -10.0, cue = Cue.Up)
    private val held = lock.copy(offset = null, cue = Cue.Hold)

    @Test fun restAndClearAreOffPitchRed() {
        val wax = LavaMotion()
        assertEquals(0xf44255, wax.tint)
        repeat(90) { wax.step(quiet) }
        wax.step(wide, still = true)
        val red = wax.tint
        assertEquals(0xf44255, red)
        wax.step(lock, still = true)
        wax.step(wide.copy(cue = Cue.Mismatch), still = true)
        assertEquals(red, wax.tint)
        assertEquals(0f, wax.pull, 0f)
    }

    @Test fun clearedLiveMarkerAndNoisyRoomDoNotBreakGreenLock() {
        val tuner = Tuning()
        val wax = LavaMotion()
        for (i in 0..120) {
            tuner.feed(Frame(20L * i, Signal.Pitch, hz(40, 440), attack = i == 0, confidence = .99))
            wax.step(tuner.reading)
        }
        assertTrue(tuner.reading.verified)
        assertEquals(0x67cc8c, wax.tint)
        tuner.feed(Frame(2420, Signal.Quiet))
        assertEquals(Cue.Hold, tuner.reading.cue)
        assertNotNull(tuner.reading.heardNote)
        wax.step(tuner.reading)
        for (i in 0..120) {
            val signal = when (i % 3) { 0 -> Signal.Quiet; 1 -> Signal.Weak; else -> Signal.Mixed }
            tuner.feed(Frame(2700L + 20L * i, signal))
            assertNull(tuner.reading.marker)
            assertNull(tuner.reading.measured)
            wax.step(tuner.reading)
            assertEquals(0x67cc8c, wax.tint)
            assertEquals(1f, wax.pull, .001f)
        }
    }

    @Test fun shortDropoutsKeepAmberAndDoNotRearmSustain() {
        val wax = LavaMotion()
        repeat(100) { wax.step(near) }
        val amber = wax.tint
        val pull = wax.pull
        repeat(10) {
            repeat(10) { wax.step(held) }
            wax.step(near)
        }
        repeat(90) { wax.step(quiet) }
        assertEquals(0xefa045, amber)
        assertEquals(amber, wax.tint)
        assertEquals(pull, wax.pull, .001f)
        wax.step(near)
        assertTrue(wax.pull < pull && wax.pull > pull - .01f)
    }

    @Test fun rapidRetargetAndAnotherDropoutCannotRestartSlowRelease() {
        val wax = LavaMotion()
        repeat(120) { wax.step(lock) }
        repeat(40) { wax.step(quiet) }
        for (i in 0 until 66) {
            val previous = wax.pull
            val color = wax.tint
            wax.step(when {
                i in 12..30 -> held
                i % 2 == 0 -> wide
                else -> near
            })
            assertTrue(wax.pull < previous)
            assertTrue(previous - wax.pull < .025f)
            for (shift in 0..16 step 8) {
                assertTrue(abs(((color shr shift) and 255) - ((wax.tint shr shift) and 255)) <= 4)
            }
            if (i == 32) assertEquals(.5f, wax.pull, .01f)
        }
        assertEquals(0f, wax.pull, .001f)
        assertEquals(0xf44255, wax.tint)
        repeat(120) { wax.step(quiet) }
        assertEquals(.97f * 15 / 22, wax.pull, .001f)
        assertEquals(0xefa045, wax.tint)
    }

    @Test fun confirmationAcceleratesThePullAndFadesGreenDuringTheMerge() {
        val wax = LavaMotion()
        wax.step(lock)
        val firstStep = wax.pull
        assertTrue(firstStep in 0f..0.05f)
        assertNotEquals(0x67cc8c, wax.tint)
        repeat(5) { wax.step(lock) }
        val previous = wax.pull
        wax.step(lock)
        assertTrue(wax.pull - previous > firstStep)
        var greenWhileGathering = false
        repeat(90) {
            wax.step(lock)
            if (wax.pull < ISOLATED) {
                val greenChannel = wax.tint shr 8 and 255
                if (greenChannel > 160) greenWhileGathering = true
                assertNotEquals(0x67cc8c, wax.tint)
            }
        }
        assertTrue(greenWhileGathering)
        assertEquals(1f, wax.pull, .001f)
        assertEquals(0x67cc8c, wax.tint)
    }

    @Test fun confirmationTurnsAnOngoingReleaseAroundWithoutSnapping() {
        val wax = LavaMotion()
        wax.step(lock, still = true)
        repeat(30) { wax.step(quiet) }
        repeat(20) { wax.step(wide) }
        assertTrue(wax.releasing)
        val spread = wax.pull
        wax.step(lock)
        assertFalse(wax.releasing)
        assertTrue(abs(spread - wax.pull) < .025f)
        repeat(30) { wax.step(lock) }
        assertTrue(wax.pull > .94f)
    }

    @Test fun reducedMotionCancelsReleaseAndKeepsLastAcceptedState() {
        val wax = LavaMotion()
        wax.step(lock, still = true)
        repeat(30) { wax.step(quiet) }
        repeat(12) { wax.step(near) }
        assertTrue(wax.releasing)
        wax.step(quiet, still = true)
        assertFalse(wax.releasing)
        assertEquals(0xefa045, wax.tint)
        assertEquals(.97f * 15 / 22, wax.pull, .001f)
        wax.step(lock, still = true)
        assertEquals(0x67cc8c, wax.tint)
        assertEquals(1f, wax.pull, 0f)
    }

    @Test fun gatheringAndReleasingNeverRotateThePathToTheDialCenter() {
        val circle = WaxContour { u, v -> kotlin.math.hypot(u - .5f, v - .5f) <= 1f / 2.36f }
        for (size in listOf(DEFAULT_BLOB_SIZE, BLOB_SIZES.last)) {
            val scale = 1.072f * size / 100
            val wax = LavaMotion()
            val b = WaxParcel(.54f, .31f, .73f).apply { x = -.48f; y = .85f; spin = 31f }
            fun distance(): Float {
                b.place(circle, 2f, wax.pull, scale)
                val x = b.lobe.cx
                val y = b.lobe.cy
                assertEquals(0f, b.x*y - b.y*x, .000001f)
                assertTrue(x*b.x + y*b.y >= 0f)
                return kotlin.math.hypot(x, y)
            }
            val start = distance()
            var last = start
            repeat(90) {
                wax.step(lock)
                val next = distance()
                assertTrue(next <= last)
                last = next
            }
            assertEquals(0f, last, 0f)
            repeat(30) { wax.step(quiet) }
            repeat(66) {
                wax.step(wide)
                val next = distance()
                assertTrue(next >= last)
                last = next
            }
            assertEquals(start, last, .00001f)
        }
    }
}
