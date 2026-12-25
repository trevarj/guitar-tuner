package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class WaxQualityTest {
    private val quality = WaxQuality(DEFAULT_BLOB_COUNT, DEFAULT_BLOB_SIZE)
    private fun width(pull: Float = 0f) = quality.columns(pull, 1080f, 2.2f)
    private fun frames(n: Int, costMs: Int, pull: Float = 0f, fps: Int = 60) {
        repeat(n) { quality.record(pull, costMs * 1_000_000L, 1f / fps) }
    }

    @Test fun sustainedHeadroomSharpensWaxButOneHitchDoesNotResizeIt() {
        val start = width()
        frames(15, 2)
        assertEquals(start, width())
        frames(150, 3)
        val sharper = width()
        assertTrue(sharper > 224)
        frames(1, 25, fps = 30)
        assertEquals(sharper, width())
        frames(5, 12)
        assertTrue(width() < sharper)
    }

    @Test fun theSharperGridResolvesTheGapBetweenTwoNearlyTouchingDepths() {
        val circle = WaxContour { u, v -> hypot(u - .5f, v - .5f) <= 1f / 2.36f }
        val bodies = arrayOf(WaxParcel(.2f, .2f, .1f), WaxParcel(.2f, .2f, .9f))
        val contacts = WaxContacts(bodies, TANK_DEPTHS.last)
        for ((i, b) in bodies.withIndex()) {
            // A four-pixel sliver of background on a 1080px display.
            b.lobe.place(circle, if (i == 0) -.102f else .102f, 0f, b.width, b.height, 0f, 0f, b.depth, 0f)
        }
        fun gapAlpha(): Int {
            val n = width()
            val surface = WaxSurface(n, 1, WaxLight(IntArray(32*32) { 170 }, 32))
            surface.shade(bodies, contacts, 2, WaxLobe(), 0f, -.5f, -.5f / n)
            return surface.pixels[n / 2] ushr 24
        }
        val initial = gapAlpha()
        frames(480, 2)
        assertTrue(gapAlpha() < initial / 4)
    }

    @Test fun missedFrameDeadlinesOverrideFastCpuSamplesAndRecoverSlowly() {
        val start = width()
        frames(5, 2, fps = 30)
        val reduced = width()
        assertTrue(reduced < start)
        frames(20, 2, fps = 120)
        assertTrue(width() <= reduced)
        frames(120, 2, fps = 120)
        assertTrue(width() > reduced)
    }

    @Test fun aLongLockAndPartialPullCannotOverloadTheReturningLargePlumes() {
        frames(240, 2)
        val smallScene = width()
        quality.configure(BLOB_COUNTS.last, BLOB_SIZES.last)
        val loaded = width()
        assertTrue(loaded < smallScene)
        val untrainedCore = width(1f)
        frames(240, 2, pull = 1f)
        assertTrue(width(1f) > untrainedCore)
        frames(180, 2, pull = .7f)
        assertEquals(loaded, width())
        frames(120, 3, pull = .15f)
        assertTrue(width() > loaded)
    }

    @Test fun limitsSamplingToTheViewportAndBoundsBothBitmapDimensions() {
        frames(900, 1)
        assertTrue(width() in 225..512)
        assertEquals(280, quality.columns(0f, 280f, 2f))
        assertTrue(quality.columns(0f, 750f, 5f) * 5 <= 1200)
        frames(90, 20)
        val minimum = width()
        assertTrue(minimum > 0)
        frames(90, 20)
        assertEquals(minimum, width())
    }
}
