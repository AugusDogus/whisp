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
 * Two-octave value noise biased so the burn rises from the bottom. Pixels below
 * the threshold are gone; pixels within 0.07 of it glow toward the flare; what
 * survives drifts upward with the heat.
 */
private const val BURN_AGSL = """
uniform shader content;
uniform float2 size;
uniform float t;
uniform float lift;
layout(color) uniform half4 flare;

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
    float n = 0.65 * noise(uv * float2(7.0, 11.0)) + 0.35 * noise(uv * float2(19.0, 31.0));
    float v = n * 0.55 + (1.0 - uv.y) * 0.45;
    float threshold = t * 1.08;
    if (v < threshold) {
        return half4(0.0);
    }
    half4 color = content.eval(pos + float2(0.0, lift * t));
    float edge = 1.0 - smoothstep(threshold, threshold + 0.07, v);
    half3 burned = mix(color.rgb, flare.rgb * color.a, half(edge * step(0.001, t)));
    return half4(burned, color.a);
}
"""

/**
 * Burns content away as [progress] goes 0 to 1 (spec 3.7): an AGSL shader on
 * Android 13+ for photos, otherwise (and for video, whose surface shaders cannot
 * reach) a lift-and-fade. Purely cosmetic: never blocks input or acknowledgement.
 */
@Composable
fun Modifier.burnOut(progress: () -> Float, shader: Boolean = true): Modifier {
    val flare = WhispTheme.brand.flare
    val burn = remember(shader) {
        // Lazy: the shader compiles on the first burning frame, never for a still screen.
        if (shader && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) lazy { BurnEffect() } else null
    }
    return graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        if (burn != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            renderEffect = if (p > 0f) burn.value.effect(width = size.width, height = size.height, t = p, lift = 18.dp.toPx(), flare = flare) else null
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

    fun effect(width: Float, height: Float, t: Float, lift: Float, flare: Color): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("t", t)
        shader.setFloatUniform("lift", lift)
        shader.setColorUniform("flare", flare.toArgb())
        return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}
