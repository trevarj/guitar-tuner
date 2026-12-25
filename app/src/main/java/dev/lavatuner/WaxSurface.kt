package dev.lavatuner

import kotlin.math.*

/** Fit the size and curved axes of a baked plate. A smooth fit matters here:
 * taking normals directly from the pixel outline facets the reflected lights.
 */
internal class WaxContour(opaque: (u: Float, v: Float) -> Boolean) {
    val width: Float
    val height: Float
    val bendX: Float
    val bendY: Float

    init {
        fun edge(x: Float, y: Float, dx: Float, dy: Float): Float {
            var lo = 0f
            var hi = 1.18f
            repeat(10) {
                val t = (lo + hi) * .5f
                if (opaque(.5f + (x + t*dx)/2.36f, .5f + (y + t*dy)/2.36f)) lo = t else hi = t
            }
            return lo
        }

        fun midX(y: Float) = .5f * (edge(0f, y, 1f, 0f) - edge(0f, y, -1f, 0f))
        fun midY(x: Float) = .5f * (edge(x, 0f, 0f, 1f) - edge(x, 0f, 0f, -1f))
        width = .5f * (edge(0f, 0f, 1f, 0f) + edge(0f, 0f, -1f, 0f))
        height = .5f * (edge(0f, 0f, 0f, 1f) + edge(0f, 0f, 0f, -1f))
        bendX = (midX(-.7f) + midX(.7f) - 2*midX(0f)).coerceIn(-.15f, .15f)
        bendY = (midY(-.7f) + midY(.7f) - 2*midY(0f)).coerceIn(-.15f, .15f)
    }
}

internal const val LOBE_FLOATS = 12 // three float4 uniforms per lobe
internal const val WAX_BLEND = .94f
internal const val STUDIO_SCALE = .385f
internal const val STUDIO_RIM_SHADE = 22f

/** A bent ellipsoid. Its squared half-height is a paraboloid in local
 * coordinates. Unlike a radial distance, it has a smooth normal at the pole.
 */
internal class WaxLobe {
    var cx = 0f
        private set
    var cy = 0f
        private set
    private var radius = 0f
    private var ux = 0f
    private var uy = 0f
    private var vx = 0f
    private var vy = 0f
    private var bendX = 0f
    private var bendY = 0f
    private var extentX = 0f
    private var extentY = 0f

    fun place(contour: WaxContour, x: Float, y: Float, width: Float, height: Float,
              spin: Float, time: Float, depth: Float, amplitude: Float) {
        cx = x
        cy = y
        val phase = depth * 17f
        val t = time * (.75f + depth * .52f)
        val stretch = 1f + amplitude * (.09f * sin(t * 1.86f + phase) + .035f * cos(t * 1.12f))
        val a = .5f * width * contour.width * stretch
        val b = .5f * height * contour.height / stretch
        radius = min(a, b)
        if (radius == 0f) return
        val bx = contour.bendX + .16f * sin(t * 1.11f + phase)
        val by = contour.bendY + .15f * cos(t * .93f - phase)
        val bend = .27f * amplitude / max(.27f, abs(bx) + abs(by))
        bendX = bx * bend
        bendY = by * bend
        val angle = spin * (PI / 180).toFloat()
        val c = cos(angle)
        val s = sin(angle)
        ux = c / a
        uy = s / a
        vx = -s / b
        vy = c / b
        // Bound both the visible contour and the compact union's support.
        extentX = 1.9f * sqrt(a*a*c*c + b*b*s*s)
        extentY = 1.9f * sqrt(a*a*s*s + b*b*c*c)
    }

    /** The hardware field uses the same support, inverse axes and bend as deposit(). */
    fun pack(data: FloatArray, index: Int) {
        val i = index * LOBE_FLOATS
        data[i] = cx
        data[i+1] = cy
        data[i+2] = extentX
        data[i+3] = extentY
        data[i+4] = ux
        data[i+5] = uy
        data[i+6] = vx
        data[i+7] = vy
        data[i+8] = bendX
        data[i+9] = bendY
        data[i+10] = radius
    }

