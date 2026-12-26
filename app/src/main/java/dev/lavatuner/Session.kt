package dev.lavatuner

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Page { Dial, Panel, Presets, Editor, Settings, Summary }

class Session(app: Application) : AndroidViewModel(app) {
    private val store = app.getSharedPreferences("tuner", Context.MODE_PRIVATE)
    val mic = Microphone(app)
    var asked = store.getBoolean("asked", false)
        private set
    var customs by mutableStateOf(loadProfiles())
        private set
    var favorites by mutableStateOf(store.getStringSet("favorites", emptySet()).orEmpty())
        private set
    var recent by mutableStateOf(store.getString("recent", "").orEmpty().split(',').filter { it.isNotBlank() })
        private set
    private val engine = Tuning(
        (library + customs).firstOrNull { it.id == store.getString("preset", null) } ?: library.first(),
        Options(store.getInt("reference", 440), store.getInt("confirmationTolerance",
            store.getInt("tolerance", 2).takeUnless { it == 2 } ?: DEFAULT_TOLERANCE),
            store.getBoolean("advanced", false), store.getBoolean("haptics", true),
            store.getBoolean("reduced", false), store.getBoolean("advance", true),
            blobCount = store.getInt("blobCount", DEFAULT_BLOB_COUNT),
            blobSize = store.getInt("blobSizePercent",
                store.getInt("blobSize", 100).takeUnless { it == 100 } ?: DEFAULT_BLOB_SIZE),
            tankDepth = store.getInt("tankDepthPercent", DEFAULT_TANK_DEPTH),
            lavaMaterial = store.getString("lavaMaterial", null).let { saved ->
                LavaMaterial.entries.firstOrNull { it.name == saved } ?: LavaMaterial.Classic
            })
    ).apply { presetDetection.customs = customs }
    var preset by mutableStateOf(engine.preset)
        private set
    var options by mutableStateOf(engine.options)
        private set
    var capo by mutableIntStateOf(0)
        private set
    var guide by mutableStateOf<Guide?>(null)
        private set
    var locked by mutableStateOf<Int?>(null)
        private set
    var reading by mutableStateOf(Reading())
        private set
    internal var displayReading by mutableStateOf(engine.displayReading)
        private set
    internal val lavaReading get() = when (reading.cue) {
        Cue.Quiet, Cue.Mixed, Cue.Hold -> reading
        else -> displayReading
    }
    var nextReady by mutableStateOf(false)
        private set
    internal var detectedPreset by mutableStateOf<Preset?>(null)
        private set
    private var detectionSince = 0L
    private var pendingBlobCount: Int? = null
    private var pendingBlobSize: Int? = null
    private var pendingTankDepth: Int? = null
    private var currentPage by mutableStateOf(Page.Dial)
    var page: Page
        get() = currentPage
        set(value) {
            if (value == currentPage) return
            val leavingSettings = currentPage == Page.Settings
            currentPage = value
            resetDetectionContext()
            if (leavingSettings) saveAppearance()
        }
    private var preparingGuide by mutableStateOf(false)
    var preparing: Boolean
        get() = preparingGuide
        set(value) {
            if (value == preparingGuide) return
            preparingGuide = value
            resetDetectionContext()
        }
    private var choosingString by mutableStateOf(false)
    var choosing: Boolean
        get() = choosingString
        set(value) {
            if (value == choosingString) return
            choosingString = value
            resetDetectionContext()
        }
    var input by mutableStateOf<Input>(Input.Off)
        private set
    var editing by mutableStateOf<Preset?>(null)
        private set
    var confirm by mutableStateOf<(() -> Unit)?>(null)
        private set
    private var targetSince = 0L
    val active get() = page == Page.Dial || page == Page.Panel
    val bass get() = needsExtendedPitchRange(preset, capo, options.reference)
    val names get() = preset.names
    val selection get() = guide?.index ?: locked
    val mode get() = when {
        guide != null -> "Guided"
        locked != null -> "Locked"
        else -> "Auto"
    }

    fun askedPermission() {
        asked = true
        store.edit().putBoolean("asked", true).apply()
    }

    fun openEditor(profile: Preset?) {
        editing = profile
        page = Page.Editor
    }

    private fun loadProfiles(): List<Preset> {
        val data = JSONArray(store.getString("profiles", "[]"))
        return List(data.length()) { i ->
            val p = data.getJSONObject(i)
            val notes = p.getJSONArray("notes")
            Preset(p.getString("id"), Instrument.valueOf(p.getString("instrument")), "Custom",
                p.getString("name"), List(notes.length()) { notes.getInt(it) }, "Personal tuning")
        }
    }

    private fun saveProfiles(items: List<Preset>) {
        customs = items
        engine.presetDetection.customs = items
        detectedPreset = null
        val data = JSONArray()
        for (p in items) data.put(JSONObject().put("id", p.id).put("instrument", p.instrument.name)
            .put("name", p.name).put("notes", JSONArray(p.strings)))
        store.edit().putString("profiles", data.toString()).apply()
    }

