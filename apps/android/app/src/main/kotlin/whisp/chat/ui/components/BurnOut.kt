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
 * The burn, as iOS draws it (BurnEffect.swift), in dp. One ragged front rises from
 * the bottom: a height per x from value noise (a slow 70 dp swell up to 40 dp
 * tall, 18 dp teeth, 6 dp grain), sampled at the front's height so the profile
 * shifts as it climbs, so it is always one front, never scattered holes. Above it
 * the photo survives; below it, back to front: a soft ember glow (a 7 dp blur of
 * the front 26 dp down, laid over what is beneath), a flare and a white-hot line
 * added to what is beneath, and a 3.5 dp char rim at the paper's edge. Sparks
 * lift off the front, added too. Everything drifts up 18 dp. Burnt areas are
 * transparent, so the next whisp or the backdrop shows through.
 *
 * Per pixel: three front evaluations (for its slope, so the rim keeps its width
 * on steep teeth) and one spark cell. Added light leaves alpha alone, so it adds
 * to what is beneath once composited.
 */
private const val BURN_AGSL = """
uniform shader content;
uniform float2 size;
uniform float density;
uniform float t;
layout(color) uniform half4 flare;
layout(color) uniform half4 ember;

// The most the front reaches above its baseline: 40 + 14 + 4.
const float REACH = 58.0;
const half3 CHAR = half3(0.165, 0.055, 0.016);

// Sine-free hash: stable on every GPU at the large cell indices the front reaches.
float hash(float2 p) {
    float3 p3 = fract(float3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = p - i;
    float2 u = f * f * (3.0 - 2.0 * f);
    float a = hash(i);
    float b = hash(i + float2(1.0, 0.0));
    float c = hash(i + float2(0.0, 1.0));
    float d = hash(i + float2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

// How far the front reaches above its baseline at x (dp).
float rise(float x, float row) {
    return noise(float2(x / 70.0, row / 70.0)) * 40.0
        + noise(float2(x / 18.0 + 31.0, row / 18.0)) * 14.0
        + noise(float2(x / 6.0 + 7.0, row / 6.0)) * 4.0;
}

// The front as a 7 dp blur sees it: grain averages out and teeth flatten, so the
// glow follows the swell instead of streaking down from every tooth.
float riseBlurred(float x, float row) {
    return noise(float2(x / 70.0, row / 70.0)) * 40.0
        + (0.5 + (noise(float2(x / 18.0 + 31.0, row / 18.0)) - 0.5) * 0.6) * 14.0
        + 2.0;
}

// A Gaussian blur's edge (logistic fit to its CDF): 1 well inside, 0 well outside.
float soft(float inside, float sigma) {
    return 1.0 / (1.0 + exp(-1.7 * inside / sigma));
}

// Sparks at height h above the front (dp): hashed into cells that rise off it,
// one cell per pixel. Returns premultiplied added light.
half3 sparks(float x, float h) {
    const float CELL = 26.0;
    float2 q = float2(x, h - 150.0 * t);
    float2 id = floor(q / CELL);
    float2 f = q - id * CELL;
    if (hash(id + 17.3) > 0.12) {
        return half3(0.0);
    }
    float2 c = float2(hash(id + 3.1), hash(id + 5.7)) * (CELL - 10.0) + 5.0;
    // Each spark wanders a little as it rises.
    float life = (id.y * CELL + c.y + 150.0 * t) / 110.0;
    if (life <= 0.0 || life >= 1.0) {
        return half3(0.0);
    }
    c.x += 2.5 * sin(life * 6.0 + hash(id + 2.3) * 9.0);
    float radius = 0.9 + 1.1 * hash(id + 9.2);
    float dist = length(f - c);
    float core = 1.0 - smoothstep(radius - 0.6, radius + 0.6, dist);
    float halo = exp(-dist * dist / (radius * radius * 4.0)) * 0.35;
    float fade = sin(life * 3.14159);
    half3 color = life < 0.4 ? flare.rgb : ember.rgb;
    return color * half((core + halo) * fade);
}

half4 main(float2 pos) {
    // Below zero: the content untouched, keeping the shader warm.
    if (t < 0.0) {
        return content.eval(pos);
    }
    float px = 1.0 / density;
    float2 p = pos * px;
    float height = size.y * px;
    // From just below the bottom (nothing burnt) to above the top (all gone).
    float base = height + REACH - t * (height + 2.0 * REACH);
    float lift = 18.0 * t;
    float front = base - rise(p.x, base);
    float slope = (rise(p.x - 1.0, base) - rise(p.x + 1.0, base)) * 0.5;
    float norm = inversesqrt(1.0 + slope * slope);
    // How far below the front (dp): the layers are the front moved straight
    // down by their reach, as on iOS, and their edges soften along its normal.
    float d = p.y - front;
    float below = d + lift;
    float belowBlurred = p.y + lift - (base - riseBlurred(p.x, base));

    half3 rgb = half3(0.0);
    half a = 0.0;
    if (t > 0.0 && t < 1.0) {
        // Ember glow, over what is beneath.
        half glow = half(0.8 * soft(26.0 - belowBlurred, 7.0));
        rgb = ember.rgb * glow;
        a = glow;
        // Flare and white-hot line, added to what is beneath.
        half hot = half(soft((6.0 - below) * norm, 0.6));
        half flareCover = half(soft((10.0 - below) * norm, 2.0));
        rgb += half3(1.0) * hot + flare.rgb * flareCover * (1.0 - hot);
        // The char rim, the paper's own edge.
        half charCover = half(clamp(0.5 + (3.5 - below) * norm * density, 0.0, 1.0));
        rgb = mix(rgb, CHAR, charCover);
        a = mix(a, 1.0, charCover);
    }
    // The photo above the front, lifted with everything else.
    half cover = half(clamp(0.5 - d * norm * density, 0.0, 1.0));
    if (cover > 0.0) {
        half4 photo = content.eval(pos + float2(0.0, lift * density));
        rgb = photo.rgb * cover + rgb * (1.0 - photo.a * cover);
        a = photo.a * cover + a * (1.0 - photo.a * cover);
    }
    if (t > 0.0 && t < 1.0) {
        rgb += sparks(p.x, front - p.y);
    }
    return half4(rgb, a);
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
    val flare = WhispTheme.brand.fireFlare
    val ember = WhispTheme.brand.fireEmber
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
            renderEffect = t?.let { burn.value.effect(width = size.width, height = size.height, density = density, t = it, flare = flare, ember = ember) }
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

    fun effect(width: Float, height: Float, density: Float, t: Float, flare: Color, ember: Color): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("density", density)
        shader.setFloatUniform("t", t)
        shader.setColorUniform("flare", flare.toArgb())
        shader.setColorUniform("ember", ember.toArgb())
        return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}