    fun deposit(row: WaxRow, x: Float, y: Float, step: Float, occluded: IntArray? = null, offset: Int = 0) {
        val py = y - cy
        if (radius == 0f || abs(py) > extentY) return
        val first = max(0, ((cx - extentX - x) / step).toInt())
        val end = min(row.size, ((cx + extentX - x) / step).toInt() + 1)
        if (first >= end) return
        row.first = min(row.first, first)
        row.end = max(row.end, end)
        val px = x + first * step - cx
        var u = ux*px + uy*py
        var v = vx*px + vy*py
        val du = ux * step
        val dv = vx * step
        for (i in first until end) {
            if (occluded == null || occluded[offset+i] ushr 24 != 255) {
                val p = u - bendX*v*v
                val q = v - bendY*u*u
                val d = 1f - p*p - q*q
                if (d > -1.9f) {
                    val gu = radius * (p - 2f*bendY*u*q)
                    val gv = radius * (q - 2f*bendX*v*p)
                    row.add(i, .5f * radius * d, gu*ux + gv*vx, gu*uy + gv*vy, radius)
                }
            }
            u += du
            v += dv
        }
    }
}

/** Union height and its analytic derivatives together. Every lobe in a plane
 * contributes to the same smooth surface before any light is sampled.
 */
internal class WaxRow(val size: Int) {
    val height = FloatArray(size)
    val nx = FloatArray(size)
    val ny = FloatArray(size)
    val radius = FloatArray(size)

    var first = size
    var end = 0

    fun clear() {
        first = size
        end = 0
        height.fill(Float.NEGATIVE_INFINITY)
    }

    fun add(i: Int, h: Float, x: Float, y: Float, r: Float, wet: Float = 1f) {
        val previous = height[i]
        if (previous != Float.NEGATIVE_INFINITY) {
            val blend = WAX_BLEND * min(r, radius[i]) * wet
            val delta = h - previous
            if (delta <= -blend) return
            if (delta < blend) {
                // Compact cubic smooth maximum. Its second derivative goes
                // to zero at both shoulders so the long strip lights don't kink.
                val t = 1f - abs(delta) / blend
                val q = .5f * t*t
                val w = if (delta > 0f) 1f - q else q
                height[i] = max(h, previous) + blend * t*q / 3f
                nx[i] += w * (x - nx[i])
                ny[i] += w * (y - ny[i])
                radius[i] += w * (r - radius[i])
                return
            }
        }
        height[i] = h
        nx[i] = x
        ny[i] = y
        radius[i] = r
    }

    /** Keep the nearer sheet opaque in free flow. As pitch pulls the layers
     * into the same depth, progressively let the lower surface through.
     */
    fun behind(layer: WaxRow, wet: Float) {
        first = min(first, layer.first)
        end = max(end, layer.end)
        for (i in layer.first until layer.end) {
            val other = layer.height[i]
            if (other == Float.NEGATIVE_INFINITY) continue
            val h = height[i]
            val x = nx[i]
            val y = ny[i]
            val r = radius[i]
            add(i, other, layer.nx[i], layer.ny[i], layer.radius[i], wet)
            if (h > 0f && wet < 1f) {
                // Wet the rim first; a hard switch at h == 0 would still cut
                // a line through the reflection during convergence.
                val keep = (1f - wet) * smooth(h / (.7f*r*wet))
                height[i] += keep * (h - height[i])
                nx[i] += keep * (x - nx[i])
                ny[i] += keep * (y - ny[i])
                radius[i] += keep * (r - radius[i])
            }
        }
    }
}

/** Use the original Blender sphere as a material capture: the key, rim and
 * bounce strips move continuously with the normal, not with a sprite's spin.
 */
