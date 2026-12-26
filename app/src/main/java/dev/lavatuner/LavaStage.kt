package dev.lavatuner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class LavaStage {
    private val floorPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bounds = RectF()
    private val footprint = Footprint()

    fun draw(canvas: Canvas, width: Float, height: Float, material: LavaMaterial, tint: Int,
             bodies: Array<out WaxParcel>, count: Int, coreWeight: Float, scale: Float,
             centerX: Float, centerY: Float) {
        val emits = material == LavaMaterial.Emissive || material == LavaMaterial.FrostedGlass
        val x0 = centerX / width
        val y0 = centerY / height
        val aspect = width / height
        val free = max(0f, 1f - coreWeight / ISOLATED)
        val parcelScale = (scale - max(0f, scale - 1f) * (1f - free)) * free * (1f + .55f * (1f - free))
        footprint.clear()
        for (i in 0 until count) {
            val body = bodies[i]
            val size = parcelScale * body.perspective
            val stretch = 1f + body.strain
            val w = body.width * size / stretch
            val h = body.height * size * stretch
            footprint.add(x0 + body.x * free, y0 + body.y * free * aspect,
                w, h, aspect, body.depth, emits)
        }
        if (coreWeight > 0f) {
            val diameter = .65f * sqrt(coreWeight)
            footprint.add(x0, y0, diameter, diameter, aspect, .61f, emits)
        }
        val mass = footprint.mass
        if (mass <= .0001f) return

        val x = footprint.x / mass
        val y = footprint.y / mass
        val spread = sqrt(max(0f, footprint.xx / mass - x * x))
        val radiusX = if (emits) .20f + 1.65f * spread else .12f + 1.5f * spread
        val radiusY = min(y - HORIZON, if (emits) .105f else .064f)
        val opacity = (if (emits) 168f else 191f) * mass / (mass + .14f)
        floorPaint.color = if (emits) Color.argb(opacity.roundToInt(),
            lampChannel(Color.red(tint)), lampChannel(Color.green(tint)), lampChannel(Color.blue(tint)))
        else Color.argb(opacity.roundToInt(), 5, 5, 5)
        bounds.set((x - radiusX) * width, (y - radiusY) * height,
            (x + radiusX) * width, (y + radiusY) * height)
        val saved = canvas.save()
        canvas.clipRect(0f, HORIZON * height, width, height)
        canvas.drawBitmap(falloff, null, bounds, floorPaint)
        canvas.restoreToCount(saved)
    }

    private class Footprint {
        var mass = 0f
            private set
        var x = 0f
            private set
        var y = 0f
            private set
        var xx = 0f
            private set

        fun clear() {
            mass = 0f
            x = 0f
            y = 0f
            xx = 0f
        }

        fun add(sourceX: Float, sourceY: Float, width: Float, height: Float, aspect: Float,
                depth: Float, emits: Boolean) {
            val span = max(width, height)
            if (span <= 0f) return
            val extentX = span * .55f
            val extentY = extentX * aspect
            val visibleX = smooth((min(sourceX, 1f - sourceX) + extentX) / (2f * extentX))
            val visibleY = smooth((min(sourceY, 1f - sourceY) + extentY) / (2f * extentY))
            val low = smooth(sourceY / HORIZON)
            val weight = width * height * visibleX * visibleY *
                (if (emits) .57f + .43f * low else .27f + .73f * low)
            val floorX = .5f + (sourceX - .5f) * (.79f + .16f * low)
            val floorY = HORIZON + .035f + .054f * low + .046f * depth
            mass += weight
            x += weight * floorX
            y += weight * floorY
            xx += weight * (floorX * floorX + (width * width + height * height) * .037f)
        }
    }

    private companion object {
        const val HORIZON = .735f

        fun lampChannel(channel: Int): Int = 53 + channel * 3 / 4

        val falloff = Bitmap.createBitmap(96, 96, Bitmap.Config.ALPHA_8).apply {
            val paint = Paint().apply {
                shader = RadialGradient(48f, 48f, 47.5f,
                    intArrayOf(gray(255), gray(255, 225), gray(255, 126), gray(255, 33), gray(255, 0)),
                    floatArrayOf(0f, .25f, .53f, .78f, 1f), Shader.TileMode.CLAMP)
            }
            Canvas(this).drawRect(0f, 0f, 96f, 96f, paint)
        }

        private fun gray(value: Int, alpha: Int = 255): Int = Color.argb(alpha, value, value, value)
    }
}
