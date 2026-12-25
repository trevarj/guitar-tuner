package dev.lavatuner

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.*

private val rail = Color(0x99f5eff0)
private val outline = Color(0xf10d080e)
private val noteInk = Color(0xfff6f4f1)
private val SILENT_CUES = setOf(Cue.Quiet, Cue.Mixed, Cue.Hold)

@Composable
fun Compass(session: Session, modifier: Modifier) {
    val lava = LocalLava.current
    val read = session.displayReading
    val names = session.names
    val heard = read.heardNote
    val target = read.note ?: session.preset.strings.firstOrNull()?.plus(session.capo)
    val reference = target ?: 60
    val label = buildString {
        val stale = session.reading.cue in SILENT_CUES
        append(heard?.let { (if (stale) "Last heard " else "Heard ") + noteName(it, names) } ?: "Waiting for pitch")
        target?.let { append(". Target ").append(noteName(it, names)) }
    }
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.28f)
    val type = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    } }
    val solid = remember { Typeface.create("sans-serif", Typeface.BOLD) }
    val medium = remember { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    val glyphs = remember { Rect() }
    val feedback = when (read.cue) {
        Cue.Up -> "Tune up"
        Cue.Down -> "Tune down"
        Cue.Verified -> "In tune"
        Cue.Settling -> "Hold steady"
        else -> null
    }
    Canvas(modifier.semantics {
        contentDescription = label
        if (feedback != null) {
            stateDescription = feedback
            liveRegion = LiveRegionMode.Polite
        }
    }.onGloballyPositioned {
        val half = Offset(it.size.width * .5f, it.size.height * .5f)
        lava.center = it.positionInRoot() + half
        lava.radius = min(half.x, half.y) * 129 / 172
    }) {
        val unit = min(size.width, size.height) / 344f
        val radius = 129 * unit
        fun polar(degrees: Float, distance: Float): Offset {
            val radians = degrees * (PI / 180).toFloat()
            return center + Offset(sin(radians), -cos(radians)) * distance
        }
        fun arc(start: Float, sweep: Float, color: Color, width: Float) {
            drawArc(color, start - 90, sweep, false, center - Offset(radius, radius),
                androidx.compose.ui.geometry.Size(radius * 2, radius * 2), style = Stroke(width * unit))
        }
        arc(-150f, 300f, outline, 3.8f)
        arc(-150f, 300f, rail, 1.35f)
        for (i in -30..30) if (i % 6 != 0) {
            val major = i % 3 == 0
            drawLine(if (major) Color(0x86faebef) else Color(0x54faebef), polar(5f*i, radius-2*unit),
                polar(5f*i, radius - (if (major) 8 else 5)*unit), 1.15f*unit)
        }
        val canvas = drawContext.canvas.nativeCanvas
        type.clearShadowLayer()
        for (i in 0..11) {
            val angle = 30f*i
            val top = i == 0 && target != null
            val pos = polar(angle, radius + (if (top) 31 else 26)*unit)
            val text = if (i == 0 && target != null) noteName(target, names) else names[(reference + i) % 12]
            type.typeface = if (top) solid else medium
            type.textSize = unit * (if (top) 25 else 16) * fontScale
            val centered = pos.y - .5f*(type.ascent() + type.descent())
            val baseline = if (top) {
                type.getTextBounds(text, 0, text.length, glyphs)
                max(centered, 2*unit - glyphs.top)
            } else centered
            if (i == 6) drawCircle(rail, 1.6f*unit, polar(angle, radius))
            else {
                val a = polar(angle, radius - if (top) 0f else 9*unit)
                val b = if (top) {
                    val y = max(a.y - 8*unit, baseline + glyphs.bottom + 5.5f*unit)
                    Offset(a.x, min(y, a.y))
                } else polar(angle, radius + 7*unit)
                drawLine(outline, a, b, (if (top) 5.3f else 4f)*unit)
                drawLine(if (top) noteInk else Color(0xbef9f2f5), a, b, (if (top) 2.7f else 1.6f)*unit)
            }
            type.style = Paint.Style.STROKE
            type.strokeWidth = 2.2f*unit
            type.color = outline.toArgb()
            canvas.drawText(text, pos.x, baseline, type)
            type.style = Paint.Style.FILL
            type.color = noteInk.toArgb()
            canvas.drawText(text, pos.x, baseline, type)
        }
        read.marker?.let {
            val angle = if (read.verified) 0f else .3f * it.toFloat()
            val accent = read.accent
            arc(min(0f, angle), abs(angle), accent, 2.7f)
            val hit = polar(angle, radius - 10*unit)
            drawLine(accent, polar(angle, radius), hit, 1.8f*unit)
            drawCircle(outline, 6.6f*unit, hit)
            drawCircle(accent, 4.9f*unit, hit)
        }
        if (heard != null) {
            val letter = names[heard % 12]
            val octave = (heard / 12 - 1).toString()
            type.typeface = medium
            type.color = if (read.verified) 0xff10261d.toInt() else noteInk.toArgb()
            if (!read.verified) type.setShadowLayer(8f*unit, 0f, unit, 0xff130c12.toInt())
            val letterSize = (if (letter.length > 1) 86f else 108f) * unit
            val octaveSize = 39f * unit
            type.textSize = octaveSize
            val octaveWidth = type.measureText(octave)
            type.textSize = letterSize
            val gap = 2 * unit
            val x = center.x - (octaveWidth + gap) / 2
            val base = center.y + letterSize * .355f
            canvas.drawText(letter, x, base, type)
            val end = x + type.measureText(letter) / 2
            type.textSize = octaveSize
            canvas.drawText(octave, end + gap + octaveWidth / 2, base + 2*unit, type)
        }
        if (feedback != null) {
            type.clearShadowLayer()
            type.typeface = solid
            type.textSize = 23f * unit * fontScale
            val y = center.y + 75f * unit - .5f * (type.ascent() + type.descent())
            type.style = Paint.Style.STROKE
            type.strokeWidth = 3.5f * unit
            type.color = outline.toArgb()
            canvas.drawText(feedback, center.x, y, type)
            type.style = Paint.Style.FILL
            type.color = read.accent.toArgb()
            canvas.drawText(feedback, center.x, y, type)
        }
    }
}