internal class WaxLight(private val image: IntArray, private val side: Int) {
    private val center = (side - 1) * .5f
    private val scale = side * STUDIO_SCALE // stay inside the sphere's irregular alpha rim

    fun sample(x: Float, y: Float, zSquared: Float): Int {
        val inv = 1f / max(.035f, x*x + y*y + zSquared)
        val factor = scale * sqrt(inv)
        val u = center + x*factor
        val v = center + y*factor
        val i = u.toInt()
        val j = v.toInt()
        val top = j*side + i
        val bottom = top + side
        val tx = u - i
        val a = image[top] and 255
        val b = image[bottom] and 255
        val upper = a + tx * ((image[top+1] and 255) - a)
        val lower = b + tx * ((image[bottom+1] and 255) - b)
        val gray = upper + (v - j) * (lower - upper)
        val roll = max(0f, 1f - 2.4f * zSquared * inv)
        return (gray - roll*roll * STUDIO_RIM_SHADE + .5f).toInt().coerceAtLeast(0)
    }
}

/** One bounded, reusable upload for glass and, without hardware AGSL, the
 * sharp pass. Only two scanlines of field data are needed.
 */
internal class WaxSurface(val width: Int, val height: Int, private val light: WaxLight) {
    val pixels = IntArray(width * height)
    private val visible = WaxRow(width)
    private val layer = WaxRow(width)

    fun shade(bodies: Array<out WaxParcel>, contacts: WaxContacts, count: Int,
              core: WaxLobe, pull: Float, left: Float, top: Float) {
        val step = 1f / width
        val x = left + .5f * step
        val wet = smooth(pull / .44f)
        val halfGap = contacts.halfGap
        val planeBreak = contacts.planeBreak
        val order = contacts.order
        val occluded = if (wet == 0f) pixels else null
        val back = if (wet == 0f) visible else layer
        pixels.fill(0)
        for (j in 0 until height) {
            val y = top + (j + .5f) * step
            val offset = j * width
            visible.clear()
            for (i in 0 until planeBreak) {
                val k = order[i]
                if (k < count) bodies[k].lobe.deposit(visible, x, y, step)
            }
            if (planeBreak < order.size && count > 0) {
                if (wet == 0f) paint(visible, offset, halfGap)
                back.clear()
                for (i in planeBreak until order.size) {
                    val k = order[i]
                    if (k < count) bodies[k].lobe.deposit(back, x, y, step, occluded, offset)
                }
                if (back === layer) visible.behind(layer, wet)
            }
            if (pull > 0f) core.deposit(visible, x, y, step)
            paint(visible, offset, halfGap)
        }
    }

    // Front to back. Composite the fractional coverage at a silhouette, but
    // never evaluate a hidden light sample or shade a joined internal rim.
    private fun paint(row: WaxRow, offset: Int, halfGap: Float) {
        for (i in row.first until row.end) {
            val h = row.height[i]
            if (h == Float.NEGATIVE_INFINITY) continue
            val index = offset + i
            val front = pixels[index]
            val coverage = front ushr 24
            if (coverage == 255) continue
            val nx = row.nx[i]
            val ny = row.ny[i]
            val slope = max(.0001f, abs(nx) + abs(ny))
            val projected = h * width
            if (projected <= -.5f * slope) continue
            val back = if (projected >= .5f * slope) (255 - coverage).toFloat()
                else (.5f + projected / slope) * (255 - coverage)
            val alpha = coverage + (back + .5f).toInt()
            if (alpha == coverage) continue
            val radius = row.radius[i]
            var zSquared = 2f * max(0f, h) / radius
            if (radius > halfGap) {
                val aspect = halfGap / radius
                zSquared /= aspect * aspect
            }
            var gray = light.sample(nx, ny, zSquared)
            if (coverage > 0) {
                gray = (((front and 255) * coverage + gray * back) / (coverage + back) + .5f).toInt()
            }
            pixels[index] = (alpha shl 24) or (gray * 0x010101)
        }
    }
}
