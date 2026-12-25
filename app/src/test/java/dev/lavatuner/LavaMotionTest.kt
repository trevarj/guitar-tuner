package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class LavaMotionTest {
    private val quiet = Reading()
    private val lock = Reading(note = 40, measured = 82.4, offset = 0.0, cue = Cue.Verified, heardNote = 40)
    private val wide = lock.copy(offset = 90.0, cue = Cue.Down)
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

    @Test fun clearedLiveMarkerKeepsTheLastResultWhileTheWaxDissipates() {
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
        for (i in 0..240) {
            val signal = when (i % 3) { 0 -> Signal.Quiet; 1 -> Signal.Weak; else -> Signal.Mixed }
            tuner.feed(Frame(2700L + 20L * i, signal))
            assertNull(tuner.reading.marker)
            assertNull(tuner.reading.measured)
            wax.step(tuner.reading)
            assertEquals(40, tuner.displayReading.heardNote)
            assertEquals(Cue.Verified, tuner.displayReading.cue)
            if (i < 12) assertEquals(0x67cc8c, wax.tint)
            if (i == 44) assertTrue(wax.pull in .35f..0.85f)
        }
        assertEquals(0f, wax.pull, .002f)
        assertEquals(0xf44255, wax.tint)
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
        repeat(13) { wax.step(quiet) }
        assertEquals(0xefa045, amber)
        assertEquals(amber, wax.tint)
        assertEquals(pull, wax.pull, .001f)
        wax.step(near)
        assertEquals(pull, wax.pull, .001f)
    }

    @Test fun theObservedSharpDropCSharpWarmsAndConvergesAsItApproaches() {
        val wax = LavaMotion()
        val sharp = Reading(note = 37, measured = 70.59, offset = 32.0, cue = Cue.Down, heardNote = 37)
        wax.step(sharp, still = true)
        val farPull = wax.pull
        val farWarmth = (wax.tint shr 8) and 255
        assertTrue(farPull in .25f..0.70f)
        assertTrue(farWarmth > 95)
        wax.step(sharp.copy(measured = 69.94, offset = 16.0), still = true)
        assertTrue(wax.pull > farPull)
        assertTrue(((wax.tint shr 8) and 255) > farWarmth)
        val nearPull = wax.pull
        wax.step(sharp.copy(measured = 69.30, offset = 0.0, cue = Cue.Fresh), still = true)
        assertTrue(wax.pull > nearPull && wax.pull < ISOLATED)
        assertNotEquals(0x67cc8c, wax.tint)
    }

    @Test fun aRepluckedStringFollowsTheNewOffsetWithoutResettingTheTank() {
        val wax = LavaMotion()
        wax.step(near, still = true)
        repeat(40) { wax.step(quiet) }
        val spread = wax.pull
        val sharp = near.copy(offset = 32.0, cue = Cue.Down)
        wax.step(sharp)
        assertTrue(abs(wax.pull - spread) < .02f)
        repeat(90) { wax.step(sharp) }
        val expected = LavaMotion().apply { step(sharp, still = true) }
        assertEquals(expected.pull, wax.pull, .001f)
        assertEquals(expected.tint, wax.tint)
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
        repeat(45) { wax.step(quiet) }
        val spread = wax.pull
        wax.step(lock)
        assertTrue(abs(spread - wax.pull) < .025f)
        repeat(30) { wax.step(lock) }
        assertTrue(wax.pull > .94f)
    }

    @Test fun reducedMotionShowsTheIdlePoseWhenTheSignalClears() {
        val wax = LavaMotion()
        wax.step(lock, still = true)
        assertEquals(0x67cc8c, wax.tint)
        assertEquals(1f, wax.pull, 0f)
        wax.step(held, still = true)
        assertEquals(0x67cc8c, wax.tint)
        wax.step(quiet, still = true)
        assertEquals(0xf44255, wax.tint)
        assertEquals(0f, wax.pull, 0f)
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
            repeat(240) {
                wax.step(quiet)
                val next = distance()
                assertTrue(next >= last)
                last = next
            }
            assertEquals(start, last, .001f)
        }
    }
}
