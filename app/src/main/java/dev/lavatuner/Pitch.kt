package dev.lavatuner

import kotlin.math.*

enum class Signal { Quiet, Weak, Mixed, Pitch }

data class Frame(
    val time: Long, val signal: Signal, val frequency: Double = 0.0,
    val attack: Boolean = false, val confidence: Double = 0.0,
)

/** Mono PCM16 in ~20 ms hops. All sample and lag storage belongs to the audio thread. */
class PitchDetector(sampleRate: Int) {
    private val rate = sampleRate / 4.0
    private val shortLag = ceil(rate / 58).toInt()
    private val longLag = ceil(rate / 26).toInt()
    private val size = 3 * longLag + 4
    // Mirror writes so that the analysis window is always contiguous across a wrap.
    private val samples = DoubleArray(size * 2)
    private val difference = DoubleArray(longLag + 2)
    private val normalized = DoubleArray(longLag + 2)
    private var cursor = 0
    private var available = 0
    private var phase = 0
    private var dc = 0.0
    private val filter = DoubleArray(4)
    private val coefficient = 1 - exp(-2 * PI * 3200 / sampleRate)
    private var envelope = 0.0
    private var lastAttack = -500L
    private var quietHops = 5
    private var background = 0.0
    private var tracked = 0.0
    private var linePower = 0.0
    private var lineCheckedAt = 0L

    fun analyze(pcm: ShortArray, count: Int, now: Long, bass: Boolean): Frame {
        var power = 0.0
        var bits = 0
        for (i in 0 until count) {
            val sample = pcm[i].toInt()
            bits = bits or sample
            var value = sample / 32768.0
            dc += .001 * (value - dc)
            value -= dc
            // Cascaded low passes before decimation; retain the bass fundamental.
            for (p in filter.indices) {
                filter[p] += coefficient * (value - filter[p])
                value = filter[p]
            }
            power += value * value
            if (++phase == 4) {
                phase = 0
                samples[cursor] = value
                samples[cursor + size] = value
                if (++cursor == size) cursor = 0
                if (available < size) available++
            }
        }
        // Digital silence is silence even while the DC blocker is settling.
        val rms = if (bits == 0) 0.0 else sqrt(power / count)
        val previous = tracked
        tracked = 0.0 // Only a new, validated measurement can extend a lock.
        background = min(background, rms)
        val onset = max(OPEN, background * 1.7)
        val attack = rms >= onset && now - lastAttack > 155 && (quietHops >= 3 || rms > envelope * 2.25)
        if (attack) lastAttack = now
        val sustaining = previous > 0.0 && rms >= RELEASE
        quietHops = if (!sustaining && rms < onset) quietHops + 1 else 0
        envelope += (rms - envelope) * if (rms > envelope) .48 else .16
        if (!sustaining && rms < OPEN) {
            if (bits == 0 || quietHops >= 3) available = 0
            return Frame(now, Signal.Quiet)
        }
        // Probe stationary background at 10 Hz. A rise or a ringing string
        // still gets every hop, and a quieter room cannot lock us out.
        if (!sustaining && rms < onset && quietHops % 5 != 0) return Frame(now, Signal.Quiet)
        val limit = if (bass) longLag else shortLag
        val window = 2 * limit
        if (available < limit + window + 1) return Frame(now, Signal.Weak, attack = attack)
        val start = cursor + size - window
        var cumulative = 0.0
        for (lag in 1..limit + 1) {
            var delta = 0.0
            for (i in start until start + window) {
                val d = samples[i] - samples[i - lag]
                delta += d * d
            }
            difference[lag] = delta
            cumulative += delta
            normalized[lag] = if (cumulative > 0) delta * lag / cumulative else 1.0
        }
        fun rejected() = Frame(now, when {
            rms < onset -> Signal.Quiet
            rms < MIXED_LEVEL -> Signal.Weak
            else -> Signal.Mixed
        }, attack = attack)
        val minLag = (rate / 1550).toInt()
        var period = minLag
        while (period <= limit && normalized[period] > .13) period++
        if (period > limit) {
            // Learn low ambient levels only from aperiodic windows, never
            // from the attack transient or the tail of a tracked note.
            if (!sustaining && now - lastAttack > 200 && rms < MIXED_LEVEL) {
                background += .25 * (rms - background)
            }
            return rejected()
        }
        while (period < limit && normalized[period + 1] < normalized[period]) period++
        if (period == limit && normalized[period + 1] < normalized[period]) return rejected()
        // A strong second/third partial can create an early dip. Only prefer a
        // longer period when its valley is materially better, not just rounder.
        for (multiple in 2..3) {
            val center = multiple * period
            if (center > limit) break
            var best = center
            for (p in center - 2..min(center + 2, limit)) {
                if (normalized[p] < normalized[best]) best = p
            }
            if (normalized[period] > .025 && normalized[best] < normalized[period] * .28) {
                period = best
                break
            }
        }
        val left = difference[period - 1]
        val right = difference[period + 1]
        val curvature = left + right - 2 * difference[period]
        if (curvature <= 0) return rejected()
        val refined = period + (.5 * (left - right) / curvature).coerceIn(-.5, .5)
        val frequency = rate / refined
        if (frequency !in 26.0..1550.0) return rejected()
        if (rms < OPEN && abs(frequency - previous) > .04 * previous) return rejected()
        // A loud old cycle can dominate the long bass window after muting.
        // Require the newest hop itself to agree with the measured period.
        var residual = 0.0
        var recentPower = 0.0
        for (i in start + window - min(window, count / 4) until start + window) {
            val x = samples[i]
            val d = x - samples[i - period]
            residual += d * d
            recentPower += x * x
        }
        if (residual > .6 * recentPower) return rejected()
        // Reject accidental common periods of two notes lacking a fundamental.
        // Project whole cycles to prevent spectral leakage from strong partials.
        val length = (floor(window / refined) * refined).roundToInt()
        val factor = 2 * cos(2 * PI / refined)
        var prev = 0.0
        var prev2 = 0.0
        var energy = 0.0
        for (i in start + window - length until start + window) {
            val x = samples[i]
            val next = x + factor * prev - prev2
            prev2 = prev
            prev = next
            energy += x * x
        }
        val fundamental = 2 * (prev * prev + prev2 * prev2 - factor * prev * prev2)
        if (fundamental < .027 * length * energy) return rejected()
        // Require immediate evidence of decay to acquire a mains-frequency
        // note. Once locked, measure the slower tail over a longer interval.
        if (abs(frequency - 50) < .25 || abs(frequency - 60) < .25 ||
            abs(frequency - 100) < .25 || abs(frequency - 120) < .25) {
            val acquiring = attack || linePower == 0.0 || abs(frequency - previous) >= .5
            if (acquiring || now - lineCheckedAt >= 240) {
                val reference = if (acquiring) {
                    val delay = (floor(limit / refined) * refined).roundToInt()
                    var earlier = 0.0
                    for (i in start + window - length - delay until start + window - delay) {
                        val x = samples[i]
                        earlier += x * x
                    }
                    earlier / length
                } else linePower
                if (energy >= .98 * reference * length) return Frame(now, Signal.Quiet, attack = attack)
                linePower = energy / length
                lineCheckedAt = now
            }
        } else linePower = 0.0
        tracked = frequency
        return Frame(now, Signal.Pitch, frequency, attack, 1 - normalized[period])
    }

    private companion object {
        // Filtered PCM16 RMS, in units of one quantization step.
        const val OPEN = 4.0 / 32768
        const val RELEASE = 1.5 / 32768
        const val MIXED_LEVEL = .0013
    }
}
