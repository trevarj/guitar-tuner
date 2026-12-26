package dev.lavatuner

import kotlin.math.*

internal const val DEFAULT_TOLERANCE = 5
internal const val TARGET_RANGE_CENTS = 160.0
internal const val DEFAULT_BLOB_COUNT = 7
internal const val DEFAULT_BLOB_SIZE = 200
internal const val DEFAULT_TANK_DEPTH = 15
internal val BLOB_COUNTS = 3..12
internal val BLOB_SIZES = 65..400 step 5
internal val TANK_DEPTHS = 5..100 step 5

enum class LavaMaterial(val label: String) {
    Classic("Classic wax"),
    Subsurface("Subsurface wax"),
    Emissive("Emissive"),
    FrostedGlass("Frosted glass"),
    Polyethylene("UHMW polyethylene"),
}

data class Options(
    val reference: Int = 440, val tolerance: Int = DEFAULT_TOLERANCE, val advanced: Boolean = false,
    val haptics: Boolean = true, val reducedMotion: Boolean = false, val autoAdvance: Boolean = true,
    val blobCount: Int = DEFAULT_BLOB_COUNT, val blobSize: Int = DEFAULT_BLOB_SIZE,
    val tankDepth: Int = DEFAULT_TANK_DEPTH, val lavaMaterial: LavaMaterial = LavaMaterial.Classic,
)

data class Guide(val index: Int, val tuned: Int = 0, val skipped: Int = 0, val complete: Boolean = false) {
    fun tuned(i: Int) = tuned and (1 shl i) != 0
    fun skipped(i: Int) = skipped and (1 shl i) != 0
    fun mark(success: Boolean): Guide {
        val bit = 1 shl index
        return copy(
            tuned = if (success) tuned or bit else tuned and bit.inv(),
            skipped = if (success) skipped and bit.inv() else skipped or bit,
        )
    }
}

enum class Cue { Quiet, Mixed, Hold, Fresh, Check, Mismatch, Up, Down, Settling, Verified }

data class Reading(
    val index: Int? = null, val note: Int? = null, val measured: Double? = null,
    val offset: Double? = null, val cue: Cue = Cue.Quiet, val heardNote: Int? = null,
) {
    val verified get() = cue == Cue.Verified
    val safe get() = cue == Cue.Up || cue == Cue.Down || cue == Cue.Settling || verified
    val marker get() = offset?.takeIf { cue != Cue.Check && cue != Cue.Mismatch }
}

/** A single-threaded controller. Only fresh consecutive frames can extend a dwell. */
class Tuning(preset: Preset = library.first(), options: Options = Options()) {
    var preset = preset
        private set
    var options = options
        private set
    var capo = 0
        private set
    var locked: Int? = null
        private set
    var guide: Guide? = null
        private set
    var reading = Reading()
        private set
    private val feedback = PitchFeedback()
    internal val displayReading get() = feedback.reading
    var nextReady = false
        private set
    var confirmations = 0
        private set
    private val fixed get() = guide?.index ?: locked
    private var dwellMillis = -1L
    private var success: Long? = null
    private var attackNote: Int? = null
    private var attackIndex: Int? = null
    private var lastEligiblePitch = -1000L
    private var lastPitch = -1000L
    private var lastFrame = -1000L
    private var lastAlert: Int? = null
    private var attackTime = -1000L
    private var candidate = -1
    private var votes = 0
    private var smooth = 0.0
    internal val presetDetection = PresetDetection(preset)

    private companion object {
        const val MAX_WEAK_GAP = 80L
    }

    fun select(value: Preset) {
        preset = value
        presetDetection.current = value
        capo = 0
        auto()
    }

    internal fun observePreset(frame: Frame) {
        if (fixed == null && capo == 0 && !preset.chromatic) presetDetection.feed(frame, options.reference)
    }

    fun configure(value: Options, capo: Int = this.capo) {
        val invalidate = options.reference != value.reference || options.tolerance != value.tolerance || this.capo != capo
        options = value
        this.capo = if (preset.chromatic) 0 else capo
        if (invalidate) {
            guide = guide?.let { Guide(it.index) }
            clear()
        }
    }

    fun auto() {
        guide = null
        locked = null
        clear()
    }

    fun tap(i: Int) {
        val current = guide
        if (current != null) guide = current.copy(index = i, complete = false)
        else locked = i.takeUnless { locked == i }
        clear()
    }

    fun startGuide(skippedOnly: Boolean = false) {
        locked = null
        guide = if (skippedOnly) {
            val previous = requireNotNull(guide)
            Guide(previous.skipped.countTrailingZeroBits(), previous.tuned)
        } else Guide(0)
        clear()
    }

    fun advance(skip: Boolean) {
        val current = guide ?: return
        if (current.complete || (!skip && !nextReady)) return
        val result = if (skip && !current.tuned(current.index)) current.mark(false) else current
        val next = (1..preset.strings.size).asSequence()
            .map { (result.index + it) % preset.strings.size }
            .firstOrNull { !result.skipped(it) && !result.tuned(it) }
        guide = if (next == null) result.copy(complete = true) else result.copy(index = next)
        clear()
    }

