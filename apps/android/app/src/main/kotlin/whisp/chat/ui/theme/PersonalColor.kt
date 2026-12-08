package whisp.chat.ui.theme

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.scale
import com.materialkolor.hct.Hct
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score

/**
 * Where the signed-in person's own color comes from (spec 2.2). Everyone sees
 * one signal color, and it is yours:
 *
 * 1. your Discord accent (the banner color you chose), if set;
 * 2. otherwise the dominant color of your own avatar, as Discord derives a
 *    default banner color from it;
 * 3. otherwise whisp violet.
 *
 * A color too gray to read as a hue (near black, near white, a black and white
 * photo) is violet too. A gray accent is a choice, so it does not fall through
 * to the avatar: it is violet. [SignalHue.of] turns the color into the hue the
 * violet family is tone-mapped to.
 */
@Immutable
sealed interface PersonalColor {
    /** What a derived hue was computed from: a new key means the profile changed and the hue is derived again. */
    val key: String

    /** The Discord accent color, `0xRRGGBB`. */
    data class Accent(val rgb: Int) : PersonalColor {
        override val key: String get() = "accent:%06x".format(rgb and 0xFFFFFF)

        val hue: SignalHue get() = SignalHue.of(Color(0xFF000000.toInt() or rgb))
    }

    /** No accent: the dominant color of the avatar at [url], once it is read. */
    data class Avatar(val url: String) : PersonalColor {
        override val key: String get() = "avatar:$url"

        /** The hue for the photo's dominant color ([AvatarColor.seedOf]); null (no color of its own) is violet. */
        fun hue(seed: Int?): SignalHue = seed?.let { SignalHue.of(Color(it)) } ?: SignalHue.Violet
    }

    /** Neither an accent nor a photo. */
    data object None : PersonalColor {
        override val key: String get() = "none"
    }

    companion object {
        fun of(accent: UInt?, avatarUrl: String?): PersonalColor = when {
            accent != null -> Accent(accent.toInt())
            avatarUrl != null -> Avatar(avatarUrl)
            else -> None
        }
    }
}

/**
 * The dominant color of a profile photo, picked as Material You picks a
 * wallpaper's seed (Material Color Utilities: `QuantizerCelebi`, then `Score`)
 * over the circle a face shows.
 */
object AvatarColor {
    /** A cluster grayer than this (CAM16 chroma) is not a color: a black and white photo has none. */
    const val MinimumChroma = 12.0

    /** The downsample extraction reads: enough for a face, cheap to quantize. */
    const val SamplePx = 48

    /**
     * The dominant color of [pixels] (ARGB, `side` x `side`), from the
     * inscribed circle only: every face crops the corners away. Null when no
     * cluster is colorful enough.
     */
    fun seedOf(pixels: IntArray, side: Int): Int? {
        val radius = side / 2.0
        val visible = pixels.filterIndexed { index, argb ->
            val dx = index % side + 0.5 - radius
            val dy = index / side + 0.5 - radius
            dx * dx + dy * dy <= radius * radius && (argb ushr 24) == 0xFF
        }.toIntArray()
        if (visible.isEmpty()) return null
        val clusters = QuantizerCelebi.quantize(visible, 128)
        // Score's best few, hue-distinct; the first that is a color and not a
        // near-black whose CAM16 chroma reads high (a dark backdrop's shadows).
        return Score.score(clusters, desired = 4, fallbackColorArgb = null, filter = true)
            .firstOrNull { Hct.fromInt(it).chroma >= MinimumChroma }
    }

    /** The dominant color of a profile photo, or null when it has none. Off the main thread. */
    fun of(bitmap: Bitmap): Int? {
        val software = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        // Aspect fill, as a face crops it, then a small square.
        val side = minOf(software.width, software.height)
        val square = Bitmap.createBitmap(software, (software.width - side) / 2, (software.height - side) / 2, side, side)
        val sample = square.scale(SamplePx, SamplePx)
        val pixels = IntArray(SamplePx * SamplePx)
        sample.getPixels(pixels, 0, SamplePx, 0, 0, SamplePx, SamplePx)
        return seedOf(pixels, SamplePx)
    }
}
