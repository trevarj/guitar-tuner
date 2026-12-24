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
