package dev.lavatuner

import kotlin.math.*

internal const val ISOLATED = .94f
private const val CONTACT_DEPTH = .62f

internal fun smooth(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t*t*(3f - 2f*t)
}

internal open class WaxParcel(val width: Float, val height: Float, val depth: Float) {
    var x = 0f
    var y = 0f
    var dx = 0f
    var dy = 0f
    var spin = 0f
    var strain = 0f
    val perspective = .988f + .012f * depth
    val lobe = WaxLobe()

    fun place(contour: WaxContour, time: Float, pull: Float, scale: Float) {
        // Contract along the original ray. Neither the center nor the local
        // axes acquire any angular velocity from tuning or releasing a note.
        val free = max(0f, 1f - pull / ISOLATED)
        // Large plumes must drain into the dial too. Transfer the extra
        // volume as they travel, rather than covering the whole screen until lock.
        val projected = scale - max(0f, scale - 1f) * (1f - free)
        val size = projected * perspective * free * (1f + .55f * (1f - free))
        lobe.place(contour, x * free, y * free, width * size / (1 + strain),
            height * size * (1 + strain), spin, time, depth, 1f)
    }

    fun radius(nx: Float, ny: Float, scale: Float): Float {
        val angle = spin * (PI / 180).toFloat()
        val c = cos(angle)
        val s = sin(angle)
        val stretch = 1f + strain
        val u = (nx*c + ny*s) * stretch / width
        val v = (ny*c - nx*s) / (height * stretch)
        return .5f * perspective * scale / sqrt(u*u + v*v)
    }

    fun wrap(above: Float, below: Float, scale: Float): Boolean {
        // Include the entire support of the liquid field, not just its zero
        // contour. Once outside, no visible neck depends on this parcel.
        val angle = spin * (PI / 180).toFloat()
        val edge = .9f * scale * (width * abs(sin(angle)) / (1 + strain) +
            height * abs(cos(angle)) * (1 + strain)) + .025f
        if (y >= -above - edge && y <= below + edge) return false
        y = if (y < 0f) below + edge else -above - edge
        return true
    }
}

internal class WaxContacts(private val bodies: Array<out WaxParcel>, depth: Int = DEFAULT_TANK_DEPTH) {
    val order = bodies.indices.sortedByDescending { bodies[it].depth }.toIntArray()
    val deepestSplit = splitAt(1f)
    var planeBreak = order.size
        private set
    var halfGap = 0f
        private set

    init {
        configure(depth)
    }

    fun configure(depth: Int) {
        val fraction = (depth - TANK_DEPTHS.first).toFloat() / (TANK_DEPTHS.last - TANK_DEPTHS.first)
        halfGap = .043f + .337f * fraction * fraction
        planeBreak = if (fraction <= CONTACT_DEPTH) order.size else splitAt(fraction)
    }

    private fun splitAt(fraction: Float): Int {
        val first = order.firstOrNull() ?: return 0
        val front = bodies[first].depth
        for (k in 1 until order.size) {
            if ((front - bodies[order[k]].depth) * fraction > CONTACT_DEPTH) return k
        }
        return order.size
    }

    fun step(count: Int, scale: Float, dt: Float) {
        for (i in order.indices) {
            if (order[i] >= count) continue
            val a = bodies[order[i]]
            val end = if (i < planeBreak) planeBreak else order.size
            for (j in i + 1 until end) {
                if (order[j] < count) flow(a, bodies[order[j]], scale, dt)
            }
        }
    }

    private fun flow(a: WaxParcel, b: WaxParcel, scale: Float, dt: Float) {
        val x = b.x - a.x
        val y = b.y - a.y
        val distance = sqrt(x*x + y*y)
        if (distance == 0f) return // no preferred normal at coincidence
        val nx = x / distance
        val ny = y / distance
        val ra = a.radius(nx, ny, scale)
        val rb = b.radius(nx, ny, scale)
        val radius = min(ra, rb)
        val gap = (distance - ra - rb) / radius
        if (gap >= .28f) return

        val speed = (b.dx - a.dx)*nx + (b.dy - a.dy)*ny
        val wet = smooth((.28f - gap) / .48f)
        // Drain the film between approaching lobes. In deep compression the
        // displaced liquid rolls sideways. Leave tangential flow and opening
        // velocities alone so even weak convection can pull a mass apart.
        val closing = max(0f, -speed)
        val roll = smooth((-gap - .15f) / .9f)
        val tension = min(.025f, radius * .22f) * (1f - roll)
        val normal = 1.45f * closing - if (speed <= 0f) tension else 0f
        val slip = closing * roll * 1.35f
        val ix = (nx*normal - ny*slip) * wet * dt
        val iy = (ny*normal + nx*slip) * wet * dt
        val areaA = a.width * a.height
        val areaB = b.width * b.height
        val shareA = areaB / (areaA + areaB)
        val shareB = 1f - shareA
        a.dx -= ix * shareA
        a.dy -= iy * shareA
        b.dx += ix * shareB
        b.dy += iy * shareB
    }
}
