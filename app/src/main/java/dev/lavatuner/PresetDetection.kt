package dev.lavatuner

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt

internal class PresetDetection(current: Preset) {
    var current = current
        set(value) {
            field = value
            candidates = candidates()
            reset()
        }
    var customs: List<Preset> = emptyList()
        set(value) {
            field = value
            candidates = candidates()
            reset()
        }
    var suggestion: Preset? = null
        private set
    private var candidates = candidates()
    private val expires = LongArray(128) { Long.MAX_VALUE }
    private var nextExpiry = Long.MAX_VALUE
    private var lastFrame = Long.MIN_VALUE
    private var attack: Long? = null
    private var stableAt = 0L
    private var stableFrames = 0
    private var stablePitch = 0.0

    private fun candidates() = buildList {
        fun include(p: Preset) = p.id != current.id && p.instrument == current.instrument &&
            p.strings.size == current.strings.size
        for (p in library) if (include(p)) add(p)
        for (p in customs) if (include(p)) add(p)
    }

    fun reset() {
        expires.fill(Long.MAX_VALUE)
        nextExpiry = Long.MAX_VALUE
        suggestion = null
        lastFrame = Long.MIN_VALUE
        attack = null
        stableFrames = 0
    }

    fun expire(now: Long) {
        if (now < nextExpiry) return
        nextExpiry = Long.MAX_VALUE
        for (note in expires.indices) {
            if (expires[note] <= now) expires[note] = Long.MAX_VALUE
            else nextExpiry = minOf(nextExpiry, expires[note])
        }
        match()
    }

    fun feed(frame: Frame, reference: Int) {
        val now = frame.time
        if (candidates.isEmpty() || now <= lastFrame) return
        expire(now)
        if (lastFrame == Long.MIN_VALUE || now - lastFrame > 60) stableFrames = 0
        lastFrame = now
        if (frame.attack) {
            attack = now
            stableFrames = 0
        }
        val onset = attack ?: return
        if (now - onset > 240) {
            attack = null
            return
        }
        if (frame.signal != Signal.Pitch || frame.confidence < .92) {
            stableFrames = 0
            return
        }
        val pitch = 69 + 12 * log2(frame.frequency / reference)
        val note = pitch.roundToInt()
        if (note !in expires.indices || abs(pitch - note) > .38) {
            stableFrames = 0
            return
        }
        if (stableFrames == 0 || note != stablePitch.roundToInt() || abs(pitch - stablePitch) > .18) {
            stablePitch = pitch
            stableAt = now
            stableFrames = 1
            return
        }
        if (++stableFrames < 3 || now - stableAt < 60) return
        attack = null
        if (expires[note] != Long.MAX_VALUE) return
        val expiry = now + 15_000
        expires[note] = expiry
        nextExpiry = minOf(nextExpiry, expiry)
        match()
    }

    private fun compatible(p: Preset): Boolean {
        for (note in expires.indices) {
            if (expires[note] != Long.MAX_VALUE && note !in p.strings) return false
        }
        return true
    }

    private fun match() {
        suggestion = null
        if (expires.count { it != Long.MAX_VALUE } < 4 || compatible(current)) return
        var found: Preset? = null
        for (p in candidates) {
            if (!compatible(p)) continue
            if (found != null) return
            found = p
        }
        suggestion = found
    }
}
