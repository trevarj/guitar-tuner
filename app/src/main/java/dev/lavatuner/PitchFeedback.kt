package dev.lavatuner

import kotlin.math.abs

internal class PitchFeedback {
    var reading = Reading()
        private set
    private var candidate: Reading? = null
    private var since = 0L
    private var lastPitch = Long.MIN_VALUE

    fun reset(target: Reading, keepResult: Boolean) {
        candidate = null
        lastPitch = Long.MIN_VALUE
        if (!keepResult) reading = target.copy(heardNote = reading.heardNote)
    }

    fun accept(next: Reading, time: Long, tolerance: Int) {
        if (lastPitch == Long.MIN_VALUE || time - lastPitch !in 1..80) candidate = null
        lastPitch = time

        val same = next.heardNote == reading.heardNote && next.note == reading.note
        val error = next.marker
        val incoming = if (next.cue == Cue.Fresh) Cue.Settling else next.cue
        if (error != null && (incoming == Cue.Up && error >= 0.0 || incoming == Cue.Down && error <= 0.0)) {
            candidate = null
            return
        }
        val cue = if (same && reading.verified && error != null && abs(error) <= tolerance + 3) Cue.Verified else incoming
        if (!same || cue != reading.cue) {
            val pending = candidate
            if (pending == null || pending.heardNote != next.heardNote || pending.note != next.note || pending.cue != cue) {
                candidate = next.copy(cue = cue)
                since = time
            }
            val dwell = when {
                same && cue == Cue.Verified -> 0L
                reading.heardNote == null -> 60L
                reading.verified -> 160L
                else -> 100L
            }
            if (time - since < dwell) return
            reading = next.copy(cue = cue)
        } else {
            val old = reading.offset
            val offset = if (old != null && next.offset != null && abs(next.offset - old) < 1.25) old else next.offset
            reading = next.copy(cue = cue, offset = offset)
        }
        candidate = null
    }
}
