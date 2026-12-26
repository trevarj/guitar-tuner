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
internal const val CUTS_PER_WIDTH = 140f
internal const val CUT_SKEW = .18f

internal fun machiningContrast(width: Float) = .48f * smooth((width / CUTS_PER_WIDTH - 2f) * .5f)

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

private fun bilinear(image: IntArray, top: Int, bottom: Int, right: Int, tx: Float, ty: Float): Float {
    val a = image[top] and 255
    val b = image[bottom] and 255
    val upper = a + tx * ((image[top + right] and 255) - a)
    val lower = b + tx * ((image[bottom + right] and 255) - b)
    return upper + ty * (lower - upper)
}

internal class FrostedStage(val width: Int, val height: Int, val pixels: IntArray) {
    fun tone(u: Float, v: Float): Float {
        val x = (u * width - .5f).coerceIn(0f, width - 1f)
        val y = (v * height - .5f).coerceIn(0f, height - 1f)
        val i = x.toInt()
        val j = y.toInt()
        val top = j * width + i
        val bottom = if (j + 1 < height) top + width else top
        return bilinear(pixels, top, bottom, if (i + 1 < width) 1 else 0, x - i, y - j) / 255f
    }
}

/** Use the original Blender sphere as a material capture: the key, rim and
 * bounce strips move continuously with the normal, not with a sprite's spin.
 */
internal class WaxLight(private val image: IntArray, private val side: Int) {
    private val center = (side - 1) * .5f
    private val scale = side * STUDIO_SCALE // stay inside the sphere's irregular alpha rim

    private fun studio(u: Float, v: Float): Float {
        val i = u.toInt()
        val j = v.toInt()
        val top = j*side + i
        return bilinear(image, top, top + side, 1, u - i, v - j)
    }

    fun reflection(nx: Float, ny: Float) = studio(center + nx*scale, center + ny*scale) / 255f

    fun sample(x: Float, y: Float, zSquared: Float): Int {
        val inv = 1f / max(.035f, x*x + y*y + zSquared)
        val factor = scale * sqrt(inv)
        val gray = studio(center + x*factor, center + y*factor)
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
    private val step = 1f / width
    private val cuts = machiningContrast(width.toFloat())
    private var material = LavaMaterial.Classic
    private var red = 0f
    private var green = 0f
    private var blue = 0f
    private var frost: FrostedStage? = null
    private var inverseAspect = 1f
    private var cutOrigin = 0f

    fun shade(bodies: Array<out WaxParcel>, contacts: WaxContacts, count: Int,
              core: WaxLobe, pull: Float, left: Float, top: Float,
              material: LavaMaterial = LavaMaterial.Classic, tint: Int = 0xf44255,
              frost: FrostedStage? = null, aspect: Float = height.toFloat() / width) {
        this.material = material
        if (material != LavaMaterial.Classic) {
            red = ((tint ushr 16) and 255) / 255f
            green = ((tint ushr 8) and 255) / 255f
            blue = (tint and 255) / 255f
        }
        this.frost = frost
        if (material == LavaMaterial.FrostedGlass) inverseAspect = 1f / aspect
        if (material == LavaMaterial.Polyethylene) cutOrigin = top + CUT_SKEW * left
        val x = left + .5f * step
        val wet = smooth(pull / .44f)
        val halfGap = contacts.halfGap
        val planeBreak = contacts.planeBreak
        val order = contacts.order
        val occluded = if (wet == 0f) pixels else null
        val back = if (wet == 0f) visible else layer
        pixels.fill(0)
        for (j in 0 until height) {
            val viewY = (j + .5f) * step
            val y = top + viewY
            val offset = j * width
            visible.clear()
            for (i in 0 until planeBreak) {
                val k = order[i]
                if (k < count) bodies[k].lobe.deposit(visible, x, y, step)
            }
            if (planeBreak < order.size && count > 0) {
                if (wet == 0f) paint(visible, offset, halfGap, viewY)
                back.clear()
                for (i in planeBreak until order.size) {
                    val k = order[i]
                    if (k < count) bodies[k].lobe.deposit(back, x, y, step, occluded, offset)
                }
                if (back === layer) visible.behind(layer, wet)
            }
            if (pull > 0f) core.deposit(visible, x, y, step)
            paint(visible, offset, halfGap, viewY)
        }
    }

    // Front to back. Composite the fractional coverage at a silhouette, but
    // never evaluate a hidden light sample or shade a joined internal rim.
    private fun paint(row: WaxRow, offset: Int, halfGap: Float, viewY: Float) {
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
            val profile = 2f * max(0f, h) / radius
            var zSquared = profile
            if (radius > halfGap) {
                val aspect = halfGap / radius
                zSquared /= aspect * aspect
            }
            val rgb = if (material == LavaMaterial.Classic) {
                light.sample(nx, ny, zSquared) * 0x010101
            } else {
                illuminate(nx, ny, profile, zSquared, min(radius, halfGap), (i + .5f) * step, viewY)
            }
            val color = if (coverage == 0) rgb else composite(front, coverage, rgb, back)
            pixels[index] = (alpha shl 24) or color
        }
    }

