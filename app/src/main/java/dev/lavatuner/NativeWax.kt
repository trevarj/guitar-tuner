package dev.lavatuner

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader

@TargetApi(33)
internal class NativeWax(
    map: Bitmap, private val bodies: Array<out WaxParcel>, private val contacts: WaxContacts,
) {
    private val hasBackPlane = contacts.deepestSplit < bodies.size
    private val data = FloatArray((bodies.size + 1) * LOBE_FLOATS)
    private val paint = Paint()
    private val studio = filtered(map)
    private val side = map.width.toFloat()
    private val fields = arrayOfNulls<RuntimeShader>(LavaMaterial.entries.size)
    private var stage: Bitmap? = null

    init {
        field(LavaMaterial.Classic)
    }

    private fun filtered(bitmap: Bitmap) =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }

    private fun field(material: LavaMaterial): RuntimeShader {
        val index = material.ordinal
        fields[index]?.let { return it }
        return RuntimeShader(program(contacts, material)).also { shader ->
            if (material == LavaMaterial.Classic || material == LavaMaterial.Polyethylene) {
                shader.setInputShader("studio", studio)
                shader.setFloatUniform("side", side)
            }
            configure(shader, contacts)
            fields[index] = shader
        }
    }

    private fun configure(shader: RuntimeShader, contacts: WaxContacts) {
        shader.setFloatUniform("halfGap", contacts.halfGap)
        if (hasBackPlane) shader.setIntUniform("planeBreak", contacts.planeBreak)
    }

    fun configure(contacts: WaxContacts) {
        for (shader in fields) if (shader != null) configure(shader, contacts)
    }

    fun draw(canvas: Canvas, left: Float, top: Float, width: Float, aspect: Float,
             count: Int, core: WaxLobe, pull: Float, filter: ColorFilter?,
             material: LavaMaterial, tint: Int, frost: Bitmap?) {
        val field = field(material)
        for (i in 0 until count) bodies[i].lobe.pack(data, i)
        if (pull > 0f) core.pack(data, bodies.size)
        field.setFloatUniform("lobes", data)
        field.setFloatUniform("pixels", width)
        field.setFloatUniform("wet", smooth(pull / .44f))
        field.setIntUniform("bodyCount", count)
        if (material != LavaMaterial.Classic && material != LavaMaterial.Polyethylene) {
            field.setFloatUniform("tint", ((tint ushr 16) and 255) / 255f,
                ((tint ushr 8) and 255) / 255f, (tint and 255) / 255f)
        }
        if (material == LavaMaterial.FrostedGlass) {
            val image = requireNotNull(frost)
            if (stage !== image) {
                field.setInputShader("stage", filtered(image))
                stage = image
            }
            field.setFloatUniform("viewport", left, top, image.width.toFloat(), image.height / aspect)
        }
        if (material == LavaMaterial.Polyethylene) field.setFloatUniform("cuts", machiningContrast(width))
        if (paint.shader !== field) paint.shader = field
        paint.colorFilter = if (material == LavaMaterial.Classic) filter else null
        canvas.drawRect(left, top, left + 1f, top + aspect, paint)
    }
}

/** AGSL requires constant array indices. Expand the fixed front-to-back order
 * once, so changing count, zoom or pitch never recompiles the program. Only
 * plane boundaries can sample a light; hidden planes can exit altogether.
 */
