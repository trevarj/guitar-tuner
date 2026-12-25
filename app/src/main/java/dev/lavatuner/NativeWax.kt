package dev.lavatuner

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader

/** The canvas transform puts AGSL's local coordinates in the same dial-width
 * units as WaxLobe. Only the lighting lookup is a bitmap, never the silhouette.
 */
@TargetApi(33)
internal class NativeWax(
    map: Bitmap, private val bodies: Array<out WaxParcel>, contacts: WaxContacts,
) {
    private val field = RuntimeShader(program(contacts))
    private val hasBackPlane = contacts.deepestSplit < bodies.size
    private val data = FloatArray((bodies.size + 1) * LOBE_FLOATS)
    private val paint = Paint().apply { shader = field }

    init {
        val studio = BitmapShader(map, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        studio.filterMode = BitmapShader.FILTER_MODE_LINEAR
        field.setInputShader("studio", studio)
        field.setFloatUniform("side", map.width.toFloat())
        configure(contacts)
    }

    fun configure(contacts: WaxContacts) {
        field.setFloatUniform("halfGap", contacts.halfGap)
        if (hasBackPlane) field.setIntUniform("planeBreak", contacts.planeBreak)
    }

    fun draw(canvas: Canvas, left: Float, top: Float, width: Float, aspect: Float,
             count: Int, core: WaxLobe, pull: Float, filter: ColorFilter?) {
        for (i in 0 until count) bodies[i].lobe.pack(data, i)
        if (pull > 0f) core.pack(data, bodies.size)
        field.setFloatUniform("lobes", data)
        field.setFloatUniform("pixels", width)
        field.setFloatUniform("wet", smooth(pull / .44f))
        field.setIntUniform("bodyCount", count)
        paint.colorFilter = filter
        canvas.drawRect(left, top, left + 1f, top + aspect, paint)
    }
}

/** AGSL requires constant array indices. Expand the fixed front-to-back order
 * once, so changing count, zoom or pitch never recompiles the program. Only
 * plane boundaries can sample a light; hidden planes can exit altogether.
 */
private fun program(contacts: WaxContacts): String {
    val order = contacts.order
    val stride = LOBE_FLOATS / 4
    fun arguments(i: Int): String {
        val j = i * stride
        return "lobes[$j], lobes[${j+1}], lobes[${j+2}]"
    }
    val planes = buildString {
        for ((k, i) in order.withIndex()) {
            appendLine("if (bodyCount > $i) layer = deposit(p, layer, ${arguments(i)});")
            val split = k + 1
            if (split in contacts.deepestSplit until order.size) {
                appendLine("""
                    if (planeBreak == $split) {
                        if (wet == 0.0) {
                            color = illuminate(layer);
                            if (color.a >= 1.0) return half4(color);
                        } else {
                            visible = layer;
                        }
                        layer = float4(0.0);
                    }
                """)
            }
        }
    }
    return """
        uniform shader studio;
        uniform float side;
        uniform float pixels;
        uniform float wet;
        uniform float halfGap;
        uniform int bodyCount;
        ${if (contacts.deepestSplit < order.size) "uniform int planeBreak;" else ""}
        uniform float4 lobes[${(order.size + 1) * stride}];

        // xy = negative height gradient, z = height, w = radius (zero if empty).
        float4 joinWax(float4 a, float4 b, float softness) {
            if (a.w == 0.0) return b;
            float blend = $WAX_BLEND * min(a.w, b.w) * softness;
            float delta = b.z - a.z;
            if (delta <= -blend) return a;
            if (delta >= blend) return b;
            float t = 1.0 - abs(delta) / blend;
            float q = 0.5 * t * t;
            float4 joined = mix(a, b, delta > 0.0 ? 1.0 - q : q);
            joined.z = max(a.z, b.z) + blend * t * q / 3.0;
            return joined;
        }

        float4 deposit(float2 p, float4 layer, float4 bounds, float4 axes, float4 shape) {
            float2 d = p - bounds.xy;
            if (any(greaterThan(abs(d), bounds.zw))) return layer;
            float2 uv = float2(dot(axes.xy, d), dot(axes.zw, d));
            float2 bent = uv - shape.xy * uv.yx * uv.yx;
            float h = 1.0 - dot(bent, bent);
            if (h <= -1.9) return layer;
            float2 g = shape.z * (bent - 2.0 * shape.yx * uv * bent.yx);
            float2 normal = g.x * axes.xy + g.y * axes.zw;
            return joinWax(layer, float4(normal, 0.5 * shape.z * h, shape.z), 1.0);
        }

        float4 behind(float4 front, float4 layer) {
            if (layer.w == 0.0) return front;
            float4 joined = joinWax(front, layer, wet);
            if (front.z <= 0.0 || wet >= 1.0) return joined;
            float keep = (1.0 - wet) * smoothstep(0.0, 0.7 * front.w * wet, front.z);
            return mix(joined, front, keep);
        }

        float4 illuminate(float4 surface) {
            if (surface.w == 0.0) return float4(0.0);
            // Analytic height change across one physical pixel, even on a
            // stretched or rotated rim. Keep the studio sample off empty glass.
            float slope = max(0.0001, abs(surface.x) + abs(surface.y));
            float coverage = saturate(0.5 + surface.z * pixels / slope);
            if (coverage == 0.0) return float4(0.0);
            float z2 = 2.0 * max(0.0, surface.z) / surface.w;
            if (surface.w > halfGap) {
                float aspect = halfGap / surface.w;
                z2 /= aspect * aspect;
            }
            float inv = 1.0 / max(0.035, dot(surface.xy, surface.xy) + z2);
            float2 lookup = side * (0.5 + $STUDIO_SCALE * surface.xy * sqrt(inv));
            float roll = max(0.0, 1.0 - 2.4 * z2 * inv);
            float gray = max(0.0, studio.eval(lookup).b - roll * roll * ($STUDIO_RIM_SHADE / 255.0));
            return float4(gray, gray, gray, 1.0) * coverage;
        }

        half4 main(float2 p) {
            float4 visible = float4(0.0);
            if (bodyCount > 0) {
                float4 layer = float4(0.0);
                float4 color = float4(0.0);
                $planes
                if (wet == 0.0) return half4(color + (1.0 - color.a) * illuminate(layer));
                visible = behind(visible, layer);
            } else if (wet == 0.0) {
                return half4(0.0);
            }
            visible = deposit(p, visible, ${arguments(order.size)});
            return half4(illuminate(visible));
        }
    """
}
