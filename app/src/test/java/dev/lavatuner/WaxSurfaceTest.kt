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
        val body = WaxParcel(.48f, .21f, .43f)
        val lobe = body.lobe
        lobe.place(circle, .117f, -.72f, body.width, body.height, -39f, 3.2f, body.depth, 1f)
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
        val ramp = IntArray(32*32) { 60 + 4 * (it % 32) + 2 * (it / 32) }
        val scan = WaxSurface(row.size, 1, WaxLight(ramp, 32))
        val bodies = arrayOf(body)
        val contacts = WaxContacts(bodies)
        val step = 1f / row.size
        val start = -.5f + step / 2
        var sawFractionalRim = false
        for (y in listOf(-.78f, -.72f, -.66f)) {
            row.clear()
            lobe.deposit(row, start, y, step)
            scan.shade(bodies, contacts, 1, core, 0f, -.5f, y - step / 2)
            val left = row.height.indexOfFirst { it > 0f }
            val right = row.height.indexOfLast { it > 0f }
            assertTrue(left >= 0 && right > left)
            for (i in listOf(left - 1, left, (left + right) / 2, right, right + 1)) {
                val x = start + i * step
                val h = height(x, y)
                assertEquals(row.height[i], h, .01f * step)
                val nx = (height(x-step, y) - height(x+step, y)) / (2 * step)
                val ny = (height(x, y-step) - height(x, y+step)) / (2 * step)
                assertEquals(row.nx[i], nx, .001f)
                assertEquals(row.ny[i], ny, .001f)

                val opacity = (.5f + h / (step * (abs(nx) + abs(ny)))).coerceIn(0f, 1f)
                val pixel = scan.pixels[i]
                val alpha = pixel ushr 24
                assertEquals(opacity * 255f, alpha.toFloat(), 1f)
                if (alpha in 1..254) sawFractionalRim = true
                if (alpha > 0) {
                    val aspect = min(1f, contacts.halfGap / data[j+10])
                    val z2 = 2f * max(0f, h) / (data[j+10] * aspect * aspect)
                    val inv = 1f / max(.035f, nx*nx + ny*ny + z2)
                    val scale = 32 * STUDIO_SCALE * sqrt(inv)
                    val roll = max(0f, 1f - 2.4f * z2 * inv)
                    val fromRamp = 60f + 4f * (15.5f + nx*scale) + 2f * (15.5f + ny*scale)
                    assertEquals(fromRamp - roll*roll * STUDIO_RIM_SHADE, (pixel and 255).toFloat(), 1f)
                }
            }
        }
        assertTrue(sawFractionalRim)
    }

    @Test fun aTouchingPairGrowsOneOpaqueWaistThatPinchesOffContinuouslyAtBothSizes() {
        val a = WaxParcel(.14f, .14f, .30f)
        val b = WaxParcel(.14f, .14f, .88f)
        val bodies = arrayOf(a, b)
        val contacts = WaxContacts(bodies)
        for (size in listOf(DEFAULT_BLOB_SIZE, BLOB_SIZES.last)) {
            val diameter = .14f * 1.072f * size / 100f
            var previous = Int.MAX_VALUE
            var widest = 0
            for (step in 0..10) {
                val distance = diameter * (1f + step * .02f)
                a.lobe.place(circle, -distance/2, 0f, diameter, diameter, 0f, 0f, a.depth, 0f)
                b.lobe.place(circle, distance/2, 0f, diameter, diameter, 0f, 0f, b.depth, 0f)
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

    @Test fun shallowGlassFlattensTheProfileOfWideWaxWithoutShrinkingItsSilhouette() {
        val b = WaxParcel(.98f, .68f, .5f)
        val bodies = arrayOf(b)
        val contacts = WaxContacts(bodies, TANK_DEPTHS.first)
        b.lobe.place(circle, 0f, 0f, b.width, b.height, 0f, 0f, b.depth, 0f)
        val scan = WaxSurface(1001, 1, WaxLight(IntArray(32*32) { 170 }, 32))
        val top = -.5f / scan.width
        scan.shade(bodies, contacts, 1, core, 0f, -.5f, top)
        val shallow = scan.pixels.copyOf()
        contacts.configure(TANK_DEPTHS.last)
        scan.shade(bodies, contacts, 1, core, 0f, -.5f, top)
        val deep = scan.pixels

        for (i in deep.indices) assertEquals(shallow[i] ushr 24, deep[i] ushr 24)
        assertEquals(170, shallow[500] and 255)
        assertEquals(170, deep[500] and 255)
        assertEquals(255, shallow[975] ushr 24)
        assertTrue((shallow[975] and 255) - (deep[975] and 255) >= 8)
    }

    @Test fun buriedBeadLeavesNoInternalRingButACloserDepthKeepsItsOwnRim() {
        val base = WaxParcel(.68f, .68f, .12f)
        val bead = WaxParcel(.12f, .12f, .20f)
        val foreground = WaxParcel(.12f, .12f, .94f)
        val bodies = arrayOf(base, bead, foreground)
        val contacts = WaxContacts(bodies, TANK_DEPTHS.last)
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

    @Test fun shallowGlassJoinsLayersThatDeepGlassKeepsApartUntilConvergence() {
        val bodies = arrayOf(WaxParcel(.28f, .28f, .04f), WaxParcel(.28f, .28f, .95f))
        val contacts = WaxContacts(bodies, TANK_DEPTHS.last)
        for ((i, b) in bodies.withIndex()) {
            b.lobe.place(circle, if (i == 0) -.145f else .145f, 0f, b.width, b.height, 0f, 0f, b.depth, 0f)
        }
        surface.shade(bodies, contacts, 2, core, 0f, -.5f, -.5f)
        assertEquals(0, surface.pixels[n*n/2] ushr 24)
        surface.shade(bodies, contacts, 2, core, .22f, -.5f, -.5f)
        val waist = surface.pixels[n*n/2]
        assertEquals(255, waist ushr 24)
        assertEquals(170, waist and 255)

        contacts.configure(TANK_DEPTHS.first)
        surface.shade(bodies, contacts, 2, core, 0f, -.5f, -.5f)
        assertEquals(255, surface.pixels[n*n/2] ushr 24)
        assertEquals(170, surface.pixels[n*n/2] and 255)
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

    @Test fun theCenteredWaxKeepsItsTankDepthAsItLocks() {
        val bodies = emptyArray<WaxParcel>()
        val scan = WaxSurface(1001, 1, WaxLight(IntArray(32*32) { 170 }, 32))
        val top = -.5f / scan.width
        val contacts = WaxContacts(bodies, Options().tankDepth)
        core.place(circle, 0f, 0f, .6f, .6f, 0f, 0f, .61f, 0f)
        val rim = 785

        scan.shade(bodies, contacts, 0, core, .65f, -.5f, top)
        val gathering = scan.pixels.copyOf()
        scan.shade(bodies, contacts, 0, core, 1f, -.5f, top)
        val locked = scan.pixels.copyOf()
        assertArrayEquals(gathering, locked)

        contacts.configure(TANK_DEPTHS.last)
        scan.shade(bodies, contacts, 0, core, 1f, -.5f, top)
        for (i in locked.indices) assertEquals(locked[i] ushr 24, scan.pixels[i] ushr 24)
        assertEquals(255, locked[rim] ushr 24)
        assertTrue((locked[rim] and 255) - (scan.pixels[rim] and 255) >= 8)
    }

    @Test fun coloredRimsKeepTheirCoverageAndCompositeEveryChannelOverTheRearPlane() {
        val front = WaxParcel(.25f, .25f, .95f)
        val rear = WaxParcel(.76f, .76f, .04f)
        for (b in arrayOf(front, rear)) b.lobe.place(circle, 0f, 0f, b.width, b.height, 0f, 0f, b.depth, 0f)
        val scan = WaxSurface(n, 1, WaxLight(IntArray(32*32) { 170 }, 32))
        val stage = FrostedStage(1, 1, intArrayOf(0xff282828.toInt()))
        fun render(material: LavaMaterial, vararg bodies: WaxParcel): IntArray {
            scan.shade(bodies, WaxContacts(bodies, TANK_DEPTHS.last), bodies.size, core, 0f,
                -.5f, -.5f / n, material, frost = stage)
            return scan.pixels.copyOf()
        }
        val classic = render(LavaMaterial.Classic, front)
        val rim = classic.indexOfFirst { it ushr 24 in 30..225 }
        assertTrue(rim >= 0)
        val alpha = classic[rim] ushr 24
        for (material in LavaMaterial.entries) {
            val face = render(material, front)
            for (i in face.indices) assertEquals(classic[i] ushr 24, face[i] ushr 24)
            val a = face[rim]
            val b = render(material, rear)[rim]
            val joined = render(material, front, rear)[rim]
            assertEquals(255, joined ushr 24)
            for (shift in 0..16 step 8) {
                val expected = ((a ushr shift and 255) * alpha + (b ushr shift and 255) * (255 - alpha)) / 255f
                assertEquals(expected, (joined ushr shift and 255).toFloat(), .51f)
            }
        }
    }

    @Test fun onlyFrostPicksUpBroadStageTonesAndItNeverDimsTheEmission() {
        val scan = WaxSurface(40, 80, WaxLight(IntArray(32*32) { 170 }, 32))
        val stage = FrostedStage(1, 2, intArrayOf(0xff181818.toInt(), 0xff646464.toInt()))
        val bodies = emptyArray<WaxParcel>()
        val contacts = WaxContacts(bodies)
        core.place(circle, 0f, 0f, .6f, .6f, 0f, 0f, .6f, 0f)
        fun pole(row: Int, material: LavaMaterial): Int {
            scan.shade(bodies, contacts, 0, core, 1f, -20.5f/40, -(row + .5f)/40,
                material, tint = 0x67cc8c, frost = stage)
            return scan.pixels[row*40 + 20]
        }
        for (material in listOf(LavaMaterial.Subsurface, LavaMaterial.Polyethylene, LavaMaterial.Emissive)) {
            assertEquals(pole(10, material), pole(70, material))
        }
        val emission = pole(10, LavaMaterial.Emissive)
        val dark = pole(10, LavaMaterial.FrostedGlass)
        val middle = pole(39, LavaMaterial.FrostedGlass)
        val light = pole(70, LavaMaterial.FrostedGlass)
        assertEquals(255, dark ushr 24)
        for (shift in 0..16 step 8) assertTrue((dark ushr shift and 255) >= (emission ushr shift and 255))
        assertTrue((dark and 255) + 10 < (middle and 255))
        assertTrue((middle and 255) + 10 < (light and 255))
        assertTrue((dark ushr 8 and 255) > (dark ushr 16 and 255))
    }

    @Test fun thinnerBacklitWaxBrightensButStaysOpaque() {
        val bodies = emptyArray<WaxParcel>()
        val contacts = WaxContacts(bodies, TANK_DEPTHS.last)
        core.place(circle, 0f, 0f, .6f, .6f, 0f, 0f, .6f, 0f)
        surface.shade(bodies, contacts, 0, core, 1f, -.5f, -.5f, LavaMaterial.Subsurface)
        val center = n*n/2
        val deep = surface.pixels[center]
        val lit = surface.pixels[center - 60*n]
        val shadow = surface.pixels[center + 60*n]
        assertEquals(255, lit ushr 24)
        assertTrue((lit ushr 16 and 255) > (shadow ushr 16 and 255) + 30)
        contacts.configure(TANK_DEPTHS.first)
        surface.shade(bodies, contacts, 0, core, 1f, -.5f, -.5f, LavaMaterial.Subsurface)
        val shallow = surface.pixels[center]
        assertEquals(255, shallow ushr 24)
        assertTrue((shallow ushr 16 and 255) > (deep ushr 16 and 255) + 10)
    }

    @Test fun polyethyleneStaysMilkyWhiteAcrossPitchColors() {
        val scan = WaxSurface(40, 40, WaxLight(IntArray(32*32) { 170 }, 32))
        val bodies = emptyArray<WaxParcel>()
        val contacts = WaxContacts(bodies)
        core.place(circle, 0f, 0f, .6f, .6f, 0f, 0f, .6f, 0f)
        fun pole(tint: Int): Int {
            scan.shade(bodies, contacts, 0, core, 1f, -.5f, -.5f, LavaMaterial.Polyethylene, tint)
            return scan.pixels[20*40 + 20]
        }
        val red = pole(0xf44255)
        assertEquals(red, pole(0x67cc8c))
        assertEquals(255, red ushr 24)
        val gray = red and 255
        assertTrue(gray in 190..245)
        assertEquals(gray * 0x010101, red and 0xffffff)
    }

    @Test fun machiningBreaksUpHighlightsWithoutShimmerInTheTinyGlassCopy() {
        val bodies = emptyArray<WaxParcel>()
        val contacts = WaxContacts(bodies)
        fun variation(width: Int): Int {
            val scan = WaxSurface(width, 1, WaxLight(IntArray(32*32) { 240 }, 32))
            val values = (0..15).map {
                val y = it / 1000f
                core.place(circle, 0f, y, .6f, .6f, 0f, 0f, .6f, 0f)
                scan.shade(bodies, contacts, 0, core, 1f, -.5f - .5f/width, y - .5f/width,
                    LavaMaterial.Polyethylene)
                scan.pixels[width/2] and 255
            }
            return values.max() - values.min()
        }
        assertEquals(0, variation(20))
        assertTrue(variation(960) > 5)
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
