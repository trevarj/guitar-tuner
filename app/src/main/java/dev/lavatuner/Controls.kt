package dev.lavatuner

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*

val Ink = Color(0xfffaf7f5)
val Muted = Color(0xffc7c0ca)
val Night = Color(0xff090e20)
val Tint = staticCompositionLocalOf { Color(0xffffd6da) }
val Line = Color(0x33e7d8df)
val DarkText = Color(0xff21161b)
val Corner = RoundedCornerShape(12.dp)

@Composable
fun Modifier.glass(radius: Dp, sheet: Boolean = false): Modifier {
    val lava = LocalLava.current
    val tint = Tint.current
    val shape = if (sheet) RoundedCornerShape(topStart = radius, topEnd = radius) else RoundedCornerShape(radius)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val rim = remember(tint) { Brush.linearGradient(listOf(tint.copy(.63f), Color.White.copy(.17f), tint.copy(.34f))) }
    val smoke = remember(tint, sheet) {
        Brush.verticalGradient(listOf(lerp(Color(0xff15131c), tint, .12f).copy(.80f),
            Color(0xff18101b).copy(if (sheet) .82f else .68f), Color(0xff211b22).copy(.84f)))
    }
    return onGloballyPositioned { origin = it.positionInRoot() }.clip(shape).drawBehind {
        drawRect(Night)
        with(lava) { drawField(origin, true) }
        drawRect(smoke)
    }.border(1.dp, rim, shape)
}

fun Modifier.swipe(open: Boolean, action: () -> Unit) = pointerInput(open) {
    var total = 0f
    detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = {
        if ((if (open) -total else total) > 24.dp.toPx()) action()
    }) { change, amount -> change.consume(); total += amount }
}

@Composable
fun Label(text: String, modifier: Modifier = Modifier, small: Boolean = false, color: Color = if (small) Muted else Ink) {
    Text(text, modifier, color, fontSize = if (small) 13.sp else 16.sp,
        lineHeight = if (small) 18.sp else 21.sp, fontWeight = if (small) FontWeight.Normal else FontWeight.Medium)
}

@Composable
fun Action(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, filled: Boolean = false, click: () -> Unit) {
    val tint = Tint.current
    Box(modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(Corner)
        .background(if (filled && enabled) tint else Color.White.copy(.065f))
        .clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(horizontal = 8.dp, vertical = 7.dp), Alignment.Center) {
        Text(text, color = if (!enabled) Muted.copy(.52f) else if (filled) DarkText else Ink,
            fontSize = 15.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Segments(items: List<String>, index: Int, click: (Int) -> Unit) {
    val tint = Tint.current
    Row(Modifier.fillMaxWidth().clip(Corner).background(Color.Black.copy(.24f)).border(1.dp, Line, Corner)
        .padding(3.dp).height(IntrinsicSize.Min)) {
        items.forEachIndexed { i, label ->
            val active = i == index
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(RoundedCornerShape(9.dp))
                .background(if (active) tint.copy(.93f) else Color.Transparent)
                .semantics { selected = active }.clickable(role = Role.RadioButton) { click(i) }
                .padding(horizontal = 3.dp, vertical = 6.dp), Alignment.Center) {
                Text(label, color = if (active) DarkText else Ink, fontSize = 15.sp, lineHeight = 19.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
fun Toggle(text: String, value: Boolean, click: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Switch) { click(!value) }
        .semantics { stateDescription = if (value) "On" else "Off" }, verticalAlignment = Alignment.CenterVertically) {
        Label(text, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable
fun Stepper(label: String, unit: String, value: Int, range: IntRange, click: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Label(label, Modifier.weight(1f))
        Action("−", Modifier.semantics { contentDescription = "Decrease $label" }, value > range.first) { click(value - 1) }
        Label("$value$unit", Modifier.padding(horizontal = 10.dp))
        Action("+", Modifier.semantics { contentDescription = "Increase $label" }, value < range.last) { click(value + 1) }
    }
}

@Composable
fun Grip() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Spacer(Modifier.size(40.dp, 3.dp).background(Color.White.copy(.62f), RoundedCornerShape(2.dp)))
    }
}