    private fun composite(front: Int, coverage: Int, rgb: Int, back: Float): Int {
        fun channel(shift: Int): Int {
            val a = (front ushr shift) and 255
            val b = (rgb ushr shift) and 255
            return ((a * coverage + b * back) / (coverage + back) + .5f).toInt() shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    private fun color(strength: Float, white: Float, transmitted: Float = 0f): Int {
        fun channel(tint: Float): Int {
            val base = strength * tint + white
            val value = if (transmitted > 0f) sqrt(base * base + transmitted) else base
            return min(255, (255f * value + .5f).toInt())
        }
        return (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }

    private fun illuminate(gx: Float, gy: Float, profile: Float, zSquared: Float, slab: Float,
                           x: Float, y: Float): Int {
        val slope2 = gx*gx + gy*gy
        val inv = 1f / sqrt(max(.035f, slope2 + profile))
        val nx = gx * inv
        val ny = gy * inv
        val key = .5f - .29f*nx - .40f*ny
        val depth = sqrt(min(1f, profile))
        val edge = 1f - depth
        val rim = 1f - zSquared / max(.035f, slope2 + zSquared)
        if (material == LavaMaterial.Subsurface) {
            val through = (.4f + .6f*key) / (1f + depth * (1.15f + 13f*slab))
            return color(.36f + .23f*key + .61f*through, .01f + .49f*through*through + .035f*rim)
        }
        if (material == LavaMaterial.Polyethylene) {
            val strip = smooth((light.reflection(nx, ny) - .64f) / .28f)
            val sheen = max(0f, .72f*depth - .46f*nx - .52f*ny)
            var specular = .155f*strip + .095f*sheen*sheen*sheen*sheen
            if (cuts > 0f && specular > 0f) {
                val phase = (cutOrigin + y + CUT_SKEW*x) * CUTS_PER_WIDTH
                val groove = max(0f, 1f - 3.6f*abs(phase - floor(phase) - .5f))
                specular *= 1f + cuts * (.278f - groove)
            }
            val diffuse = .59f + .185f*key + .095f*depth + .155f*edge*edge + .045f*rim
            val gray = min(255, (255f * (diffuse + specular) + .5f).toInt())
            return gray * 0x010101
        }
        val glow = .79f + .22f*depth + .045f*key - .085f*rim
        val white = .025f + .105f*depth*depth + .018f*key
        if (material == LavaMaterial.Emissive) return color(glow, white)
        val deflect = .8f * slab
        val scene = frost?.tone(x - deflect*nx, (y - deflect*ny) * inverseAspect) ?: 0f
        val scattered = .10f + 1.18f*scene + .095f*edge + .08f*rim + .05f*key
        return color(glow, white, scattered)
    }
}
