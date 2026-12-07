package whisp.chat.ui.components

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import whisp.chat.ui.theme.WhispTheme

/** Burn time (spec 3.7), and the reduce-motion fade that replaces it. */
const val BURN_MS = 600
const val BURN_REDUCED_MS = 200

/**
 * Three-octave value noise under a strong bottom-to-top bias, so a ragged front
 * climbs the photo. Behind the front the photo is gone (transparent: the next
 * whisp or the backdrop shows through). At the front a thin band glows flare to
 * ember to char, with a wider scorch ahead of it; what survives drifts upward.
 */
private const val BURN_AGSL = """
uniform shader content;
uniform float2 size;
uniform float t;
uniform float lift;
layout(color) uniform half4 flare;
layout(color) uniform half4 ember;

float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float a = hash(i);
    float b = hash(i + float2(1.0, 0.0));
    float c = hash(i + float2(0.0, 1.0));
    float d = hash(i + float2(1.0, 1.0));
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

half4 main(float2 pos) {
    float2 uv = pos / size;
    float aspect = size.y / size.x;
    float2 p = float2(uv.x, uv.y * aspect);
    float n = 0.55 * noise(p * 6.0) + 0.3 * noise(p * 17.0) + 0.15 * noise(p * 47.0);
    float v = n * 0.4 + (1.0 - uv.y) * 0.6;
    float threshold = t * 1.06;
    float d = v - threshold;
    if (d < 0.0) {
        return half4(0.0);
    }
    half4 color = content.eval(pos + float2(0.0, lift * max(t, 0.0)));
    half3 charred = half3(0.102, 0.039, 0.020);
    // Scorch: the photo browns and darkens just ahead of the flame.
    float scorch = (1.0 - smoothstep(0.0, 0.09, d)) * 0.85;
    half3 rgb = mix(color.rgb, charred * color.a, half(scorch));
    // The burning edge: flare at the front, ember, then char.
    float e = d / 0.025;
    if (e < 1.0) {
        half3 glow = e < 0.5 ? mix(flare.rgb, ember.rgb, half(e * 2.0)) : mix(ember.rgb, charred, half((e - 0.5) * 2.0));
        rgb = glow * color.a;
    }
    // A hair of softness so the front is not a hard cut.
    half alpha = half(smoothstep(0.0, 0.006, d));
    return half4(rgb, color.a) * alpha;
}
"""

/**
 * Burns content away as [progress] goes 0 to 1 (spec 3.7): an AGSL shader on
 * Android 13+ for photos, otherwise (and for video, whose surface shaders cannot
 * reach) a lift-and-fade. Purely cosmetic: never blocks input or acknowledgement.
 *
 * [warm]: compile the shader and keep it in the draw (as an exact pass-through)
 * from the first frame, so the burn starts on the frame it is asked for instead of
 * after a shader compile. Off for still screens and snapshots.
 */
@Composable
fun Modifier.burnOut(progress: () -> Float, shader: Boolean = true, warm: Boolean = false): Modifier {
    val flare = WhispTheme.brand.flare
    val ember = WhispTheme.brand.ember
    val burn = remember(shader) {
        // Lazy: the shader compiles on the first burning frame, never for a still screen.
        if (shader && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) lazy { BurnEffect() } else null
    }
    if (warm && burn != null) {
        // Compile now (on the frame this is composed), not on the first burning frame.
        remember(burn) { burn.value }
    }
    return graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        if (burn != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Below zero the shader draws the content untouched (nothing burnt, no scorch).
            val t = if (p > 0f) p else if (warm) -1f else null
            renderEffect = t?.let { burn.value.effect(width = size.width, height = size.height, t = it, lift = 18.dp.toPx(), flare = flare, ember = ember) }
        } else {
            alpha = 1f - p
            translationY = -24.dp.toPx() * p
            scaleX = 1f + 0.03f * p
            scaleY = 1f + 0.03f * p
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class BurnEffect {
    private val shader = RuntimeShader(BURN_AGSL)

    fun effect(width: Float, height: Float, t: Float, lift: Float, flare: Color, ember: Color): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("t", t)
        shader.setFloatUniform("lift", lift)
        shader.setColorUniform("flare", flare.toArgb())
        shader.setColorUniform("ember", ember.toArgb())
        return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}
