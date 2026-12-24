package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class WaxSurfaceTest {
    private val circle = WaxContour { u, v -> hypot(u - .5f, v - .5f) <= 1f / 2.36f }
    private val core = WaxLobe()
    private val n = 241
    // Uniform studio illumination isolates shading due to the outer rolled rim.
    private val surface = WaxSurface(n, n, WaxLight(IntArray(32*32) { 170 }, 32))

    @Test fun rotatedEllipsoidHasTheExpectedSilhouetteAboveAndBelowThePole() {
        val row = WaxRow(81)
        val lobe = WaxLobe()
        for (spin in listOf(0f, 48f, 90f, -133f)) {
            lobe.place(circle, -.1f, .2f, .6f, .3f, spin, 0f, .4f, 0f)
            val radians = spin * (PI / 180).toFloat()
            val c = cos(radians)
            val s = sin(radians)
            for (y in listOf(-.24f, -.01f, 0f, .01f, .24f)) {
                row.clear()
                lobe.deposit(row, -.5f, y + .2f, .01f)
                for (i in row.height.indices) {
                    val x = i * .01f - .4f
                    val relative = hypot((x*c + y*s) / .3f, (y*c - x*s) / .15f)
                    if (abs(relative - 1f) > .003f) assertEquals(relative < 1f, row.height[i] > 0f)
                }
            }
        }
    }

    @Test fun rotatedBentWaxKeepsItsRimAndReflectionsBetweenGlassAndNativePixels() {
        val lobe = WaxLobe()
        lobe.place(circle, .117f, -.72f, .48f, .21f, -39f, 3.2f, .43f, 1f)
        val data = FloatArray(2 * LOBE_FLOATS)
        lobe.pack(data, 1)
        val j = LOBE_FLOATS

        // Reconstruct height from the shader's three vectors, then measure its
        // slope at neighbouring pixels independently of the scanline normal.
        fun height(x: Float, y: Float): Float {
            val dx = x - data[j]
            val dy = y - data[j+1]
            if (abs(dx) > data[j+2] || abs(dy) > data[j+3]) return Float.NEGATIVE_INFINITY
            val u = dx * data[j+4] + dy * data[j+5]
            val v = dx * data[j+6] + dy * data[j+7]
            val p = u - data[j+8] * v*v
            val q = v - data[j+9] * u*u
            return .5f * data[j+10] * (1f - p*p - q*q)
        }

        val row = WaxRow(1080)
        val step = 1f / row.size
        val start = -.5f + step / 2
        for (y in listOf(-.78f, -.72f, -.66f)) {
            row.clear()
            lobe.deposit(row, start, y, step)
            val left = row.height.indexOfFirst { it > 0f }
            val right = row.height.indexOfLast { it > 0f }
            assertTrue(left >= 0 && right > left)
            for (i in listOf(left, (left + right) / 2, right)) {
                val x = start + i * step
                assertEquals(row.height[i], height(x, y), .01f * step)
                val nx = (height(x-step, y) - height(x+step, y)) / (2 * step)
                val ny = (height(x, y-step) - height(x, y+step)) / (2 * step)
                assertEquals(row.nx[i], nx, .001f)
                assertEquals(row.ny[i], ny, .001f)
            }
        }
    }

    @Test fun aTouchingPairGrowsOneOpaqueWaistThatPinchesOffContinuouslyAtBothSizes() {
        val bodies = arrayOf(WaxParcel(.14f, .14f, .2f), WaxParcel(.14f, .14f, .27f))
        val contacts = WaxContacts(bodies)
        for (size in listOf(DEFAULT_BLOB_SIZE, BLOB_SIZES.last)) {
            val diameter = .14f * 1.072f * size / 100f
            var previous = Int.MAX_VALUE
            var widest = 0
            for (step in 0..10) {
                val distance = diameter * (1f + step * .02f)
                bodies[0].lobe.place(circle, -distance/2, 0f, diameter, diameter, 0f, 0f, .2f, 0f)
                bodies[1].lobe.place(circle, distance/2, 0f, diameter, diameter, 0f, 0f, .27f, 0f)
                surface.shade(bodies, contacts, 2, core, 0f, -.5f, -.5f)
                val waist = (0 until n).count { surface.pixels[it*n + n/2] ushr 24 >= 128 }
                if (step == 0) {
                    widest = waist
                    assertTrue(widest > .45f * diameter * n)
                    val center = surface.pixels[n*n/2]
                    assertEquals(255, center ushr 24)
                    assertEquals("no dark internal rim", 170, center and 255)
                }
                assertTrue(waist <= previous)
                if (step == 5) assertTrue(waist in 1 until widest)
                previous = waist
            }
            assertEquals(0, previous)
        }
    }

    @Test fun buriedBeadLeavesNoInternalRingButACloserDepthKeepsItsOwnRim() {
        val base = WaxParcel(.68f, .68f, .12f)
        val bead = WaxParcel(.12f, .12f, .20f)
        val foreground = WaxParcel(.12f, .12f, .78f)
        val bodies = arrayOf(base, bead, foreground)
        val contacts = WaxContacts(bodies)
        for (b in bodies) b.lobe.place(circle, 0f, 0f, b.width, b.height, 0f, 0f, b.depth, 0f)
        surface.shade(bodies, contacts, 1, core, 0f, -.5f, -.5f)
        val single = surface.pixels.copyOf()
        surface.shade(bodies, contacts, 2, core, 0f, -.5f, -.5f)
        assertArrayEquals(single, surface.pixels)
        surface.shade(bodies, contacts, 3, core, 0f, -.5f, -.5f)
        val rim = n*n/2 + (.06f*n).toInt()
        assertTrue((surface.pixels[rim] and 255) < (single[rim] and 255) - 10)
        assertEquals(255, surface.pixels[rim] ushr 24)
        surface.shade(bodies, contacts, 1, core, 0f, -.5f, -.5f)
        assertArrayEquals(single, surface.pixels)
    }

    @Test fun theJoinedSurfaceHasOneContinuousNormalAcrossTheFormerRims() {
        val row = WaxRow(501)
        row.clear()
        for (x in listOf(-.11f, .11f)) {
            val lobe = WaxLobe()
            lobe.place(circle, x, 0f, .38f, .38f, 0f, 0f, .2f, 0f)
            lobe.deposit(row, -.25f, 0f, .001f)
        }
        for (i in 1 until row.size) {
            assertTrue(row.height[i] > 0f)
            assertTrue(abs(row.nx[i] - row.nx[i-1]) < .02f)
        }
        assertEquals(0f, row.nx[row.size/2], .001f)
        assertTrue(row.nx.first() < -.6f && row.nx.last() > .6f)
    }

    @Test fun theAssembledSphereBreathesWithoutMovingItsPoleOrSplitting() {
        val row = WaxRow(201)
        var narrow = row.size
        var wide = 0
        for (i in 0..60) {
            core.place(circle, 0f, 0f, .6f, .6f, 0f, i / 10f, .61f, .29f)
            row.clear()
            core.deposit(row, -.5f, 0f, .005f)
            val left = row.height.indexOfFirst { it > 0f }
            val right = row.height.indexOfLast { it > 0f }
            assertEquals(0f, row.nx[100], .001f)
            assertEquals(0f, row.ny[100], .001f)
            assertTrue(left in 30..50 && right in 150..170)
            assertTrue((left..right).all { row.height[it] > 0f })
            wide = max(wide, right - left)
            narrow = min(narrow, right - left)
        }
        assertTrue(wide - narrow >= 4)
    }
}
