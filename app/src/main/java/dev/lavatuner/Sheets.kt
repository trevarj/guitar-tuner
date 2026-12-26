package dev.lavatuner

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt

@Composable
fun FullSheet(s: Session, modifier: Modifier) {
    val title = when (s.page) {
        Page.Presets -> "Tuning presets"
        Page.Editor -> if (s.editing == null) "New tuning" else "Edit tuning"
        Page.Settings -> "Settings"
        else -> "Guide complete"
    }
    val settings = s.page == Page.Settings
    Column(modifier.fillMaxWidth().glass(26.dp, true).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            if (settings) Modifier.fillMaxWidth().heightIn(min = 48.dp).swipe(false) { s.page = Page.Dial }
            else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Grip()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!settings && s.page != Page.Summary) {
                    Action("Back") { s.page = if (s.page == Page.Editor) Page.Presets else Page.Panel }
                }
                Text(title, Modifier.weight(1f).semantics { heading() }, color = Ink, fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold, lineHeight = 27.sp)
                if (s.page == Page.Presets) Action("New") { s.openEditor(null) }
            }
        }
        HorizontalDivider(color = Line)
        when (s.page) {
            Page.Presets -> Browser(s)
            Page.Editor -> Editor(s)
            Page.Settings -> Preferences(s)
            Page.Summary -> Summary(s)
            else -> Unit
        }
    }
}

@Composable
private fun Browser(s: Session) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val all = remember(s.customs) { library + s.customs }
    val focus = LocalFocusManager.current
    val items = remember(all, query, filter, s.favorites, s.recent) {
        val group = when (filter) {
            1 -> all.filter { it.id in s.favorites }
            2 -> s.recent.mapNotNull { id -> all.find { it.id == id } }
            3 -> s.customs
            else -> all
        }
        group.filter { it.matches(query) }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(query, filter) { scroll.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize(), state = scroll, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Search names, aliases or styles") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                trailingIcon = if (query.isBlank()) null else ({ TextButton(onClick = { query = "" }) { Text("Clear") } }))
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("All", "Favorites", "Recent", "Custom").forEachIndexed { i, label ->
                    Action(label, filled = filter == i) { filter = i }
                }
            }
        }
        if (items.isEmpty()) item { Label(when {
            query.isNotBlank() -> "No matching tunings"
            filter == 1 -> "Tap a star to add a favorite."
            filter == 2 -> "Selected tunings will appear here."
            else -> "Choose New to build a custom tuning."
        }) }
        if (filter == 2) items(items, key = { it.id }) { PresetRow(s, it, true) }
        else for (instrument in Instrument.entries) {
            val subset = items.filter { it.instrument == instrument }
            if (subset.isEmpty()) continue
            item { Text(instrument.label, Modifier.padding(top = 12.dp).semantics { heading() },
                color = Tint.current, fontSize = 21.sp, fontWeight = FontWeight.Bold) }
            for ((family, group) in subset.groupBy { it.family }) {
                item { Label(family, Modifier.padding(top = 5.dp).semantics { heading() }, color = Muted) }
                items(group, key = { it.id }) { PresetRow(s, it, false) }
            }
        }
    }
}

@Composable
private fun PresetRow(s: Session, p: Preset, instrument: Boolean) {
    val favorite = p.id in s.favorites
    val selected = p.id == s.preset.id
    Row(Modifier.fillMaxWidth().background(if (selected) Tint.current.copy(.13f) else Color.Black.copy(.19f), Corner)
        .padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(role = Role.Button) { s.select(p) }.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Label((if (instrument && !p.chromatic) "${p.instrument.label} · " else "") + p.name)
            if (!p.chromatic) Label(p.sequence(), small = true, color = Ink)
            Label(p.example, small = true)
            p.warning?.let { Label(it, small = true, color = Color(0xffffd6a3)) }
        }
        if (p.custom) Action("Edit") { s.openEditor(p) }
        Box(Modifier.size(48.dp).clickable(role = Role.Button) { s.star(p) }.semantics {
            contentDescription = if (favorite) "Remove ${p.name} from favorites" else "Favorite ${p.name}"
        }, Alignment.Center) { Text(if (favorite) "★" else "☆", color = Tint.current, fontSize = 24.sp) }
    }
}

