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
 * the "New whisp" inks at each contrast step. It wears the signed-in person's
 * own color ([PersonalColor]); with "Match my wallpaper" (a stored preference
 * no screen offers) it follows the Material You accent. Either way every color
 * of the family is turned so violet lands on that hue, at the same luminance.
 * Same luminance means the same contrast against anything, so the tone mapping
 * keeps each stop's guarantee (the signal 3:1 on light and dark surfaces,
 * white digits 4.5:1 on it, the inks 7:1). Chroma stays whisp's, as far as
 * sRGB allows at that hue and luminance, so the signal stays vivid against the
 * brand neutrals. Surfaces and actions never take the hue. Known media receipts use their own colors.
 */
@Immutable
sealed interface SignalHue {
    /** whisp violet: no color of its own, or a source too gray to carry meaning. */
    data object Violet : SignalHue

    /** The violet family turned to [hue], in OKLCH degrees: a person's color or the wallpaper's. */
    data class Turned(val hue: Float) : SignalHue {
        /** How far the violet family turns to land on [hue]. */
        internal val turn: Float get() = hue - VIOLET_HUE
    }

    companion object {
        /** The OKLCH hue whisp's signal family is designed at. */
        const val VIOLET_HUE = 292f

        /**
         * Below this OKLCH chroma a source reads as gray (near black, near white,
         * a monochrome theme or a black and white photo), and a gray signal would
         * read as ink: whisp keeps violet.
         */
        const val MIN_ACCENT_CHROMA = 0.03f

        /**
         * OKLCH hues that read as error red (whisp's error #BA1A1A is at 27, the
         * system red near 29). A signal here would say "failed" instead of "new".
         */
        val ERROR_RED = 12f..47f

        /**
         * [hue] clear of [ERROR_RED]: inside it, the nearer edge, raspberry below
         * the middle and orange above. A red-orange photo's signal is orange.
         */
        fun clearOfError(hue: Float): Float = when {
            hue !in ERROR_RED -> hue
            hue < (ERROR_RED.start + ERROR_RED.endInclusive) / 2 -> ERROR_RED.start
            else -> ERROR_RED.endInclusive
        }

        /** The signal hue for a source color: a Discord accent, an avatar's dominant color, `system_accent1_500`. */
        fun of(source: Color): SignalHue {
            val lch = Oklch.of(source)
            return if (lch.c < MIN_ACCENT_CHROMA) Violet else Turned(clearOfError(lch.h))
        }
    }
}

/** Where the accent takes its hue. */
@Immutable
sealed interface SignalColor {
    /** The signed-in person's own color, already derived ([PersonalColor]); violet while signed out. */
    data class Personal(val hue: SignalHue) : SignalColor

    /** "Match my wallpaper": the Material You accent, violet without dynamic color. Kept behind a stored preference. */
    data object Wallpaper : SignalColor
}

/**
 * The one source of whisp's accent on Android: every accent color in the app
 * (rings, badges, the "New whisp" ink, the sign-in glow, the aimed camera)
 * derives from the hue this returns, through [WhispTheme].
 *
 * By default [signal] is the signed-in person's own color ([PersonalColor]:
 * their Discord accent, else their avatar's dominant color, else violet),
 * derived and cached by `PersonalSignal`. With "Match my wallpaper" it is
 * [accent] when given (tests), else the system's dynamic accent
 * (`system_accent1_500`, Android 12+) when [dynamicColor] is on, else violet.
 * A gray source keeps violet.
 */
@Composable
fun rememberSignalHue(signal: SignalColor, dynamicColor: Boolean, accent: Color?): SignalHue = when (signal) {
    is SignalColor.Personal -> signal.hue
    SignalColor.Wallpaper -> {
        // colorResource re-reads on a configuration change, so a new wallpaper's accent lands.
        val source = accent ?: if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            colorResource(android.R.color.system_accent1_500)
        } else {
            null
        }
        remember(source) { source?.let(SignalHue::of) ?: SignalHue.Violet }
    }
}

/**
 * This violet-family color in [hue]: turned by the angle between violet and
 * [hue], at exactly its luminance, with as much of its chroma as sRGB holds.
 */
fun Color.inSignalHue(hue: SignalHue): Color = when (hue) {
    SignalHue.Violet -> this
    is SignalHue.Turned -> Oklch.turn(this, hue.turn)
}

/** The signal family of whisp's tokens in [hue]; everything else is untouched. */
fun WhispBrand.inSignalHue(hue: SignalHue): WhispBrand = when (hue) {
    SignalHue.Violet -> this
    is SignalHue.Turned -> copy(
        signal = signal.inSignalHue(hue),
        signalLight = signalLight.inSignalHue(hue),
        signalDeep = signalDeep.inSignalHue(hue),
    )
}

/** The tertiary family (whisp's signal inks) of this scheme in [hue]; surfaces and actions stay brand. */
fun ColorScheme.inSignalHue(hue: SignalHue): ColorScheme = when (hue) {
    SignalHue.Violet -> this
    is SignalHue.Turned -> copy(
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

    // Called hundreds of times per turned color: compare in place, no list or range objects.
    val inGamut: Boolean get() = inUnit(r) && inUnit(g) && inUnit(b)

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

        private fun inUnit(value: Float) = value >= -Epsilon && value <= 1f + Epsilon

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
