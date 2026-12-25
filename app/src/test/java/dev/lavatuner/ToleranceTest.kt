package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class ToleranceTest {
    private fun tune(offset: Int, options: Options = Options(), preset: Preset = library.first()): Reading {
        val tuning = Tuning(preset, options)
        val pitch = hz(preset.strings.first(), options.reference) * 2.0.pow(offset / 1200.0)
        for (ms in 0L..800 step 20) {
            tuning.feed(Frame(ms, Signal.Pitch, pitch, attack = ms == 0L, confidence = .98))
        }
        return tuning.reading
    }

    @Test fun defaultGreenRangeAllowsFiveCentsWithoutAcceptingSix() {
        for (preset in listOf(library.first(), library.first { it.id == "drop-cs" })) {
            for (offset in listOf(-5, 5)) assertTrue(tune(offset, preset = preset).verified)
            assertEquals(Cue.Up, tune(-6, preset = preset).cue)
            assertEquals(Cue.Down, tune(6, preset = preset).cue)
        }
    }

    @Test fun explicitPrecisionSettingStillControlsConfirmation() {
        val precision = Options(tolerance = 2, advanced = true)
        assertTrue(tune(1, precision).verified)
        assertEquals(Cue.Down, tune(4, precision).cue)
    }
}
