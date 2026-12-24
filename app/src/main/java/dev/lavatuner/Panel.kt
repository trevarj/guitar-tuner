package dev.lavatuner

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable
fun Panel(s: Session, modifier: Modifier) {
    val close = { s.page = Page.Dial }
    Column(modifier.fillMaxWidth().glass(25.dp, true).padding(horizontal = 20.dp)) {
        Column(Modifier.fillMaxWidth().swipe(false, close).clickable(role = Role.Button, onClick = close)
            .padding(top = 8.dp, bottom = 7.dp)) {
            Grip()
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Tuning controls", Modifier.weight(1f), color = Ink, fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
                Label("⌄", color = Muted)
            }
        }
        HorizontalDivider(color = Line)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            val o = s.options
            val p = s.preset
            Label("Display")
            Segments(listOf("Simple", "Advanced"), if (o.advanced) 1 else 0) { s.configure(o.copy(advanced = it == 1)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Label("Directions only", small = true)
                Label("Exact pitch readings", small = true)
            }
            HorizontalDivider(color = Line)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { s.page = Page.Presets },
                verticalAlignment = Alignment.CenterVertically) {
                Label("Tuning preset", Modifier.weight(.42f))
                Text(if (p.chromatic) p.name else "${p.instrument.label} · ${p.name}",
                    Modifier.weight(.58f), color = Muted, fontSize = 15.sp, lineHeight = 19.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
                Label("  ⌄", color = Muted)
            }
            DetectedPresetAction(s, Modifier.fillMaxWidth())
            HorizontalDivider(color = Line)
            if (!p.chromatic) {
                Label("String selection")
                Segments(listOf("Auto", "Locked", "Guided"), when {
                    s.guide != null || s.preparing -> 2
                    s.locked != null || s.choosing -> 1
                    else -> 0
                }) { mode ->
                    when (mode) {
                        0 -> s.leavingGuide { s.auto() }
                        1 -> s.leavingGuide {
                            if (s.guide != null) s.auto()
                            s.preparing = false
                            if (s.locked == null) {
                                val detected = s.reading.index
                                if (detected != null) s.tap(detected) else s.choosing = true
                            }
                        }
                        2 -> if (s.guide == null) { s.choosing = false; s.preparing = true }
                    }
                }
                val guide = s.guide
                Label(when {
                    guide != null -> "${guide.index + 1}/${p.strings.size} · ${guide.tuned.countOneBits()} tuned · ${guide.skipped.countOneBits()} skipped"
                    s.preparing -> "Tune in physical order, string ${p.strings.size} to 1. Pluck anew for each step."
                    s.choosing -> "Choose a string to lock."
                    s.locked != null -> "Tap the locked string again to return to Auto."
                    s.capo == 0 -> "Detect tuning: pluck one open string at a time."
                    else -> "Auto detects the string you play. Tap to lock."
                }, small = true)
                Strings(s)
                if (s.preparing || guide != null) {
                    Toggle("Auto-advance", o.autoAdvance) { s.configure(o.copy(autoAdvance = it)) }
                    if (guide == null) Action("Start guide", Modifier.fillMaxWidth(), filled = true) { s.start() }
                    else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Action("Back", Modifier.weight(1f), guide.index > 0) { s.tap(guide.index - 1) }
                            Action("Skip", Modifier.weight(1f)) { s.advance(true) }
                            Action("Next", Modifier.weight(1f), s.nextReady, filled = true) { s.advance(false) }
                        }
                        Action("End guide", Modifier.fillMaxWidth()) { s.leavingGuide { s.auto() } }
                    }
                }
                p.warning?.let { Label(it, small = true, color = Color(0xffffd6a3)) }
                HorizontalDivider(color = Line)
                Stepper("Capo", "", s.capo, 0..minOf(12, 89 - p.strings.max())) { s.configure(o, it) }
                Label("Set the fret only after clamping the capo. Don’t tighten open strings to capo pitches.", small = true)
            } else Label("Auto · Nearest semitone in any octave", small = true)
            if (o.advanced) {
                Stepper("A4 reference pitch", " Hz", o.reference, 415..466) { s.configure(o.copy(reference = it)) }
                if (o.reference != 440) Action("Reset A4 to 440 Hz") { s.configure(o.copy(reference = 440)) }
            }
            Action("Settings", Modifier.fillMaxWidth()) { s.page = Page.Settings }
            Label(s.input.text, small = true)
        }
    }
}

@Composable
private fun Strings(s: Session) {
    val notes = s.preset.strings
    val n = notes.size
    val guide = s.guide
    val chosen = s.selection
    val tint = Tint.current
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val max = (maxWidth / (maxOf(52f, 44f * scale)).dp).toInt().coerceIn(1, 6)
        val rows = (n + max - 1) / max
        val columns = (n + rows - 1) / rows
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(rows) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(columns) { col ->
                        val i = row * columns + col
                        if (i >= n) Spacer(Modifier.weight(1f))
                        else {
                            val name = noteName(notes[i] + s.capo, s.names)
                            val active = chosen == i
                            val locked = s.locked == i
                            val detected = !active && chosen == null && s.reading.index == i
                            val verified = guide?.tuned(i) == true
                            val skipped = guide?.skipped(i) == true
                            val color = if (locked) DarkText else Ink
                            val border = when {
                                active || detected -> tint
                                verified -> Color(0xff81e2ad)
                                else -> Line
                            }
                            val state = when {
                                locked -> "Locked"
                                active -> "Current guide step"
                                detected -> "Detected"
                                verified -> "Tuned"
                                skipped -> "Skipped"
                                else -> ""
                            }
                            Column(Modifier.weight(1f).heightIn(min = 56.dp).clipChip(locked, tint, border, active || detected)
                                .semantics(mergeDescendants = true) {
                                    selected = active
                                    contentDescription = "String ${n-i}, $name, $state"
                                }.clickable(role = Role.Button) { s.tap(i) }.padding(vertical = 5.dp),
                                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Label(name, color = color)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (locked) LockGlyph()
                                    Label(when {
                                        verified -> "✓ ${n-i}"
                                        skipped -> "– ${n-i}"
                                        else -> "${n-i}"
                                    }, small = true, color = color)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.clipChip(locked: Boolean, tint: Color, edge: Color, selected: Boolean): Modifier =
    background(if (locked) tint else Color.Black.copy(.18f), Corner).border(if (selected) 2.dp else 1.dp, edge, Corner)

@Composable
private fun LockGlyph() {
    Canvas(Modifier.size(11.dp)) {
        val u = size.width / 11f
        drawArc(DarkText, 180f, 180f, false, androidx.compose.ui.geometry.Offset(2.5f*u, 1.5f*u),
            androidx.compose.ui.geometry.Size(6*u, 7*u), style = Stroke(1.4f*u))
        drawRoundRect(DarkText, androidx.compose.ui.geometry.Offset(u, 4.5f*u),
            androidx.compose.ui.geometry.Size(9*u, 6*u), androidx.compose.ui.geometry.CornerRadius(u))
    }
}