    fun clear(keepFeedback: Boolean = false) {
        presetDetection.reset()
        attackNote = null
        attackIndex = null
        lastEligiblePitch = -1000L
        dwellMillis = -1L
        nextReady = false
        lastAlert = null
        success = null
        smooth = 0.0
        votes = 0
        lastPitch = -1000L
        attackTime = -1000L
        reading = Reading(fixed, fixed?.let { preset.strings[it] + capo })
        feedback.reset(reading, keepFeedback)
    }

    private fun closest(frequency: Double): Int {
        fixed?.let { return it }
        val notes = preset.strings
        val pitch = 69 + 12 * log2(frequency / options.reference) - capo
        val best = notes.indices.minBy { abs(notes[it] - pitch) }
        val old = reading.index ?: return best
        if (abs(notes[old] - pitch) <= abs(notes[best] - pitch) + .32) {
            votes = 0
            return old
        }
        if (candidate != best) {
            votes = 0
            candidate = best
        }
        if (++votes < 3) return old
        votes = 0
        return best
    }

    fun feed(frame: Frame) {
        val now = frame.time
        if (guide?.complete == true) return
        if (nextReady && options.autoAdvance && now - requireNotNull(success) >= 650) {
            advance(false)
            return
        }
        val previousFrame = lastFrame
        if (now - previousFrame !in 1..100) dwellMillis = -1L
        lastFrame = now
        val acceptablePitch = frame.signal == Signal.Pitch && frame.confidence >= .87
        val softOnset = fixed == null && acceptablePitch && now - lastPitch >= 230
        if (frame.attack || softOnset) {
            attackTime = now
            attackNote = null
            attackIndex = null
            lastEligiblePitch = -1000L
            dwellMillis = -1L
            smooth = 0.0
        }
        if (!acceptablePitch) {
            if (frame.signal != Signal.Weak || now - lastPitch > MAX_WEAK_GAP) dwellMillis = -1L
            if (now - lastPitch < 230 && reading.measured != null && frame.signal != Signal.Mixed) {
                reading = reading.copy(cue = Cue.Hold, offset = null)
            } else {
                smooth = 0.0
                val cue = when (frame.signal) {
                    Signal.Quiet, Signal.Weak -> Cue.Quiet
                    else -> Cue.Mixed
                }
                reading = Reading(fixed, fixed?.let { preset.strings[it] + capo }, cue = cue)
                if (frame.signal == Signal.Quiet) lastAlert = null
            }
            return
        }
        val measured = frame.frequency
        val heard = nearest(measured, options.reference)
        val index = if (preset.chromatic) null else closest(measured)
        val note = index?.let { preset.strings[it] + capo } ?: heard
        if (note != reading.note || index != reading.index) {
            dwellMillis = -1L
            smooth = measured
            lastAlert = null
        }
        if (lastPitch != previousFrame && now - lastPitch > MAX_WEAK_GAP) dwellMillis = -1L
        val pitchContinues = lastPitch == previousFrame
        lastPitch = now
        val target = hz(note, options.reference)
        val raw = cents(measured, target)
        val recentAttack = now - attackTime in 0..250
        val nearTarget = abs(raw) <= TARGET_RANGE_CENTS
        if (recentAttack && nearTarget) {
            attackNote = note
            attackIndex = index
        }
        val eligible = nearTarget && attackNote == note && attackIndex == index &&
            (recentAttack || now - lastEligiblePitch in 1..229)
        if (eligible) lastEligiblePitch = now
        if (smooth == 0.0 || abs(cents(measured, smooth)) > 12) smooth = measured
        else smooth += .4 * (measured - smooth)
        val delta = cents(smooth, target)
        val tolerance = options.tolerance + 1e-9
        val within = abs(raw) <= tolerance && abs(delta) <= tolerance
        dwellMillis = when {
            !within || !eligible -> -1L
            dwellMillis < 0 -> 0L
            pitchContinues -> dwellMillis + (now - previousFrame)
            else -> dwellMillis
        }
        val confirmationMillis = if (fixed == null) 400L else 600L
        val cue = when {
            abs(raw) >= 700 -> Cue.Check
            !nearTarget -> if (fixed != null) Cue.Mismatch else Cue.Check
            !eligible && within -> Cue.Fresh
            abs(raw) > tolerance -> if (raw < 0) Cue.Up else Cue.Down
            dwellMillis < confirmationMillis -> Cue.Settling
            else -> Cue.Verified
        }
        if (cue == Cue.Verified) {
            if (lastAlert != note) {
                confirmations++
                lastAlert = note
            }
            if (guide != null && !nextReady) {
                guide = guide?.mark(true)
                nextReady = true
                success = now
            }
        } else if (abs(raw) > options.tolerance + 4) lastAlert = null
        reading = Reading(index, note, smooth, delta, cue, heardNote = heard)
        feedback.accept(reading, now, options.tolerance)
    }
}
