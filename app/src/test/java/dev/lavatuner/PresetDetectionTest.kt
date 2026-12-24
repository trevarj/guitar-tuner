package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class PresetDetectionTest {
    private val standard = library.first()
    private val dropD = library.first { it.id == "drop-d" }
    private val dropDNotes = listOf(38, 45, 50, 64)

    private fun pitch(time: Long, note: Int, offset: Int = 0, confidence: Double = .98, reference: Int = 440) =
        Frame(time, Signal.Pitch, hz(note, reference) * 2.0.pow(offset / 1200.0), confidence = confidence)

    private fun pluck(time: Long, note: Int, send: (Frame) -> Unit, offset: Int = 0, reference: Int = 440) {
        send(Frame(time, Signal.Weak, attack = true))
        for (dt in 40L..100 step 20) send(pitch(time + dt, note, offset = offset, reference = reference))
    }

    private fun Tuning.play(notes: List<Int>, since: Long = 1_000) {
        notes.forEachIndexed { i, note -> pluck(since + 500L * i, note, this::observePreset, reference = options.reference) }
    }

    @Test fun clearDropDIsSuggestedWithoutSelectingItRegardlessOfOrder() {
        for (notes in listOf(dropDNotes, dropDNotes.reversed(), listOf(45, 64, 38, 50))) {
            val t = Tuning()
            t.play(notes)
            assertEquals(dropD, t.presetDetection.suggestion)
            assertEquals(standard, t.preset)
        }
        val current = Tuning(dropD)
        current.play(dropDNotes)
        assertNull(current.presetDetection.suggestion)
    }

    @Test fun neitherLowDByItselfNorAmbiguousOrSharedSetsSuggestAnything() {
        val t = Tuning()
        t.play(listOf(38, 38, 38, 38))
        assertNull(t.presetDetection.suggestion)
        t.play(listOf(45, 50, 55), since = 3_000)
        assertNull(t.presetDetection.suggestion)

        val shared = Tuning()
        shared.play(listOf(45, 50, 55, 59, 64))
        assertNull(shared.presetDetection.suggestion)
    }

    @Test fun customCandidatesAreFilteredByInstrumentAndStringCountButEquivalentProfilesAreAmbiguous() {
        val t = Tuning()
        val copy = dropD.copy(id = "custom", name = "Custom tuning", family = "Custom")
        t.presetDetection.customs = listOf(
            copy.copy(id = "bass-copy", instrument = Instrument.Bass),
            copy.copy(id = "seven-copy", strings = copy.strings + 69),
        )
        t.play(dropDNotes)
        assertEquals(dropD, t.presetDetection.suggestion)

        t.presetDetection.customs = listOf(copy.copy(strings = copy.strings.reversed()))
        t.play(dropDNotes, since = 4_000)
        assertNull(t.presetDetection.suggestion)

        val unique = copy.copy(strings = listOf(38, 45, 50, 55, 59, 65))
        t.presetDetection.customs = listOf(unique)
        t.play(listOf(38, 45, 50, 65), since = 7_000)
        assertEquals(unique, t.presetDetection.suggestion)
    }

    @Test fun requiresARecentAttackAndContinuousStableConfidentPitchNearTheNote() {
        val t = Tuning()
        t.play(dropDNotes.take(3))
        for (time in 2_120L..2_240 step 20) t.observePreset(pitch(time, 64))
        assertNull(t.presetDetection.suggestion)

        t.observePreset(pitch(3_000, 64).copy(attack = true))
        repeat(5) { t.observePreset(pitch(3_020, 64)) }
        t.observePreset(pitch(3_140, 64))
        t.observePreset(Frame(3_160, Signal.Mixed))
        t.observePreset(pitch(3_180, 64))
        assertNull(t.presetDetection.suggestion)

        t.observePreset(Frame(3_500, Signal.Weak, attack = true))
        for (time in 3_540L..3_620 step 20) t.observePreset(pitch(time, 64, confidence = .88))
        assertNull(t.presetDetection.suggestion)

        pluck(4_000, 64, t::observePreset, offset = 45)
        assertNull(t.presetDetection.suggestion)
        for (i in 0..5) {
            val offset = if (i % 2 == 0) 24 else -24
            t.observePreset(pitch(4_500 + i * 20L, 64, offset).copy(attack = i == 0))
        }
        assertNull(t.presetDetection.suggestion)

        pluck(5_000, 64, t::observePreset, offset = -32)
        assertEquals(dropD, t.presetDetection.suggestion)
    }

    @Test fun pitchClassesInTheWrongOctaveDoNotCount() {
        val t = Tuning()
        t.play(listOf(50, 45, 62, 64))
        assertNull(t.presetDetection.suggestion)
    }

    @Test fun repeatedNotesDoNotExtendEvidenceAndAResetRequiresNewPlucks() {
        val t = Tuning()
        t.play(dropDNotes)
        assertEquals(dropD, t.presetDetection.suggestion)
        t.play(listOf(38), since = 14_000)
        t.observePreset(Frame(16_101, Signal.Quiet))
        assertNull(t.presetDetection.suggestion)

        t.play(dropDNotes, since = 20_000)
        assertEquals(dropD, t.presetDetection.suggestion)
        t.clear()
        t.play(dropDNotes.drop(1), since = 23_000)
        assertNull(t.presetDetection.suggestion)
    }

    @Test fun lockedGuidedCapoAndChromaticDoNotObservePresetEvidence() {
        val t = Tuning()
        t.play(dropDNotes)
        t.tap(0)
        assertNull(t.presetDetection.suggestion)
        t.play(dropDNotes, since = 4_000)
        assertNull(t.presetDetection.suggestion)
        t.startGuide()
        t.play(dropDNotes, since = 7_000)
        assertNull(t.presetDetection.suggestion)
        t.auto()
        t.configure(t.options, capo = 2)
        t.play(dropDNotes, since = 10_000)
        assertNull(t.presetDetection.suggestion)
        t.configure(t.options, capo = 0)
        t.play(dropDNotes.drop(1), since = 13_000)
        assertNull(t.presetDetection.suggestion)
        t.play(listOf(38), since = 15_000)
        assertEquals(dropD, t.presetDetection.suggestion)
        t.select(library.last())
        t.play(dropDNotes, since = 16_000)
        assertNull(t.presetDetection.suggestion)
    }

    @Test fun changingReferenceClearsOldEvidenceAndMatchesAtTheNewReference() {
        val t = Tuning()
        t.play(dropDNotes.take(3))
        t.configure(t.options.copy(reference = 415))
        t.play(listOf(64), since = 4_000)
        assertNull(t.presetDetection.suggestion)
        t.play(dropDNotes.take(3), since = 4_500)
        assertEquals(dropD, t.presetDetection.suggestion)
    }

    @Test fun lockedMismatchRetainsSeparateHeardAndTargetNotesUntilTheReadingClears() {
        val t = Tuning()
        t.tap(0)
        t.feed(pitch(1_000, 45).copy(attack = true))
        assertEquals(Cue.Mismatch, t.reading.cue)
        assertEquals(40, t.reading.note)
        assertEquals(45, t.reading.heardNote)
        assertNull(t.reading.marker)

        t.feed(Frame(1_020, Signal.Quiet))
        assertEquals(Cue.Hold, t.reading.cue)
        assertEquals(45, t.reading.heardNote)
        t.feed(Frame(1_240, Signal.Quiet))
        assertEquals(40, t.reading.note)
        assertNull(t.reading.heardNote)
    }
}
