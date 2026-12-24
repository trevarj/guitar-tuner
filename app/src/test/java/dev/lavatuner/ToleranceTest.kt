package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class ToleranceTest {
    private fun tune(offset: Int, options: Options = Options()): Reading {
        val tuning = Tuning(options = options)
        val pitch = hz(40, options.reference) * 2.0.pow(offset / 1200.0)
        for (ms in 0L..800 step 20) {
            tuning.feed(Frame(ms, Signal.Pitch, pitch, attack = ms == 0L, confidence = .98))
        }
        return tuning.reading
    }

    @Test fun defaultGreenRangeAllowsFiveCentsWithoutAcceptingSix() {
        for (offset in listOf(-5, 5)) assertTrue(tune(offset).verified)
        assertEquals(Cue.Up, tune(-6).cue)
        assertEquals(Cue.Down, tune(6).cue)
    }

    @Test fun explicitPrecisionSettingStillControlsConfirmation() {
        val precision = Options(tolerance = 2, advanced = true)
        assertTrue(tune(1, precision).verified)
        assertEquals(Cue.Down, tune(4, precision).cue)
    }
}
