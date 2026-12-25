package dev.lavatuner

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.util.Locale
import kotlin.math.*

@Composable
fun LiveDial(s: Session, granted: Boolean, blocked: Boolean, request: () -> Unit, modifier: Modifier) {
    val compact = s.page == Page.Panel
    val guide = s.guide
    val large = LocalDensity.current.fontScale > 1.28f
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val tight = maxHeight < 320.dp || large
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (guide != null) {
                val n = s.preset.strings.size
                val target = noteName(s.preset.strings[guide.index] + s.capo, s.names)
                Label("${guide.index+1}/$n · String ${n-guide.index} · $target",
                    Modifier.padding(vertical = 5.dp).glass(22.dp).padding(horizontal = 16.dp, vertical = 7.dp))
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                val diameter = minOf(maxHeight, 410.dp, maxWidth * if (compact) .715f else .88f)
                Compass(s, Modifier.size(diameter))
            }
            if (!granted) {
                Action(if (blocked) "Open microphone settings" else "Allow microphone", filled = true, click = request)
                if (!compact || !tight) Label("Microphone off · Presets and settings still available", Modifier.padding(top = 5.dp), true)
            }
            if (s.options.advanced && granted && (!compact || !tight)) Precision(s, compact || tight)
            if (!compact) DetectedPresetAction(s, Modifier.padding(top = 6.dp))
            if (!compact && s.nextReady && !s.options.autoAdvance) {
                Spacer(Modifier.height(6.dp))
                Action("Next", Modifier.widthIn(min = 120.dp), filled = true) { s.advance(false) }
            }
            val rest = when {
                tight -> 7.dp
                compact -> 16.dp
                s.options.advanced || s.nextReady -> 12.dp
                else -> (this@BoxWithConstraints.maxHeight * .17f).coerceAtMost(146.dp)
            }
            Spacer(Modifier.height(rest))
        }
    }
}

@Composable
internal fun DetectedPresetAction(s: Session, modifier: Modifier = Modifier) {
    val detected = s.detectedPreset ?: return
    Action("${detected.name} detected · Use ${detected.name}", modifier, filled = true, click = s::useDetectedPreset)
}

private fun frequency(value: Double?) = value?.let { String.format(Locale.ROOT, "%.2f Hz", it) } ?: "—"

@Composable
private fun Precision(s: Session, compact: Boolean) {
    val reading = s.displayReading
    val target = frequency(reading.note?.let { hz(it, s.options.reference) })
    val measured = frequency(reading.measured)
    val cents = reading.offset?.let {
        val amount = it.roundToInt()
        when {
            abs(it) < .5 -> "0¢"
            it < 0 -> "−${abs(amount)}¢ flat"
            else -> "+$amount¢ sharp"
        }
    } ?: "—"
    if (compact) {
        Text("$cents  ·  $measured → $target", Modifier.padding(top = 5.dp).glass(14.dp).padding(6.dp),
            color = Ink, fontSize = 13.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
    } else Column(Modifier.padding(top = 10.dp).widthIn(max = 410.dp).fillMaxWidth(.90f).glass(16.dp)
        .padding(horizontal = 14.dp, vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(cents, color = reading.accent, fontSize = 20.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
        Label("100 cents = one semitone", small = true)
        Spacer(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Line))
        Row(Modifier.fillMaxWidth()) {
            for ((name, value) in listOf("MEASURED" to measured, "TARGET" to target)) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(name, color = Muted, fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.4.sp)
                    Label(value)
                }
            }
        }
    }
}

@Composable
fun Handle(s: Session) {
    val open = { s.page = Page.Panel }
    val selected = s.selection
    val details = buildString {
        append(s.preset.name)
        append(" · ${s.mode}")
        if (selected != null) append(" ${s.preset.strings.size - selected}")
        if (s.capo > 0) append(" · Capo ${s.capo}")
        append(if (s.options.advanced) " · Advanced" else " · Simple")
    }
    Column(Modifier.padding(bottom = 8.dp).widthIn(max = 490.dp).fillMaxWidth(.86f).glass(15.dp)
        .swipe(true, open).clickable(role = Role.Button, onClick = open)
        .padding(horizontal = 17.dp, vertical = 6.dp)) {
        Grip()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Tuning controls")
                Text(details, color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Label("⌃", color = Muted)
        }
    }
}
