package dev.lavatuner

import kotlin.math.*

// Roughly 20% steps in each direction, so the next field costs about 1.45×.
private val widths = intArrayOf(96, 112, 136, 160, 180, 224, 264, 320, 384, 448, 512)
private const val MAX_ROWS = 1200
private const val WINDOW = 24

/** Budget the shared field, not each reflection. The assembled core is much
 * cheaper than moving layers: its spare time must not upscale their release.
 */
internal class WaxQuality(count: Int, size: Int) {
    private val flow = Budget()
    private val core = Budget()

    init { configure(count, size) }

    fun configure(count: Int, size: Int) {
        // Start near the old coverage-based grid until we have real timings.
        val coverage = max(1f, size / 150f) * max(1f, count / 7f)
        flow.start(max(112f, 224f / coverage.pow(.70f)))
    }

    fun columns(pull: Float, width: Float, aspect: Float): Int {
        val budget = if (pull >= ISOLATED) core else flow
        return min(widths[budget.level], min(width.toInt(), (MAX_ROWS / aspect).toInt())).coerceAtLeast(1)
    }

    fun record(pull: Float, renderNanos: Long, frameSeconds: Float) {
        val assembled = pull >= ISOLATED
        // During contraction even a dozen large blobs shrink to almost
        // nothing. Still react to overload, but don't learn headroom there.
        val budget = if (assembled) core else flow
        budget.record(renderNanos, frameSeconds, assembled || pull < .44f)
    }

    private class Budget {
        var level = widths.indexOf(224)
        private var samples = 0
        private var nanos = 0L
        private var pressure = 0
        private var canGrow = true
        private var fastWindows = 0

        fun start(columns: Float) {
            level = widths.indexOfLast { it <= columns }
            fastWindows = 0
            clearWindow()
        }

        fun record(cost: Long, interval: Float, representative: Boolean) {
            samples++
            nanos += cost
            canGrow = canGrow && representative
            // Reserve the rest of the 60 Hz tick for Compose, audio and the
            // GPU. The frame clock also catches stalls outside the CPU pass.
            pressure += when {
                cost >= 15_000_000L -> 2
                cost >= 10_000_000L || interval > .024f -> 1
                else -> 0
            }
            if (pressure >= 3) {
                if (level > 0) level--
                fastWindows = 0
            } else if (samples == WINDOW) {
                if (canGrow && pressure <= 1 && nanos <= WINDOW * 5_500_000L) {
                    if (++fastWindows == 2) {
                        if (level < widths.lastIndex) level++
                        fastWindows = 0
                    }
                } else fastWindows = 0
            } else return
            clearWindow()
        }

        private fun clearWindow() {
            samples = 0
            nanos = 0L
            pressure = 0
            canGrow = true
        }
    }
}