@Composable
private fun Editor(s: Session) {
    val original = s.editing
    val seed = original ?: s.preset.takeUnless { it.chromatic } ?: library.first()
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var instrument by rememberSaveable { mutableStateOf(seed.instrument) }
    var notes by rememberSaveable { mutableStateOf(seed.strings.toIntArray()) }
    var delete by remember { mutableStateOf(false) }
    val duplicate = s.customs.any { it.id != original?.id && it.instrument == instrument && it.name.equals(name.trim(), true) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true,
            isError = duplicate, label = { Text("Tuning name") })
        if (duplicate) Label("That name is already in use for this instrument.", small = true)
        Segments(Instrument.entries.take(3).map { it.label }, instrument.ordinal) { instrument = Instrument.entries[it] }
        Stepper("Strings", "", notes.size, 4..8) { count ->
            notes = if (count < notes.size) notes.copyOfRange(1, notes.size) else intArrayOf(notes.first()) + notes
        }
        Label("Physical order · use matching pitches for paired strings. Check instrument setup before tuning.", small = true)
        notes.forEachIndexed { i, note ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("${notes.size-i}", Modifier.weight(1f))
                Selector("Note", tones, note % 12) { pitch ->
                    notes = notes.copyOf().also { it[i] = note / 12 * 12 + pitch }
                }
                Selector("Octave", listOf("0", "1", "2", "3", "4", "5"), note / 12 - 1) { octave ->
                    notes = notes.copyOf().also { it[i] = note % 12 + (octave + 1) * 12 }
                }
            }
        }
        val supported = notes.all { it >= 22 }
        if (!supported) Label("Select pitches at or above B♭₀ for reliable detection.", small = true)
        Action("Save and use", Modifier.fillMaxWidth(), name.isNotBlank() && !duplicate && supported && notes.size in 4..8,
            filled = true) { s.saveProfile(instrument, name, notes.toList()) }
        if (original != null) Action("Delete tuning", Modifier.fillMaxWidth()) { delete = true }
    }
    if (delete && original != null) AlertDialog(onDismissRequest = { delete = false },
        title = { Text("Delete ${original.name}?") }, confirmButton = {
            TextButton({ delete = false; s.delete(original) }) { Text("Delete") }
        }, dismissButton = { TextButton({ delete = false }) { Text("Cancel") } })
}

@Composable
private fun Selector(name: String, labels: List<String>, index: Int, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Action("$name  ${labels[index]}  ⌄") { expanded = true }
        DropdownMenu(expanded, { expanded = false }) {
            labels.forEachIndexed { i, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = { select(i); expanded = false })
            }
        }
    }
}

@Composable
private fun Preferences(s: Session) {
    val o = s.options
    DisposableEffect(s) { onDispose { s.saveAppearance() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Label("Tuning tolerance")
        val values = listOf(1, 2, 3, 5)
        Segments(values.map { "±$it¢" }, values.indexOf(o.tolerance)) { s.configure(s.options.copy(tolerance = values[it])) }
        Label("100 cents = one semitone. Negative means flat; positive means sharp.", small = true)
        Stepper("A4 reference", " Hz", o.reference, 415..466) { s.configure(s.options.copy(reference = it)) }
        Action("Reset A4 to 440 Hz", enabled = o.reference != 440) { s.configure(s.options.copy(reference = 440)) }
        HorizontalDivider(color = Line)
        Toggle("Haptic on confirmation", o.haptics) { s.configure(s.options.copy(haptics = it)) }
        Toggle("Reduce motion", o.reducedMotion) { s.configure(s.options.copy(reducedMotion = it)) }
        Toggle("Auto-advance in guides", o.autoAdvance) { s.configure(s.options.copy(autoAdvance = it)) }
        HorizontalDivider(color = Line)
        Label("Appearance", Modifier.semantics { heading() })
        Selector("Lava material", LavaMaterial.entries.map { it.label }, o.lavaMaterial.ordinal) {
            s.configure(s.options.copy(lavaMaterial = LavaMaterial.entries[it]))
        }
        AppearanceSlider("Blob count", o.blobCount, BLOB_COUNTS, "", s::saveBlobAppearance) {
            s.stageAppearance(count = it)
        }
        AppearanceSlider("Blob size", o.blobSize, BLOB_SIZES, "%", s::saveBlobAppearance) {
            s.stageAppearance(size = it)
        }
        AppearanceSlider("Tank depth", o.tankDepth, TANK_DEPTHS, "%") {
            s.stageAppearance(depth = it)
        }
        HorizontalDivider(color = Line)
        Label("Listening and privacy")
        Label("The microphone is off here. Audio is analyzed on this device only, never stored or sent. Use the built-in mic when possible and pluck one string at a time.", small = true)
        Label("Check string gauge, octave and setup before changing tunings. The microphone cannot judge safe string tension.", small = true)
    }
}

@Composable
private fun AppearanceSlider(
    label: String, initial: Int, range: IntProgression, unit: String,
    finished: (() -> Unit)? = null, change: (Int) -> Unit,
) {
    var value by remember { mutableIntStateOf(initial) }
    val display = "$value$unit"
    Column {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
            Label(label, Modifier.weight(1f))
            Label(display)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = {
                value = it.roundToInt()
                change(value)
            },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                stateDescription = display
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first) / range.step - 1,
            onValueChangeFinished = finished,
        )
    }
}

@Composable
private fun Summary(s: Session) {
    val g = s.guide ?: return
    val skipped = g.skipped.countOneBits()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Label("${s.preset.name} · ${g.tuned.countOneBits()} tuned · $skipped skipped")
        s.preset.strings.forEachIndexed { i, pitch ->
            Label("String ${s.preset.strings.size-i} · ${noteName(pitch + s.capo, s.names)} · ${if (g.tuned(i)) "✓ Tuned" else "Skipped"}")
        }
        Action("Tune skipped", Modifier.fillMaxWidth(), skipped > 0) { s.start(true) }
        Action("Retune all", Modifier.fillMaxWidth()) { s.start() }
        Action("Finish", Modifier.fillMaxWidth(), filled = true) { s.auto(); s.page = Page.Dial }
    }
}