    fun saveProfile(instrument: Instrument, name: String, notes: List<Int>) {
        require(notes.size in 4..8 && name.isNotBlank())
        val p = Preset(editing?.id ?: UUID.randomUUID().toString(), instrument, "Custom", name.trim(), notes, "Personal tuning")
        leavingGuide {
            saveProfiles(customs.filterNot { it.id == p.id } + p)
            choose(p)
        }
    }

    fun delete(profile: Preset) {
        val remove = {
            if (preset.id == profile.id) choose(library.first())
            saveProfiles(customs - profile)
            if (profile.id in favorites) star(profile)
            recent = recent - profile.id
            store.edit().putString("recent", recent.joinToString(",")).apply()
            page = Page.Presets
        }
        if (preset.id == profile.id) leavingGuide(remove) else remove()
    }

    fun star(p: Preset) {
        favorites = if (p.id in favorites) favorites - p.id else favorites + p.id
        store.edit().putStringSet("favorites", favorites).apply()
    }

    fun select(p: Preset) = leavingGuide { choose(p) }

    internal fun useDetectedPreset() {
        engine.presetDetection.expire(SystemClock.elapsedRealtime())
        detectedPreset = engine.presetDetection.suggestion
        detectedPreset?.let { choose(it, page) }
    }

    private fun choose(p: Preset, destination: Page = Page.Panel) {
        engine.select(p)
        preset = p
        capo = 0
        choosing = false
        preparing = false
        page = destination
        recent = (listOf(p.id) + (recent - p.id)).take(8)
        store.edit().putString("preset", p.id).putString("recent", recent.joinToString(",")).apply()
        sync(true)
    }

    internal fun stageAppearance(count: Int? = null, size: Int? = null, depth: Int? = null) {
        if (count != null) pendingBlobCount = count
        if (size != null) pendingBlobSize = size
        if (depth != null) pendingTankDepth = depth
    }

    internal fun saveBlobAppearance() = saveAppearance(options.tankDepth)

    internal fun saveAppearance() {
        val depth = pendingTankDepth ?: options.tankDepth
        pendingTankDepth = null
        saveAppearance(depth)
    }

    private fun saveAppearance(depth: Int) {
        val count = pendingBlobCount ?: options.blobCount
        val size = pendingBlobSize ?: options.blobSize
        pendingBlobCount = null
        pendingBlobSize = null
        if (count != options.blobCount || size != options.blobSize || depth != options.tankDepth) {
            configure(options.copy(blobCount = count, blobSize = size, tankDepth = depth))
        }
    }

    fun configure(value: Options, frets: Int = capo) {
        val retune = options.reference != value.reference || options.tolerance != value.tolerance || frets != capo
        val apply = {
            options = value
            engine.configure(value, frets)
            capo = engine.capo
            store.edit().putInt("reference", value.reference).putInt("confirmationTolerance", value.tolerance)
                .remove("tolerance")
                .putBoolean("advanced", value.advanced).putBoolean("advance", value.autoAdvance)
                .putBoolean("reduced", value.reducedMotion).putBoolean("haptics", value.haptics)
                .putInt("blobCount", value.blobCount).putInt("blobSizePercent", value.blobSize)
                .putInt("tankDepthPercent", value.tankDepth).putString("lavaMaterial", value.lavaMaterial.name)
                .remove("blobSize").apply()
            sync(retune)
        }
        if (retune && guide != null) leavingGuide { auto(); apply() } else apply()
    }

    fun leavingGuide(action: () -> Unit) {
        if (guide?.complete == false) confirm = action else action()
    }

    fun discard(yes: Boolean) {
        val action = confirm
        confirm = null
        if (yes) action?.invoke()
    }

    fun auto() {
        preparing = false
        choosing = false
        engine.auto()
        sync(true)
    }

    fun tap(i: Int) {
        choosing = false
        preparing = false
        engine.tap(i)
        sync(true)
    }

    fun start(skippedOnly: Boolean = false) {
        preparing = false
        choosing = false
        engine.startGuide(skippedOnly)
        sync(true)
        page = Page.Dial
    }

    fun advance(skip: Boolean) {
        engine.advance(skip)
        sync(true)
    }

    fun suspendCapture(reason: Input) {
        input = reason
        engine.clear(keepFeedback = true)
        sync(true)
    }

    fun process(source: Input, frame: Frame?): Boolean {
        if (!active) return false
        val cutoff = targetSince
        if (source != input) suspendCapture(source)
        if (frame == null || frame.time < cutoff) return false
        val before = engine.confirmations
        engine.feed(frame)
        if (source.listening && !preparing && !choosing && frame.time >= detectionSince) engine.observePreset(frame)
        sync(false)
        return engine.confirmations != before && options.haptics
    }

    private fun resetDetectionContext() {
        detectionSince = SystemClock.elapsedRealtime()
        engine.presetDetection.reset()
        detectedPreset = null
    }

    private fun sync(newTarget: Boolean) {
        if (newTarget) targetSince = SystemClock.elapsedRealtime()
        detectedPreset = engine.presetDetection.suggestion
        guide = engine.guide
        reading = engine.reading
        displayReading = engine.displayReading
        nextReady = engine.nextReady
        locked = engine.locked
        if (guide?.complete == true) page = Page.Summary
    }
}
