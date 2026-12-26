package dev.lavatuner

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.*

private const val STEP = 1f / 60
private const val BROADEN = 1.072f // projected area ×1.15
private const val GAP_TICKS = 15 // one quarter second, longer than the tuner's Hold
private const val GREEN_FADE = .34f
private const val GREEN_FROM_PULL = .56f
private const val APPROACH_RANGE = 75f
private const val NEAR_PULL = .90f
private const val WAX_TAG = "LavaWax"
private const val RED = 0xf44255
private const val AMBER = 0xefa045
private const val GREEN = 0x67cc8c

val Reading.accent: Color get() = when {
    verified -> Color(0xffc9ffe1)
    !safe -> Color(0xffe6dcef)
    abs(offset ?: 0.0) <= 12 -> Color(0xffffe3ad)
    else -> Color(0xffffd2d4)
}

private fun channel(rgb: Int, shift: Int) = (rgb shr shift) and 255
private fun rgb(r: Float, g: Float, b: Float) =
    (r.roundToInt() shl 16) or (g.roundToInt() shl 8) or b.roundToInt()

/** Visual latch, independent of the tuner's current marker and verification dwell.
 * One step per 60 Hz simulation tick. A held reading can still contain the old note.
 */
internal class LavaMotion {
    private var gap = 0
    private var target = 0f
    private var targetTint = RED
    private var velocity = 0f
    private var green = 0f
    private var r = channel(RED, 16).toFloat()
    private var g = channel(RED, 8).toFloat()
    private var b = channel(RED, 0).toFloat()
    val tint get() = rgb(r, g, b)
    var pull = 0f
        private set

    fun step(reading: Reading, still: Boolean = false) {
        val pitched = reading.heardNote != null && when (reading.cue) {
            Cue.Hold, Cue.Quiet, Cue.Mixed -> false
            else -> true
        }
        if (pitched) {
            gap = 0
            val usable = reading.safe || reading.cue == Cue.Fresh
            val error = abs(reading.offset ?: APPROACH_RANGE.toDouble()).toFloat()
            target = when {
                reading.verified -> 1f
                !usable -> 0f
                else -> NEAR_PULL * smooth((APPROACH_RANGE - error) / (APPROACH_RANGE - 5f))
            }
            val warm = if (usable) smooth((APPROACH_RANGE - error) / (APPROACH_RANGE - 15f)) else 0f
            fun mix(shift: Int) = (1 - warm) * channel(RED, shift) + warm * channel(AMBER, shift)
            targetTint = if (reading.verified) GREEN else rgb(mix(16), mix(8), mix(0))
        } else if (gap < GAP_TICKS) gap++

        val idle = gap >= GAP_TICKS || still && (reading.cue == Cue.Quiet || reading.cue == Cue.Mixed)
        val goal = if (idle) 0f else target
        val verified = !idle && targetTint == GREEN
        if (still) {
            velocity = 0f
            pull = goal
            green = if (verified) 1f else 0f
        } else {
            val force = if (idle) 9f else if (verified) 110f else 85f
            val damping = if (idle) 6f else if (verified) 21f else 17f
            velocity += (force * (goal - pull) - damping * velocity) * STEP
            val next = pull + velocity * STEP
            pull = next.coerceIn(0f, 1f)
            if (next != pull) velocity = 0f
            val fade = if (idle) .8f else GREEN_FADE
            green = (green + (if (verified) STEP else -STEP) / fade).coerceIn(0f, 1f)
        }
        val mix = smooth(green) * smooth((pull - GREEN_FROM_PULL) / (ISOLATED - GREEN_FROM_PULL))
        val color = if (idle) RED else if (verified) AMBER else targetTint
        val rate = if (still) 1f else if (idle) .035f else .10f
        fun level(shift: Int): Float {
            val base = channel(color, shift)
            return base + mix * (channel(GREEN, shift) - base)
        }
        r += rate * (level(16) - r)
        g += rate * (level(8) - g)
        b += rate * (level(0) - b)
    }
}

private class BacklitLava(res: Resources) {
    private val atlas = BitmapFactory.decodeResource(res, R.drawable.black_lava_atlas)
    private val frameWidth = atlas.width / 3
    private val frameHeight = atlas.height / 2
    private val source = Rect()
    private val destination = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var width = 0f
    private var height = 0f
    private var frostAspect = 0f
    private val frostFrames = arrayOfNulls<FrostedBackdrop>(6)

