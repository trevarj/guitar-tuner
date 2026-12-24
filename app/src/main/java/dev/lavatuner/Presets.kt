package dev.lavatuner

import kotlin.math.*

enum class Instrument(val label: String) {
    Guitar("Guitar"), Bass("Bass"), Ukulele("Ukulele"), Chromatic("Chromatic")
}

val tones = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "G♯", "A", "B♭", "B")
private val flats = listOf("C", "D♭", "D", "E♭", "E", "F", "G♭", "G", "A♭", "A", "B♭", "B")
private val sharps = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
fun hz(note: Int, reference: Int) = reference * 2.0.pow((note - 69) / 12.0)
fun cents(frequency: Double, target: Double) = 1200 * log2(frequency / target)
fun nearest(frequency: Double, reference: Int) = (69 + 12 * log2(frequency / reference)).roundToInt()
fun noteName(note: Int, names: List<String> = tones): String = names[note % 12] + "₀₁₂₃₄₅₆₇₈₉"[note / 12 - 1]

data class Preset(
    val id: String, val instrument: Instrument, val family: String, val name: String,
    val strings: List<Int>, val example: String, val aliases: String = "",
    val names: List<String> = tones,
) {
    val custom get() = family == "Custom"
    val chromatic get() = instrument == Instrument.Chromatic
    val warning get() = when {
        id == "open-e" || id == "open-a" -> "Some strings go above Standard. Check string tension and setup first."
        instrument == Instrument.Guitar && strings.any { it <= 36 } -> "Low tuning: check string gauge, scale length and setup first."
        custom -> "Check that your instrument and strings support this tuning."
        else -> null
    }
    fun sequence(capo: Int = 0) = strings.joinToString("  ") { noteName(it + capo, names) }
    fun matches(query: String): Boolean {
        val text = "${instrument.label} $family $name $aliases $example ${sequence()}".normalize()
        return query.normalize().split(' ').all { it in text }
    }
}

private fun String.normalize() = lowercase().replace('♭', 'b').replace('♯', '#').replace('-', ' ')

// Physical order, from the highest string number to string 1. Never sort these pitches.
val library = buildList {
    var instrument = Instrument.Guitar
    var family = "Standard & lowered"
    fun addPreset(id: String, name: String, notes: String, example: String, aliases: String = "") {
        val names = when {
            'b' in notes -> flats
            '#' in notes -> sharps
            else -> tones
        }
        val strings = notes.split(' ').map { token ->
            val pitch = names.indexOf(token.dropLast(1).replace('#', '♯').replace('b', '♭'))
            require(pitch >= 0)
            12 * (1 + token.last().digitToInt()) + pitch
        }
        add(Preset(id, instrument, family, name, strings, example, aliases, names))
    }
    addPreset("standard", "Standard", "E2 A2 D3 G3 B3 E4", "General / rock", "EADGBE E standard 6 string")
    addPreset("eb", "E♭ Standard", "Eb2 Ab2 Db3 Gb3 Bb3 Eb4", "Blues rock / grunge", "half step down D# E flat")
    addPreset("d", "D Standard", "D2 G2 C3 F3 A3 D4", "Doom / hard rock", "whole step down")
    addPreset("c", "C Standard", "C2 F2 Bb2 Eb3 G3 C4", "Stoner metal")
    addPreset("b", "B Standard", "B1 E2 A2 D3 F#3 B3", "Baritone / metal")
    family = "Drop"
    addPreset("drop-d", "Drop D", "D2 A2 D3 G3 B3 E4", "Alt-rock / fingerstyle", "DADGBE")
    addPreset("drop-cs", "Drop C♯", "C#2 G#2 C#3 F#3 A#3 D#4", "Hard rock", "Db C sharp D flat")
    addPreset("drop-c", "Drop C", "C2 G2 C3 F3 A3 D4", "Metalcore", "CGCFAD")
    addPreset("drop-b", "Drop B", "B1 F#2 B2 E3 G#3 C#4", "Heavy rock / metal")
    addPreset("drop-a", "Drop A (6)", "A1 E2 A2 D3 F#3 B3", "Baritone metal", "6 string")
    family = "Open"
    addPreset("open-g", "Open G", "D2 G2 D3 G3 B3 D4", "Slide blues / roots rock", "DGDGBD")
    addPreset("open-d", "Open D", "D2 A2 D3 F#3 A3 D4", "Slide / folk", "Vestapol")
    addPreset("open-e", "Open E", "E2 B2 E3 G#3 B3 E4", "Electric slide")
    addPreset("open-c", "Open C", "C2 G2 C3 G3 C4 E4", "Acoustic fingerstyle", "CGCGCE")
    addPreset("open-dm", "Open D Minor", "D2 A2 D3 F3 A3 D4", "Minor-key slide / folk", "Dm crossnote")
    addPreset("open-a", "Open A", "E2 A2 E3 A3 C#4 E4", "Slide blues")
    family = "Modal & unusual"
    addPreset("dadgad", "DADGAD", "D2 A2 D3 G3 A3 D4", "Celtic / modal fingerstyle", "D suspended sus4")
    addPreset("double-d", "Double Drop D", "D2 A2 D3 G3 B3 D4", "Folk rock / fingerstyle", "DADGBD")
    addPreset("orkney", "Orkney", "C2 G2 D3 G3 C4 D4", "Celtic / fingerstyle", "CGDGCD")
    addPreset("facgce", "FACGCE", "F2 A2 C3 G3 C4 E4", "Midwest emo / math rock")
    addPreset("fourths", "All Fourths", "E2 A2 D3 G3 C4 F4", "Jazz / interval shapes", "P4")
    family = "7-string"
    addPreset("b7", "B Standard (7)", "B1 E2 A2 D3 G3 B3 E4", "Progressive metal")
    addPreset("a7", "Drop A (7)", "A1 E2 A2 D3 G3 B3 E4", "Djent / metalcore")
    family = "8-string"
    addPreset("fs8", "F♯ Standard (8)", "F#1 B1 E2 A2 D3 G3 B3 E4", "Extended-range prog", "Gb F sharp")
    addPreset("e8", "Drop E (8)", "E1 B1 E2 A2 D3 G3 B3 E4", "Extended-range metal")
    instrument = Instrument.Bass
    family = "4-string"
    addPreset("bass", "Standard", "E1 A1 D2 G2", "Rock / funk", "EADG")
    addPreset("bass-d", "Drop D", "D1 A1 D2 G2", "Alternative / heavy rock")
    family = "5-string"
    addPreset("bass5", "Standard", "B0 E1 A1 D2 G2", "Gospel / metal", "low B")
    family = "6-string"
    addPreset("bass6", "Standard", "B0 E1 A1 D2 G2 C3", "Fusion / extended range")
    instrument = Instrument.Ukulele
    family = "Soprano / concert / tenor"
    addPreset("high-g", "High G", "G4 C4 E4 A4", "Traditional / re-entrant", "GCEA standard uke")
    addPreset("low-g", "Low G", "G3 C4 E4 A4", "Fingerstyle / linear", "GCEA uke")
    family = "Baritone"
    addPreset("baritone", "Baritone", "D3 G3 B3 E4", "Chord melody / accompaniment", "DGBE uke")
    add(Preset("chromatic", Instrument.Chromatic, "All notes", "Chromatic", emptyList(), "Nearest semitone · any instrument"))
}
