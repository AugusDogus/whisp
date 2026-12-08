package whisp.chat.ui.theme

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The hue whisp's one accent ("waiting for you") takes (spec 2.2).
 *
 * whisp's signal family is designed in violet: the signal, its sheen stops and
 * the "New whisp" inks at each contrast step. Under Material You it follows the
 * phone: every color of the family is turned so violet lands on the source's
 * hue, at the same luminance. Same luminance means the same contrast against
 * anything, so the tone mapping keeps each stop's guarantee (the signal 3:1 on
 * light and dark surfaces, white digits 4.5:1 on it, the inks 7:1). Chroma
 * stays whisp's, as far as sRGB allows at that hue and luminance, so the
 * signal stays vivid against the brand neutrals. Surfaces and actions never
 * take the hue. Photos and videos share it.
 */
@Immutable
sealed interface SignalHue {
    /** whisp violet: no accent source, or one too gray to carry meaning. */
    data object Violet : SignalHue

    /** An accent source's hue, in OKLCH degrees. */
    data class System(val hue: Float) : SignalHue {
        /** How far the violet family turns to land on [hue]. */
        internal val turn: Float get() = hue - VIOLET_HUE
    }

    companion object {
        /** The OKLCH hue whisp's signal family is designed at. */
        const val VIOLET_HUE = 292f

        /**
         * Below this OKLCH chroma the system accent reads as gray (a monochrome
         * theme or a black and white wallpaper), and a gray signal would read as
         * ink: whisp keeps violet.
         */
        const val MIN_ACCENT_CHROMA = 0.03f

        /** The signal hue for an accent source color, such as `system_accent1_500`. */
        fun of(accent: Color): SignalHue {
            val lch = Oklch.of(accent)
            return if (lch.c < MIN_ACCENT_CHROMA) Violet else System(lch.h)
        }
    }
}

/**
 * The one source of whisp's accent on Android: every accent color in the app
 * (rings, badges, the "New whisp" ink, the sign-in glow, the aimed camera)
 * derives from the hue this returns, through [WhispTheme].
 *
 * Today the source is [accent] when given (tests), else the system's dynamic
 * accent (`system_accent1_500`, Android 12+) when [dynamicColor] is on, else
 * whisp violet. A gray source keeps violet.
 *
 * Seam for a personal color: a future "your own color" source (the signed-in
 * user's Discord accent color, else their avatar's dominant color) slots in
 * here as the first source checked. Passing its color through [SignalHue.of]
 * gives it the same tone mapping, contrast floors and gray fallback; nothing
 * downstream changes.
 */
@Composable
fun rememberSignalHue(dynamicColor: Boolean, accent: Color?): SignalHue {
    // colorResource re-reads on a configuration change, so a new wallpaper's accent lands.
    val source = accent ?: if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        colorResource(android.R.color.system_accent1_500)
    } else {
        null
    }
    return remember(source) { source?.let(SignalHue::of) ?: SignalHue.Violet }
}

/**
 * This violet-family color in [hue]: turned by the angle between violet and
 * [hue], at exactly its luminance, with as much of its chroma as sRGB holds.
 */
fun Color.inSignalHue(hue: SignalHue): Color = when (hue) {
    SignalHue.Violet -> this
    is SignalHue.System -> Oklch.turn(this, hue.turn)
}

/** The signal family of whisp's tokens in [hue]; everything else is untouched. */
fun WhispBrand.inSignalHue(hue: SignalHue): WhispBrand = when (hue) {
    SignalHue.Violet -> this
    is SignalHue.System -> copy(
        signal = signal.inSignalHue(hue),
        signalLight = signalLight.inSignalHue(hue),
        signalDeep = signalDeep.inSignalHue(hue),
    )
}

/** The tertiary family (whisp's signal inks) of this scheme in [hue]; surfaces and actions stay brand. */
fun ColorScheme.inSignalHue(hue: SignalHue): ColorScheme = when (hue) {
    SignalHue.Violet -> this
    is SignalHue.System -> copy(
        tertiary = tertiary.inSignalHue(hue),
        onTertiary = onTertiary.inSignalHue(hue),
        tertiaryContainer = tertiaryContainer.inSignalHue(hue),
        onTertiaryContainer = onTertiaryContainer.inSignalHue(hue),
        tertiaryFixed = tertiaryFixed.inSignalHue(hue),
        tertiaryFixedDim = tertiaryFixedDim.inSignalHue(hue),
        onTertiaryFixed = onTertiaryFixed.inSignalHue(hue),
        onTertiaryFixedVariant = onTertiaryFixedVariant.inSignalHue(hue),
    )
}

/** OKLCH (Björn Ottosson's OKLab in polar form) over sRGB, for turning signal colors. */
internal data class Oklch(val l: Float, val c: Float, val h: Float) {
    companion object {
        fun of(color: Color): Oklch {
            val (l, a, b) = Linear(linear(color.red), linear(color.green), linear(color.blue)).toOklab()
            val hue = Math.toDegrees(atan2(b, a).toDouble()).toFloat()
            return Oklch(l, sqrt(a * a + b * b), (hue + 360f) % 360f)
        }

        /**
         * [color] turned by [degrees] of hue at its own relative luminance. Where
         * sRGB cannot hold its chroma at the new hue and luminance, chroma drops
         * (bisection) until it can; luminance never moves.
         */
        fun turn(color: Color, degrees: Float): Color {
            val source = of(color)
            val target = Linear(linear(color.red), linear(color.green), linear(color.blue)).luminance
            val hue = Math.toRadians(((source.h + degrees) % 360f + 360f).toDouble() % 360.0)
            fun at(chroma: Float): Linear {
                val a = (chroma * cos(hue)).toFloat()
                val b = (chroma * sin(hue)).toFloat()
                var low = 0f
                var high = 1f
                repeat(32) {
                    val mid = (low + high) / 2
                    if (Linear.fromOklab(mid, a, b).luminance < target) low = mid else high = mid
                }
                return Linear.fromOklab((low + high) / 2, a, b)
            }
            var best = at(source.c)
            if (!best.inGamut) {
                var low = 0f
                var high = source.c
                repeat(24) {
                    val mid = (low + high) / 2
                    if (at(mid).inGamut) low = mid else high = mid
                }
                best = at(low)
            }
            return Color(encode(best.r), encode(best.g), encode(best.b), color.alpha)
        }

        private fun linear(c: Float): Float = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

        private fun encode(c: Float): Float {
            val v = c.coerceIn(0f, 1f)
            return if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f
        }
    }
}

/** Linear-light sRGB. */
private data class Linear(val r: Float, val g: Float, val b: Float) {
    /** WCAG relative luminance. */
    val luminance: Float get() = 0.2126f * r + 0.7152f * g + 0.0722f * b

    val inGamut: Boolean get() = listOf(r, g, b).all { it in -Epsilon..(1f + Epsilon) }

    fun toOklab(): Triple<Float, Float, Float> {
        val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
        val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
        val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
        return Triple(
            0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s,
            1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s,
            0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s,
        )
    }

    companion object {
        private const val Epsilon = 0.0005f

        fun fromOklab(lightness: Float, a: Float, b: Float): Linear {
            val l = (lightness + 0.3963377774f * a + 0.2158037573f * b).let { it * it * it }
            val m = (lightness - 0.1055613458f * a - 0.0638541728f * b).let { it * it * it }
            val s = (lightness - 0.0894841775f * a - 1.2914855480f * b).let { it * it * it }
            return Linear(
                4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s,
                -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s,
                -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s,
            )
        }
    }
}