    fun draw(canvas: Canvas, w: Float, h: Float, seconds: Float) {
        if (w != width || h != height) {
            width = w
            height = h
            fit(destination, w, h)
        }
        val phase = phase(seconds)
        val frame = phase.toInt()
        drawFrame(canvas, destination, frame, 255)
        val mix = ((phase - frame) * 255).roundToInt()
        if (mix > 0) drawFrame(canvas, destination, (frame + 1) % 6, mix)
    }

    fun frosted(aspect: Float, seconds: Float): FrostedBackdrop {
        if (frostAspect != aspect) {
            frostAspect = aspect
            frostFrames.fill(null)
        }
        val index = phase(seconds).roundToInt() % frostFrames.size
        frostFrames[index]?.let { return it }
        val bitmap = Bitmap.createBitmap(48, 96, Bitmap.Config.ARGB_8888)
        val w = bitmap.width.toFloat()
        val h = w * aspect
        val bounds = RectF()
        fit(bounds, w, h)
        val canvas = Canvas(bitmap)
        canvas.scale(1f, bitmap.height / h)
        drawFrame(canvas, bounds, index, 255)
        return FrostedBackdrop(bitmap).also { frostFrames[index] = it }
    }

    private fun phase(seconds: Float) = seconds * .6f % 6

    private fun fit(bounds: RectF, w: Float, h: Float) {
        val scale = max(w / frameWidth, h / frameHeight)
        val x = (w - frameWidth * scale) / 2
        val y = (h - frameHeight * scale) / 2
        bounds.set(x, y, w - x, h - y)
    }

    private fun drawFrame(canvas: Canvas, bounds: RectF, index: Int, alpha: Int) {
        val x = index % 3 * frameWidth
        val y = index / 3 * frameHeight
        source.set(x, y, x + frameWidth, y + frameHeight)
        paint.alpha = alpha
        canvas.drawBitmap(atlas, source, bounds, paint)
    }
}

private class FrostedBackdrop(val bitmap: Bitmap) {
    val sample: FrostedStage

    init {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        val scratch = IntArray(pixels.size)
        val kernel = intArrayOf(1, 6, 15, 20, 15, 6, 1)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 32
            for (k in kernel.indices) {
                val column = (x + k - 3).coerceIn(0, w - 1)
                sum += kernel[k] * (pixels[y * w + column] and 255)
            }
            scratch[y * w + x] = sum shr 6
        }
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 32
            for (k in kernel.indices) {
                val row = (y + k - 3).coerceIn(0, h - 1)
                sum += kernel[k] * scratch[row * w + x]
            }
            pixels[y * w + x] = 0xff000000.toInt() or ((sum shr 6) * 0x010101)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        bitmap.setHasAlpha(false)
        sample = FrostedStage(w, h, pixels)
    }
}

private fun Bitmap.contour() = WaxContour { u, v ->
    getPixel((u * width).toInt(), (v * height).toInt()) ushr 24 >= 128
}

private class Body(
    val contour: WaxContour, val home: Float, yFraction: Float, width: Float, height: Float,
    val angle: Float, depth: Float, var heat: Float,
) : WaxParcel(width, height, depth) {
    var strainRate = 0f
    var turns = 0

    init {
        x = home
        y = yFraction * 2.16f
        dx = .025f * sin(depth * 13f)
        dy = -.07f * heat
        spin = angle
    }
}

private const val GLASS_COLUMNS = 20

private class GlassCopy(columns: Int, rows: Int) {
    val diffuse = Bitmap.createBitmap(GLASS_COLUMNS, max(1, rows * GLASS_COLUMNS / columns), Bitmap.Config.ARGB_8888)
    private val glass = Canvas(diffuse)
    private val copy = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    private val target = Rect(0, 0, diffuse.width, diffuse.height)

    fun update(image: Bitmap) = glass.drawBitmap(image, null, target, copy)
}

private class FieldImage(columns: Int, rows: Int, light: WaxLight) {
    val surface = WaxSurface(columns, rows, light)
    val image = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888)
    private val glass = if (columns == GLASS_COLUMNS) null else GlassCopy(columns, rows)
    val diffuse = glass?.diffuse ?: image
    val bounds = RectF()
    var stamp = -1
    var coreDiameter = 0f
    var aspect = 0f

    fun upload() {
        image.setPixels(surface.pixels, 0, surface.width, 0, 0, surface.width, surface.height)
        glass?.update(image)
    }
}

