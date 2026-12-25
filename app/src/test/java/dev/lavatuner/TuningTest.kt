package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class TuningTest {
    private fun analyze(hz: Double, bass: Boolean, rate: Int, extra: Double = 0.0): Frame {
        val detector = PitchDetector(rate)
        val samples = ShortArray(rate / 50)
        var result = Frame(0, Signal.Quiet)
        repeat(15) { hop ->
            for (i in samples.indices) {
                val t = (hop * samples.size + i) * 2 * PI / rate
                val x = sin(hz * t) + .57 * sin(2 * hz * t) + .2 * sin(3 * hz * t) + sin(extra * t)
                samples[i] = (x * 8000).roundToInt().toShort()
            }
            result = detector.analyze(samples, samples.size, 20L * hop, bass)
        }
        return result
    }

    @Test fun resolvesBassAndGuitar() {
        for (rate in listOf(44100, 48000)) for (note in listOf(23, 28, 40, 64)) {
            val target = hz(note, 440)
            val frame = analyze(target, note < 40, rate)
            assertEquals(Signal.Pitch, frame.signal)
            assertEquals(0.0, cents(frame.frequency, target), .5)
        }
        assertEquals(Signal.Mixed, analyze(82.407, false, 48000, 110.0).signal)
    }

    private fun Tuning.pitch(t: Long, note: Int = 40, offset: Int = 0, attack: Boolean = false) {
        feed(Frame(t, Signal.Pitch, hz(note, options.reference) * 2.0.pow(offset / 1200.0), attack, .98))
    }

    @Test fun restoresTheSamePluckAfterATransientWithoutArmingAnotherNote() {
        val t = Tuning(library.first { it.chromatic })
        for (ms in 0L..800 step 20) t.pitch(ms, note = 69, attack = ms == 0L)
        assertTrue(t.reading.verified)
        t.pitch(820, note = 50)
        assertEquals(Cue.Fresh, t.reading.cue)
        for (ms in 840L..1500 step 20) t.pitch(ms, note = 69)
        assertTrue(t.reading.verified)
        for (ms in 1520L..2300 step 20) t.pitch(ms, note = 71)
        assertEquals(Cue.Fresh, t.reading.cue)
        t.pitch(2320, note = 69)
        assertEquals(Cue.Fresh, t.reading.cue)
    }

    @Test fun aSoftOnsetCanVerifyInAutoButNotInGuidedMode() {
        val auto = Tuning()
        val guided = Tuning()
        guided.startGuide()
        for (ms in 0L..800 step 20) {
            auto.pitch(ms)
            guided.pitch(ms)
        }
        assertTrue(auto.reading.verified)
        assertEquals(Cue.Fresh, guided.reading.cue)
        assertFalse(guided.nextReady)
    }

    @Test fun quietAndWeakFramesKeepTheSameIdleCue() {
        val t = Tuning()
        for ((i, signal) in listOf(Signal.Quiet, Signal.Weak, Signal.Quiet, Signal.Weak).withIndex()) {
            t.feed(Frame(20L * i, signal))
            assertEquals(Cue.Quiet, t.reading.cue)
        }
    }

    @Test fun directionDwellAndClearing() {
        val t = Tuning()
        t.pitch(0, offset = -28, attack = true)
        assertEquals(Cue.Up, t.reading.cue)
        t.pitch(40, offset = 15)
        assertEquals(Cue.Down, t.reading.cue)
        for (ms in 80L..440 step 40) t.pitch(ms)
        assertFalse(t.reading.verified)
        for (ms in 480L..1000 step 40) t.pitch(ms)
        assertTrue(t.reading.verified)
        assertEquals(1, t.confirmations)
        t.feed(Frame(1040, Signal.Quiet))
        assertEquals(Cue.Hold, t.reading.cue)
        t.feed(Frame(1300, Signal.Quiet))
        assertNull(t.reading.measured)
        assertNull(t.reading.marker)
    }

    @Test fun theLastNoteAndDirectionStayThroughRingOutUntilARealNewString() {
        val t = Tuning(library.first { it.id == "drop-cs" })
        for (ms in 0L..180 step 20) t.pitch(ms, note = 37, offset = 32, attack = ms == 0L)
        val sharp = t.displayReading
        assertEquals(37, sharp.heardNote)
        assertEquals(Cue.Down, sharp.cue)
        for (ms in 200L..560 step 20) {
            t.feed(Frame(ms, if (ms < 300) Signal.Weak else Signal.Quiet))
            assertEquals(sharp, t.displayReading)
        }
        assertNull(t.reading.heardNote)
        t.pitch(580, note = 25, attack = true)
        assertEquals(sharp, t.displayReading)
        for (ms in 600L..640 step 20) {
            t.pitch(ms, note = 63, offset = -18)
            assertEquals(sharp, t.displayReading)
        }
        for (ms in 660L..900 step 20) t.pitch(ms, note = 63, offset = -18)
        assertEquals(63, t.displayReading.heardNote)
        assertEquals(63, t.displayReading.note)
        assertEquals(Cue.Up, t.displayReading.cue)
    }

    @Test fun greenDoesNotFlickerAtTheToleranceEdgeButLeavesForSustainedDrift() {
        val t = Tuning(library.first { it.id == "drop-cs" })
        for (ms in 0L..800 step 20) t.pitch(ms, note = 37, attack = ms == 0L)
        assertEquals(Cue.Verified, t.displayReading.cue)
        for (ms in 820L..1140 step 20) {
            t.pitch(ms, note = 37, offset = if (ms % 40 == 0L) 6 else -6)
            assertEquals(Cue.Verified, t.displayReading.cue)
        }
        t.feed(Frame(1160, Signal.Weak))
        assertEquals(Cue.Verified, t.displayReading.cue)
        for (ms in 1180L..1260 step 20) {
            t.pitch(ms, note = 37, offset = 14)
            assertEquals(Cue.Verified, t.displayReading.cue)
        }
        for (ms in 1280L..1620 step 20) t.pitch(ms, note = 37, offset = 14)
        assertEquals(Cue.Down, t.displayReading.cue)
        for (ms in 1640L..2220 step 20) t.pitch(ms, note = 37, offset = 6)
        assertEquals(Cue.Down, t.displayReading.cue)
        for (ms in 2240L..2760 step 20) t.pitch(ms, note = 37)
        assertEquals(Cue.Verified, t.displayReading.cue)
    }

    @Test fun explicitlyRetargetingKeepsTheNoteButNotAnOldDirectionsLabel() {
        val t = Tuning(library.first { it.id == "drop-cs" })
        for (ms in 0L..200 step 20) t.pitch(ms, note = 37, offset = 25, attack = ms == 0L)
        val result = t.displayReading
        assertEquals(Cue.Down, result.cue)
        t.clear(keepFeedback = true)
        assertEquals(result, t.displayReading)
        t.tap(1)
        assertEquals(37, t.displayReading.heardNote)
        assertEquals(44, t.displayReading.note)
        assertEquals(Cue.Quiet, t.displayReading.cue)
    }

    @Test fun shortWeakGapPausesRatherThanResetsOrCreditsDwell() {
        for (guided in listOf(false, true)) {
            val t = Tuning(library.first { it.id == "drop-cs" })
            if (guided) t.startGuide()
            val required = if (guided) 600L else 400L
            for (ms in 0L..required - 40 step 20) t.pitch(ms, note = 37, attack = ms == 0L)
            t.feed(Frame(required - 20, Signal.Weak))
            t.feed(Frame(required, Signal.Weak))
            assertEquals(Cue.Hold, t.reading.cue)
            t.pitch(required + 20, note = 37)
            t.pitch(required + 40, note = 37)
            assertEquals(Cue.Settling, t.reading.cue)
            assertEquals(0, t.confirmations)
            t.pitch(required + 60, note = 37)
            assertEquals(Cue.Verified, t.reading.cue)
            assertEquals(1, t.confirmations)
            assertEquals(guided, t.nextReady)
        }
    }

    @Test fun silenceOrAnExtendedWeakGapResetsDwell() {
        for (gap in listOf(Signal.Quiet, Signal.Weak, Signal.Mixed)) {
            val t = Tuning(library.first { it.id == "drop-cs" })
            for (ms in 0L..380 step 20) t.pitch(ms, note = 37, attack = ms == 0L)
            val resume = if (gap == Signal.Weak) 480L else 420L
            for (ms in 400L until resume step 20) t.feed(Frame(ms, gap))
            for (ms in resume..resume + 380 step 20) t.pitch(ms, note = 37)
            assertEquals(Cue.Settling, t.reading.cue)
            assertEquals(0, t.confirmations)
            t.pitch(resume + 400, note = 37)
            assertEquals(Cue.Verified, t.reading.cue)
        }
    }

    @Test fun lowDropCSharpMustActuallySettleIntoTolerance() {
        val t = Tuning(library.first { it.id == "drop-cs" })
        val target = hz(37, t.options.reference)
        val sharp = target * 2.0.pow(32 / 1200.0)
        val settling = target * 2.0.pow(16 / 1200.0)
        val rate = 48000
        val detector = PitchDetector(rate)
        val pcm = ShortArray(rate / 50)
        repeat(65) { hop ->
            for (i in pcm.indices) {
                val s = (hop * pcm.size + i).toDouble() / rate
                val phase = 2 * PI * (sharp * min(s, .24) + settling * (s - .24).coerceIn(0.0, .24) +
                    target * max(0.0, s - .48))
                pcm[i] = (130 * exp(-1.3 * s) * (sin(phase) + .55 * sin(2 * phase) +
                    .22 * sin(3 * phase))).roundToInt().toShort()
            }
            t.feed(detector.analyze(pcm, pcm.size, 20L * hop, bass = true))
            if (hop == 10 || hop == 22) {
                assertEquals(Cue.Down, t.reading.cue)
                assertEquals(if (hop == 10) 32.0 else 16.0, t.reading.offset!!, 2.0)
            }
            if (hop < 43) assertFalse(t.reading.verified)
        }
        assertEquals(Cue.Verified, t.reading.cue)
        assertEquals(0.0, t.reading.offset!!, 2.0)
    }

    @Test fun lockedOctaveAndMismatchCannotVerify() {
        val t = Tuning()
        t.tap(0)
        for (ms in 0L..800 step 40) t.pitch(ms, 52, attack = ms == 0L)
        assertEquals(Cue.Check, t.reading.cue)
        assertEquals(40, t.reading.note)
        assertEquals(1200.0, t.reading.offset!!, .001)
        t.pitch(840, 45)
        assertEquals(Cue.Mismatch, t.reading.cue)
        assertEquals(0, t.confirmations)
    }

    @Test fun customOrderCapoAndCalibration() {
        val custom = Preset("u", Instrument.Ukulele, "Custom", "Double", listOf(67, 60, 60, 69), "")
        val t = Tuning(custom)
        t.configure(Options(reference = 432), 3)
        t.tap(0)
        for (ms in 0L..640 step 40) t.pitch(ms, 70, attack = ms == 0L)
        assertTrue(t.reading.verified)
        assertEquals(70, t.reading.note)
        t.configure(t.options.copy(advanced = true))
        assertTrue(t.reading.verified)
        t.configure(t.options.copy(reference = 440))
        assertFalse(t.reading.verified)
        assertEquals(0, t.locked)
        t.select(library.first())
        assertEquals(0, t.capo)
        assertEquals(listOf(67, 60, 60, 69), custom.strings)
    }

    @Test fun heldDuplicateRequiresAnotherPluckAndSkippedOnlyCanFinish() {
        val t = Tuning(Preset("g", Instrument.Guitar, "Custom", "Pairs", listOf(40, 40, 52, 52), ""))
        t.startGuide()
        for (ms in 0L..2040 step 40) t.pitch(ms, attack = ms == 0L)
        assertEquals(1, t.guide!!.index)
        assertFalse(t.nextReady)
        t.feed(Frame(2080, Signal.Quiet))
        for (ms in 2120L..2920 step 40) t.pitch(ms)
        assertFalse(t.nextReady)
        for (ms in 2960L..3600 step 40) t.pitch(ms, attack = ms == 2960L)
        assertTrue(t.nextReady)
        t.advance(false)
        t.advance(true)
        t.advance(true)
        assertTrue(t.guide!!.complete)
        assertEquals(2, t.guide!!.skipped.countOneBits())
        t.startGuide(true)
        assertEquals(2, t.guide!!.index)
        assertEquals(2, t.guide!!.tuned.countOneBits())
    }
}
