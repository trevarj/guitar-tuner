package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class PitchTest {
    private class InputFrames(private val rate: Int, private val bass: Boolean) {
        private val detector = PitchDetector(rate)
        private val pcm = ShortArray(rate / 50)
        private var hop = 0

        fun next(sample: (Double) -> Double): Frame {
            for (i in pcm.indices) {
                val seconds = (hop * pcm.size + i).toDouble() / rate
                pcm[i] = sample(seconds).roundToInt().toShort()
            }
            return detector.analyze(pcm, pcm.size, 20L * hop++, bass)
        }
    }

    @Test fun followsDecayingDropDAndLowBassWithoutRetriggering() {
        for (rate in listOf(44100, 48000)) for (note in listOf(38, 23)) {
            val input = InputFrames(rate, bass = note == 23)
            val target = hz(note, 440)
            var attacks = 0
            repeat(65) { hop ->
                // Peak of the fundamental falls from 140 PCM steps to ~4.
                val frame = input.next { t ->
                    val phase = 2 * PI * target * t
                    140 * exp(-2.7 * t) * (sin(phase) + .28 * sin(2 * phase) + .1 * sin(3 * phase))
                }
                if (frame.attack) attacks++
                if (hop >= 8) {
                    val message = "$target Hz at $rate, hop $hop: $frame"
                    assertEquals(message, Signal.Pitch, frame.signal)
                    assertTrue(message, frame.confidence >= .87)
                    assertEquals(message, 0.0, cents(frame.frequency, target), 8.0)
                }
            }
            assertEquals(1, attacks)
        }
    }

    @Test fun acquiresQuietPluckOverRoomNoiseAndMeasuresItsChangingPitch() {
        val input = InputFrames(48000, bass = false)
        val random = Random(31)
        repeat(30) {
            val frame = input.next { random.nextDouble(-32.0, 32.0) }
            assertNotEquals(Signal.Pitch, frame.signal)
        }
        // Entire pluck is below the old gate, with a slow bend from 110 to 115 Hz.
        var attacks = 0
        repeat(50) { hop ->
            val frame = input.next { t ->
                val u = t - .6
                48 * sin(2 * PI * (110 * u + 2.5 * u * u)) + random.nextDouble(-22.0, 22.0)
            }
            if (frame.attack) attacks++
            if (hop >= 5) {
                assertEquals(Signal.Pitch, frame.signal)
                assertEquals(110 + .1 * hop, frame.frequency, 1.0)
            }
        }
        assertEquals(1, attacks)
    }

    @Test fun recoversTheSameLowStringBelowTheOpeningFloorAfterDamping() {
        for (rate in listOf(44100, 48000)) {
            val input = InputFrames(rate, bass = true)
            val target = hz(37, 440)
            val random = Random(31)
            repeat(36) { hop ->
                val frame = input.next { t ->
                    val phase = 2 * PI * target * t
                    val amplitude = if (t < .4) 26.0 else 4.8
                    amplitude * (sin(phase) + .2 * sin(2 * phase)) + random.nextDouble(-1.2, 1.2)
                }
                if (hop in 9..19 || hop >= 26) {
                    assertEquals("$rate, hop $hop", Signal.Pitch, frame.signal)
                    assertEquals("$rate, hop $hop", 0.0, cents(frame.frequency, target), 6.0)
                }
                if (hop >= 20) assertFalse(frame.attack)
            }
        }
    }

    @Test fun ignoresABriefSubharmonicButFollowsASustainedOctaveChange() {
        val input = InputFrames(48000, bass = true)
        val target = hz(37, 440)
        repeat(64) { hop ->
            val frame = input.next { t ->
                val phase = 2 * PI * target * t
                when {
                    t >= .9 -> 100 * (sin(phase / 2) + .3 * sin(phase))
                    t >= .34 && t < .4 -> 100 * (sin(phase) + .3 * sin(phase / 2))
                    else -> 100 * sin(phase)
                }
            }
            if (hop > 0) assertFalse(frame.attack)
            if (hop in 8..44 && frame.signal == Signal.Pitch) {
                assertEquals("hop $hop", target, frame.frequency, 1.4)
            }
            if (hop in 30..44 || hop >= 58) {
                assertEquals("hop $hop", Signal.Pitch, frame.signal)
                assertEquals("hop $hop", if (hop >= 58) target / 2 else target, frame.frequency, .3)
            }
        }
    }

    @Test fun dropCSharpRejectsAnOctaveLowOnsetButDeepPresetsKeepTheirLowNotes() {
        val drop = library.first { it.id == "drop-cs" }
        val dropLow = hz(drop.strings.min(), 440)
        val guitar = InputFrames(48000, needsExtendedPitchRange(drop, 0, 440))
        repeat(15) {
            val frame = guitar.next { t -> 100 * sin(PI * dropLow * t) }
            assertNotEquals("hop $it", Signal.Pitch, frame.signal)
        }
        repeat(20) { hop ->
            val frame = guitar.next { t -> 100 * sin(2 * PI * dropLow * t) }
            if (hop >= 5) {
                assertEquals(Signal.Pitch, frame.signal)
                assertEquals(dropLow, frame.frequency, .3)
            }
        }

        val deep = library.first { it.id == "drop-a" }
        val low = hz(deep.strings.min(), 440)
        val extended = InputFrames(48000, needsExtendedPitchRange(deep, 0, 440))
        repeat(20) { hop ->
            val frame = extended.next { t -> 100 * sin(2 * PI * low * t) }
            if (hop >= 8) {
                assertEquals(Signal.Pitch, frame.signal)
                assertEquals(low, frame.frequency, .3)
            }
        }
    }

    @Test fun followsAnotherStringWithoutRequiringAnAttack() {
        val input = InputFrames(48000, bass = true)
        val low = hz(37, 440)
        val other = hz(44, 440)
        repeat(42) { hop ->
            val frame = input.next { t ->
                val cycles = low * min(t, .4) + other * max(0.0, t - .4)
                val phase = 2 * PI * cycles
                85 * (sin(phase) + .45 * sin(2 * phase))
            }
            if (hop > 0) assertFalse(frame.attack)
            if (hop in 8..19 || hop >= 29) {
                assertEquals("hop $hop", Signal.Pitch, frame.signal)
                assertEquals("hop $hop", if (hop >= 29) other else low, frame.frequency, .3)
            }
        }
    }

    @Test fun noiseCannotInheritALowStringLock() {
        val input = InputFrames(48000, bass = true)
        val target = hz(37, 440)
        val random = Random(31)
        repeat(18) { input.next { t -> 28 * sin(2 * PI * target * t) } }
        repeat(20) { hop ->
            val frame = input.next { random.nextDouble(-28.0, 28.0) }
            if (hop >= 1) assertNotEquals("hop $hop", Signal.Pitch, frame.signal)
        }
    }

    @Test fun silenceDropsLockAndRequiresANewOnset() {
        val input = InputFrames(48000, bass = true)
        repeat(15) {
            val frame = input.next { t -> 24 * sin(2 * PI * 110 * t) }
            if (it >= 7) assertEquals(Signal.Pitch, frame.signal)
        }
        repeat(4) { assertEquals(Signal.Quiet, input.next { 0.0 }.signal) }
        repeat(12) {
            val faint = input.next { t -> 4 * sin(2 * PI * 110 * t) }
            assertFalse(faint.attack)
            assertNotEquals(Signal.Pitch, faint.signal)
        }
        repeat(12) { hop ->
            val fresh = input.next { t -> 20 * sin(2 * PI * 82.4 * t) }
            assertEquals(hop == 0, fresh.attack)
            if (hop >= 7) {
                assertEquals(Signal.Pitch, fresh.signal)
                assertEquals(82.4, fresh.frequency, .2)
            }
        }
    }

    @Test fun tracksSlowTailNearMainsButReleasesWhenDecayStops() {
        val input = InputFrames(48000, bass = false)
        val target = hz(43, 449) // G2 near 100 Hz
        repeat(115) { hop ->
            val frame = input.next { t ->
                // Initial pluck, then a slow ring until 1.6 s, then steady hum.
                val amplitude = 36 * exp(-2 * min(t, .2) - .2 * (t - .2).coerceIn(0.0, 1.4))
                amplitude * sin(2 * PI * target * t)
            }
            if (hop in 5..79) {
                assertEquals("hop $hop", Signal.Pitch, frame.signal)
                assertEquals(target, frame.frequency, .25)
            }
            if (hop >= 108) assertNotEquals(Signal.Pitch, frame.signal)
        }
    }

    @Test fun rejectsMainsAndCompetingStringsAtLowLevels() {
        for (line in listOf(50, 60, 100, 120)) {
            val input = InputFrames(44100, bass = true)
            repeat(20) {
                val frame = input.next { t -> 24 * sin(2 * PI * line * t) }
                assertNotEquals("$line Hz: $frame", Signal.Pitch, frame.signal)
            }
        }
        val input = InputFrames(48000, bass = true)
        repeat(20) {
            val frame = input.next { t -> 20 * (sin(2 * PI * 82.407 * t) + sin(2 * PI * 110 * t)) }
            assertNotEquals(Signal.Pitch, frame.signal)
        }
    }
}