/** A stylized two-fluid convection cell, not a grid simulation. Positions in dial widths.
 * Thermal lag at the reservoirs drives buoyancy against viscous drag; deformation is a
 * damped capillary mode. Bodies keep their free paths behind the pitch-dependent pull.
 */
class Lava(
    res: Resources, private var blobCount: Int, blobSize: Int, private var tankDepth: Int,
    private var material: LavaMaterial,
) {
    private val backdrop = BacklitLava(res)
    private val stage by lazy(LazyThreadSafetyMode.NONE) { LavaStage() }
    private val bank = BitmapFactory.decodeResource(res, R.drawable.lava_bank).contour()
    private val pocket = BitmapFactory.decodeResource(res, R.drawable.lava_pocket).contour()
    private val bead = BitmapFactory.decodeResource(res, R.drawable.lava_bead).contour()
    private val core = WaxLobe()
    private val coreContour: WaxContour
    private val light: WaxLight
    private val nativeWax: NativeWax?
    private val quality = WaxQuality(blobCount, blobSize)
    private var flowField: FieldImage? = null
    private var coreField: FieldImage? = null
    private var lastField: FieldImage? = null
    private var lastWidth = 0f
    private var lastAspect = 0f
    private var renderNanos = 0L
    private var measureFrame = false
    private val bodies = arrayOf(
        Body(bank, -.24f, .39f, .54f, .31f, 18f, .04f, .95f),
        Body(pocket, -.46f, .025f, .38f, .53f, 21f, .17f, -.82f),
        Body(pocket, .29f, -.31f, .38f, .30f, 39f, .30f, .46f),
        Body(bead, .17f, -.41f, .12f, .102f, -20f, .42f, -.56f),
        Body(bead, .055f, .36f, .13f, .11f, 24f, .56f, .81f),
        Body(bank, -.37f, -.36f, .65f, .39f, 44f, .73f, .80f),
        Body(pocket, .35f, .275f, .53f, .30f, -42f, .95f, .66f),
        Body(pocket, .43f, .56f, .36f, .34f, 16f, .36f, .94f),
        Body(bead, -.18f, -.63f, .17f, .15f, 33f, .66f, -.74f),
        Body(bank, -.42f, .61f, .48f, .30f, -14f, .19f, .85f),
        Body(bead, -.01f, .56f, .14f, .12f, -30f, .82f, .61f),
        Body(pocket, .32f, -.67f, .44f, .25f, 27f, .91f, -.76f),
    )
    private val contacts = WaxContacts(bodies, tankDepth)
    private var blobScale = BROADEN * blobSize / 100f
    private var spread = 1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val materialPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val reflectionMask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var leftReflection: Shader? = null
    private var rightReflection: Shader? = null
    private val motion = LavaMotion()
    private val pull get() = motion.pull
    private val matrix = FloatArray(20).apply { this[18] = 1f }
    private var palette = -1
    private var elapsed = 0f
    private var accumulated = 0f
    private var tick by mutableIntStateOf(0)
    private var width = 1f
    private var height = 2.16f
    var center by mutableStateOf(Offset.Zero)
    var radius by mutableFloatStateOf(0f)

    init {
        val map = BitmapFactory.decodeResource(res, R.drawable.lava_core)
        coreContour = map.contour()
        val pixels = IntArray(map.width * map.height)
        map.getPixels(pixels, 0, map.width, 0, 0, map.width, map.height)
        light = WaxLight(pixels, map.width)
        nativeWax = if (Build.VERSION.SDK_INT >= 33) {
            try {
                NativeWax(map, bodies, contacts)
            } catch (e: IllegalArgumentException) {
                Log.w(WAX_TAG, "AGSL unavailable; using CPU field", e)
                null
            }
        } else null
        spreadLanes()
        tint()
    }

    private fun spreadLanes() {
        // Leave room between the rising and falling plumes when their actual
        // diameters are larger than the screen. Don't shrink the wax to fit.
        val zoom = max(0f, blobScale / BROADEN - 1f)
        val next = 1f + zoom * (.42f + .075f * zoom)
        for (body in bodies) body.x += body.home * (next - spread)
        spread = next
    }

    fun configure(count: Int, size: Int, depth: Int, material: LavaMaterial) {
        val scale = BROADEN * size / 100f
        if (count == blobCount && scale == blobScale && depth == tankDepth && material == this.material) return
        this.material = material
        if (count != blobCount || scale != blobScale) {
            blobCount = count
            blobScale = scale
            quality.configure(count, size)
            spreadLanes()
        }
        if (depth != tankDepth) {
            tankDepth = depth
            contacts.configure(depth)
            nativeWax?.configure(contacts)
        }
        measureFrame = false
        renderNanos = 0L
        tick++
    }

    fun update(seconds: Float, reading: Reading, still: Boolean) {
        if (still) {
            accumulated = 0f
            motion.step(reading, true)
        } else {
            accumulated += seconds.coerceAtMost(.08f)
            if (accumulated < STEP) return
            // Attribute the previous upload and its following frame interval
            // to the scene that actually drew it, before moving the wax.
            if (renderNanos > 0L) quality.record(pull, renderNanos, seconds)
            while (accumulated >= STEP) {
                elapsed += STEP
                motion.step(reading)
                if (pull < ISOLATED) {
                    for (i in 0 until blobCount) move(i)
                    contacts.step(blobCount, blobScale, STEP)
                    if (radius > 0f && pull < .005f) circulate()
                }
                accumulated -= STEP
            }
        }
        measureFrame = !still
        renderNanos = 0L
        tint()
        tick++
    }

    private fun tint() {
        val color = motion.tint
        if (palette == color) return
        palette = color
        val diffuseGray = 153f
        val specularGray = 232f
        for (row in 0..2) {
            val chroma = channel(color, 16 - 8 * row)
            val diffuse = .69f * chroma
            val specular = 220f + .13f * chroma
            val slope = (specular - diffuse) / (specularGray - diffuseGray)
            matrix[6 * row] = slope
            matrix[5 * row + 4] = diffuse - slope * diffuseGray
        }
        paint.colorFilter = ColorMatrixColorFilter(matrix)
    }

    private fun move(index: Int) = with(bodies[index]) {
        val relative = y / this@Lava.height
        // Fast outer plumes exchange little heat on the way through. Slower
        // parcels nearer the walls turn within the frame as the wax cools.
        val plume = (depth < .25f || depth > .65f) && pull < .005f
        val reservoir = ((abs(relative) - if (plume) .45f else .30f) * 4f).coerceIn(0f, 1f)
        val transfer = if (plume) .018f else .17f + .05f * depth
        heat += STEP * (.016f * -heat + reservoir * transfer * (sign(y) - heat))
        val roll = elapsed * .32f + depth * 9f
        val flow = sin(5f * relative + roll) * .086f + .048f * cos(roll * .54f - 6f * x)
        val lift = -.34f * heat * (.62f + depth * .58f)
        val drag = 1.55f + (1f - depth) * .8f
        val shear = .038f * sin(x * 7f + roll) + .022f * cos(relative * 10f - roll)
        val lane = home * spread + .17f * sin(.48f * elapsed + depth * 10f)
        val wall = x - x.coerceIn(-.44f * spread, .44f * spread)
        dx += STEP * (drag * (flow - dx) - .56f * (x - lane) - 2.8f * wall)
        dy += STEP * (lift + drag * (shear - dy))
        x += dx * STEP
        y += dy * STEP
        strainRate += STEP * (9f * (abs(dy) * .55f + shear - strain) - 2.8f * strainRate)
        strain += strainRate * STEP
        spin += STEP * (135f * dx + 80f * shear - .42f * (spin - angle))
    }

    private fun circulate() {
        val above = center.y / width
        val below = height - above
        for (i in 0 until blobCount) {
            val a = bodies[i]
            if (!a.wrap(above, below, blobScale)) continue
            a.turns++
            a.x = a.home * spread + .11f * sin(elapsed * .32f + a.depth * 9f + a.turns)
            a.heat = if (a.y > 0f) 1f else -1f
            a.dy = -.09f * a.heat
        }
    }

    fun DrawScope.drawChamber() {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return
        val band = w * .075f
        if (width != w || leftReflection == null) {
            val mask = intArrayOf(0x00ffffff, 0x1bffffff, 0x0bffffff, 0x00ffffff)
            val stops = floatArrayOf(0f, .38f, .69f, 1f)
            leftReflection = LinearGradient(0f, 0f, band, 0f, mask, stops, Shader.TileMode.CLAMP)
            rightReflection = LinearGradient(w, 0f, w - band, 0f, mask, stops, Shader.TileMode.CLAMP)
        }
        width = w
        height = h / w
        val canvas = drawContext.canvas.nativeCanvas
        @Suppress("UNUSED_VARIABLE") val frame = tick
        backdrop.draw(canvas, w, h, elapsed)
        if (radius <= 0f) return
        if (material != LavaMaterial.Classic) {
            stage.draw(canvas, w, h, material, palette, bodies,
                if (pull >= ISOLATED) 0 else blobCount, pull, blobScale, center.x, center.y)
        }
        reflectionMask.alpha = (255f - 115f * pull).roundToInt()
        fun reflect(left: Float, right: Float, axis: Float, mask: Shader?) {
            val layer = canvas.saveLayer(left, 0f, right, h, null)
            canvas.clipRect(left, 0f, right, h)
            val transform = canvas.save()
            canvas.translate(axis, 0f)
            canvas.scale(-.12f, 1f)
            drawField(frosted = true)
            canvas.restoreToCount(transform)
            reflectionMask.shader = mask
            canvas.drawRect(left, 0f, right, h, reflectionMask)
            canvas.restoreToCount(layer)
        }
        reflect(0f, band, .10f * w, leftReflection)
        reflect(w - band, w, 1.02f * w, rightReflection)
        drawField()
    }

    fun DrawScope.drawField(origin: Offset = Offset.Zero, frosted: Boolean = false) {
        val frame = tick
        if (radius <= 0f) return
        val canvas = drawContext.canvas.nativeCanvas
        canvas.save()
        canvas.translate(this@Lava.center.x - origin.x, this@Lava.center.y - origin.y)
        canvas.scale(width, width)
        val assembled = pull >= ISOLATED
        // Both reflections and every glass pane share one tiny diffuse image.
        // On hardware the sharp draw never reads that image or the CPU budget.
        val native = if (canvas.isHardwareAccelerated) nativeWax else null
        val columns = if (native != null) GLASS_COLUMNS else quality.columns(pull, width, height)
        val rows = ceil(height * columns).toInt()
        val cached = if (assembled) coreField else flowField
        val image = if (cached == null || cached.surface.width != columns || cached.surface.height != rows) {
            FieldImage(columns, rows, light).also { if (assembled) coreField = it else flowField = it }
        } else cached
        val left = -this@Lava.center.x / width
        val top = -this@Lava.center.y / width
        val diameter = 1.89f * radius / width * sqrt(pull)
        val count = if (assembled) 0 else blobCount
        val frost = if (material == LavaMaterial.FrostedGlass) backdrop.frosted(height, elapsed) else null
        if (image.stamp != frame || image.bounds.left != left || image.bounds.top != top ||
            image.coreDiameter != diameter || image.aspect != height) {
            image.stamp = frame
            image.coreDiameter = diameter
            image.aspect = height
            image.bounds.set(left, top, left + 1f, top + rows.toFloat() / columns)
            val timing = native == null && measureFrame
            val start = if (timing) System.nanoTime() else 0L
            for (i in 0 until count) {
                val b = bodies[i]
                b.place(b.contour, elapsed, pull, blobScale)
            }
            if (pull > 0f) {
                core.place(coreContour, 0f, 0f, diameter, diameter, 0f, elapsed, .61f, .29f)
            }
            image.surface.shade(bodies, contacts, count, core, pull, left, top, material, palette, frost?.sample, height)
            image.upload()
            if (timing) {
                renderNanos = System.nanoTime() - start
                measureFrame = false
            }
        }
        if (!frosted && native != null) {
            native.draw(canvas, left, top, width, height, count, core, pull, paint.colorFilter, material, palette, frost?.bitmap)
        } else {
            canvas.drawBitmap(if (frosted) image.diffuse else image.image, null, image.bounds,
                if (material == LavaMaterial.Classic) paint else materialPaint)
        }
        canvas.restore()
        if (!frosted && (image !== lastField || width != lastWidth || height != lastAspect)) {
            lastField = image
            lastWidth = width
            lastAspect = height
            if (Log.isLoggable(WAX_TAG, Log.DEBUG)) {
                val mode = if (assembled) "core" else "flow"
                val path = if (native != null) {
                    "native AGSL ${width.roundToInt()}x${(height * width).roundToInt()} frost ${columns}x$rows"
                } else "CPU field ${columns}x$rows"
                Log.d(WAX_TAG, "$mode $path")
            }
        }
    }
}

val LocalLava = staticCompositionLocalOf<Lava> { error("No lava surface") }
