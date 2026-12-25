package dev.lavatuner

import org.junit.Assert.*
import org.junit.Test

class WaxContactsTest {
    private val dt = 1f / 60f
    private val maxScale = 1.072f * BLOB_SIZES.last / 100f

    @Test fun coMovingWaxHasNoKickAndWeakDifferentialFlowCanStillPeelItApart() {
        for (size in listOf(DEFAULT_BLOB_SIZE, BLOB_SIZES.last)) {
            val scale = 1.072f * size / 100f
            val a = WaxParcel(.17f, .17f, .18f).apply { x = -.04f; dy = -.06f }
            val b = WaxParcel(.17f, .17f, .38f).apply { x = .04f; dy = -.06f }
            val bodies = arrayOf(a, b)
            val wax = WaxContacts(bodies)
            repeat(240) {
                tick(wax, bodies, scale)
                assertEquals(.08f, b.x - a.x, .00001f)
                assertEquals(-.06f, a.dy, .00001f)
            }
            a.dx = -.08f
            b.dx = .08f
            repeat(300) {
                tick(wax, bodies, scale)
                assertEquals(.16f, b.dx - a.dx, .00001f)
            }
            assertTrue(b.x - a.x > a.width * scale)
        }
    }

    @Test fun depthPassesAndNearMissesDoNotDeflect() {
        assertUndisturbedCrossing(y = 0f, depth = .92f)
        assertUndisturbedCrossing(y = .39f, depth = .18f)
    }

    @Test fun reducingTankDepthLetsOppositeParcelsMakeContact() {
        val a = WaxParcel(.3f, .3f, .04f).apply { x = -.14f; dx = .12f }
        val b = WaxParcel(.3f, .3f, .95f).apply { x = .14f; dx = -.12f }
        val wax = WaxContacts(arrayOf(a, b), TANK_DEPTHS.last)
        wax.step(2, 1f, dt)
        assertEquals(.12f, a.dx, 0f)
        assertEquals(-.12f, b.dx, 0f)

        wax.configure(TANK_DEPTHS.first)
        wax.step(2, 1f, dt)
        assertTrue(a.dx < .12f && b.dx > -.12f)
        assertEquals(0f, a.dx + b.dx, .000001f)
    }

    @Test fun aMiddleParcelCannotChainTheBackIntoTheFrontLayer() {
        val back = WaxParcel(.2f, .2f, .04f).apply { x = -.18f; dx = .12f }
        val middle = WaxParcel(.2f, .2f, .42f)
        val front = WaxParcel(.2f, .2f, .95f).apply { x = .18f; dx = -.12f }
        val wax = WaxContacts(arrayOf(back, middle, front), TANK_DEPTHS.last)

        wax.step(2, 1f, dt)
        assertEquals(.12f, back.dx, 0f)
        assertEquals(0f, middle.dx, 0f)

        wax.step(3, 1f, dt)
        assertEquals(.12f, back.dx, 0f)
        assertTrue(middle.dx < 0f)
        assertTrue(front.dx > -.12f)
        assertEquals(0f, middle.dx + front.dx + .12f, .000001f)
    }

    @Test fun theThirdLobeCanJoinWithoutStealingOrBreakingTheFirstContact() {
        val a = WaxParcel(.2f, .2f, .1f).apply { x = -.18f; dx = .12f }
        val b = WaxParcel(.2f, .2f, .2f)
        val c = WaxParcel(.2f, .2f, .3f).apply { x = .18f; dx = -.12f }
        val bodies = arrayOf(a, b, c)
        val wax = WaxContacts(bodies)
        wax.step(2, 1f, dt)
        assertTrue(a.dx < .12f && b.dx > 0f)
        assertEquals(-.12f, c.dx, 0f)
        val before = a.dx
        wax.step(3, 1f, dt)
        assertTrue(a.dx < before)
        assertTrue(c.dx > -.12f)
        assertEquals(0f, a.dx + b.dx + c.dx, .000001f)
        val removed = c.dx
        wax.step(2, 1f, dt)
        assertEquals(removed, c.dx, 0f)
    }

    @Test fun contactUsesDisplayedScaleAndRotatedStretchedDiameters() {
        val a = WaxParcel(.34f, .14f, .18f)
        val b = WaxParcel(.34f, .14f, .39f).apply { y = 1.34f; dy = -.1f }
        val wax = WaxContacts(arrayOf(a, b))
        wax.step(2, maxScale, dt)
        assertEquals(0f, a.dy, 0f)
        a.spin = 90f
        b.spin = 90f
        wax.step(2, 1.072f, dt)
        assertEquals(0f, a.dy, 0f)
        a.strain = .25f
        b.strain = .25f
        wax.step(2, maxScale, dt)
        assertEquals(0f, a.dy, 0f)
        a.strain = 0f
        b.strain = 0f
        wax.step(2, maxScale, dt)
        assertTrue(a.dy < 0f && b.dy > -.1f)
    }

    @Test fun circulationWaitsForTheRotatedFieldToClearTheAsymmetricViewport() {
        val a = WaxParcel(.48f, .24f, .20f).apply { spin = 90f; y = -1.92f }
        assertFalse(a.wrap(.90f, 1.26f, maxScale))
        assertEquals(-1.92f, a.y, 0f)
        a.y = -2.95f
        assertTrue(a.wrap(.90f, 1.26f, maxScale))
        assertTrue(a.y > 1.26f + .24f * maxScale)
        assertFalse(a.wrap(.90f, 1.26f, maxScale))
    }

    @Test fun aCapillaryMergePreservesAreaWeightedMomentumAndDissipatesCompression() {
        val a = WaxParcel(.40f, .40f, .18f).apply { y = -.12f; dy = .10f; dx = -.03f }
        val b = WaxParcel(.20f, .20f, .20f).apply { y = .12f; dy = -.24f; dx = .12f }
        val bodies = arrayOf(a, b)
        val wax = WaxContacts(bodies)
        val areaA = a.width * a.height
        val areaB = b.width * b.height
        val px = a.dx * areaA + b.dx * areaB
        val py = a.dy * areaA + b.dy * areaB
        repeat(38) { tick(wax, bodies, 1.072f) }
        assertEquals(px, a.dx * areaA + b.dx * areaB, .00001f)
        assertEquals(py, a.dy * areaA + b.dy * areaB, .00001f)
        val dx = b.dx - a.dx
        val dy = b.dy - a.dy
        assertTrue(dx*dx + dy*dy < .15f*.15f + .34f*.34f)
    }

    private fun assertUndisturbedCrossing(y: Float, depth: Float) {
        val a = WaxParcel(.30f, .30f, .04f).apply { x = -.5f; dx = .25f }
        val b = WaxParcel(.30f, .30f, depth).apply { x = .5f; this.y = y; dx = -.25f }
        val bodies = arrayOf(a, b)
        val wax = WaxContacts(bodies, TANK_DEPTHS.last)
        repeat(240) { tick(wax, bodies, 1.072f) }
        assertEquals(.5f, a.x, .00001f)
        assertEquals(-.5f, b.x, .00001f)
        assertEquals(y, b.y, 0f)
        assertEquals(.25f, a.dx, 0f)
        assertEquals(-.25f, b.dx, 0f)
    }

    private fun tick(wax: WaxContacts, bodies: Array<WaxParcel>, scale: Float) {
        for (b in bodies) {
            b.x += dt * b.dx
            b.y += dt * b.dy
        }
        wax.step(bodies.size, scale, dt)
    }
}