private fun program(contacts: WaxContacts, material: LavaMaterial): String {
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
                            color = illuminate(layer, p);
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
    val uniforms = when (material) {
        LavaMaterial.Classic -> "uniform shader studio; uniform float side;"
        LavaMaterial.Subsurface, LavaMaterial.Emissive -> "uniform float3 tint;"
        LavaMaterial.Polyethylene -> "uniform shader studio; uniform float side; uniform float cuts;"
        LavaMaterial.FrostedGlass -> "uniform shader stage; uniform float4 viewport; uniform float3 tint;"
    }
    val finish = when (material) {
        LavaMaterial.Classic -> """
            float inv = 1.0 / max(0.035, dot(surface.xy, surface.xy) + z2);
            float2 lookup = side * (0.5 + $STUDIO_SCALE * surface.xy * sqrt(inv));
            float roll = max(0.0, 1.0 - 2.4 * z2 * inv);
            float gray = max(0.0, studio.eval(lookup).b - roll * roll * ($STUDIO_RIM_SHADE / 255.0));
            return float4(gray, gray, gray, 1.0) * coverage;
        """
        LavaMaterial.Subsurface -> """
            float through = (0.4 + 0.6*key) / (1.0 + depth * (1.15 + 13.0*slab));
            return tint * (0.36 + 0.23*key + 0.61*through)
                + (0.01 + 0.49*through*through + 0.035*rim);
        """
        LavaMaterial.Polyethylene -> """
            float2 lookup = side * (0.5 + $STUDIO_SCALE * n);
            float strip = smoothstep(0.64, 0.92, studio.eval(lookup).b);
            float sheen = max(0.0, 0.72*depth - 0.46*n.x - 0.52*n.y);
            float specular = 0.155*strip + 0.095*sheen*sheen*sheen*sheen;
            float phase = (p.y + $CUT_SKEW*p.x) * $CUTS_PER_WIDTH;
            float groove = max(0.0, 1.0 - 3.6*abs(fract(phase) - 0.5));
            specular *= 1.0 + cuts * (0.278 - groove);
            float diffuse = 0.59 + 0.185*key + 0.095*depth + 0.155*edge*edge + 0.045*rim;
            return float3(diffuse + specular);
        """
        LavaMaterial.Emissive, LavaMaterial.FrostedGlass -> """
            float glow = 0.79 + 0.22*depth + 0.045*key - 0.085*rim;
            float white = 0.025 + 0.105*depth*depth + 0.018*key;
            float3 emission = tint * glow + white;
            ${if (material == LavaMaterial.Emissive) "return emission;" else """
                float2 uv = (p - viewport.xy - 0.8*slab*n) * viewport.zw;
                float scene = stage.eval(uv).b;
                float scattered = 0.10 + 1.18*scene + 0.095*edge + 0.08*rim + 0.05*key;
                return sqrt(emission*emission + scattered);
            """}
        """
    }
    val lighting = if (material == LavaMaterial.Classic) "" else """
        float3 finish(float4 surface, float2 p, float profile, float z2) {
            float slab = min(surface.w, halfGap);
            float slope2 = dot(surface.xy, surface.xy);
            float2 n = surface.xy / sqrt(max(0.035, slope2 + profile));
            float key = 0.5 - 0.29*n.x - 0.40*n.y;
            float depth = sqrt(min(1.0, profile));
            float edge = 1.0 - depth;
            float rim = 1.0 - z2 / max(0.035, slope2 + z2);
            $finish
        }
    """
    return """
        $uniforms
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

        $lighting

        float4 illuminate(float4 surface, float2 p) {
            if (surface.w == 0.0) return float4(0.0);
            // Analytic height change across one physical pixel, even on a
            // stretched or rotated rim. Keep the studio sample off empty glass.
            float slope = max(0.0001, abs(surface.x) + abs(surface.y));
            float coverage = saturate(0.5 + surface.z * pixels / slope);
            if (coverage == 0.0) return float4(0.0);
            float profile = 2.0 * max(0.0, surface.z) / surface.w;
            float z2 = profile;
            if (surface.w > halfGap) {
                float aspect = halfGap / surface.w;
                z2 /= aspect * aspect;
            }
            ${if (material == LavaMaterial.Classic) finish else
                "return float4(saturate(finish(surface, p, profile, z2)), 1.0) * coverage;"}
        }

        half4 main(float2 p) {
            float4 visible = float4(0.0);
            if (bodyCount > 0) {
                float4 layer = float4(0.0);
                float4 color = float4(0.0);
                $planes
                if (wet == 0.0) return half4(color + (1.0 - color.a) * illuminate(layer, p));
                visible = behind(visible, layer);
            } else if (wet == 0.0) {
                return half4(0.0);
            }
            visible = deposit(p, visible, ${arguments(order.size)});
            return half4(illuminate(visible, p));
        }
    """
}
