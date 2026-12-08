package whisp.chat.testing

import androidx.compose.ui.graphics.Color
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.SchemeTonalSpot

/**
 * Wallpaper seeds for Material You renders. What Android 12+ derives from each
 * comes from Material Color Utilities, as the system does: the default
 * (tonal spot) scheme of the seed.
 */
internal enum class Wallpaper(val seed: Int) {
    Blue(0xFF3B6FD8.toInt()),
    Green(0xFF3E8E5A.toInt()),
    Pink(0xFFD3487F.toInt()),
    ;

    /** The system accent (`system_accent1_500`): tone 50 of the scheme's primary palette. */
    val accent: Color
        get() = Color(SchemeTonalSpot(Hct.fromInt(seed), false, 0.0).primaryPalette.tone(50))
}
