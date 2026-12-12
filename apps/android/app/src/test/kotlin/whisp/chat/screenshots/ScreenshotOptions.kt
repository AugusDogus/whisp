package whisp.chat.screenshots

import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.RoborazziOptions

/**
 * How committed screenshots are compared. The goldens are recorded on macOS and
 * verified on Linux CI (.github/workflows/native-android.yml). Robolectric's native
 * graphics use the same fonts there, but its macOS and Linux runtimes can rasterize
 * glyph and shape edges a subpixel apart, which an exact comparison reports as a
 * failure on every text-heavy screen.
 *
 * - Each pixel may match any pixel up to 1px away (`hShift`/`vShift`) within the
 *   default color distance, which absorbs edges rendered one subpixel off.
 * - Up to 0.5% of the pixels may still differ (about 16,000 of a 1233x2673 capture).
 *   That passes scattered antialiasing noise but fails a missing or moved row, a
 *   changed color, or different spacing (a list row alone is about 5%; recoloring
 *   the migration notice card failed all three screenshots that show it). Changed
 *   wording stays under it (one word of a card title measured 0.1%): copy is
 *   covered by the string tests, not by screenshots.
 *
 * Re-record with `./gradlew :app:recordRoborazziDebug` after an intended change.
 */
object ScreenshotOptions {
    val compare = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(
            imageComparator = SimpleImageComparator(maxDistance = 0.007F, hShift = 1, vShift = 1),
            changeThreshold = 0.005F,
        ),
    )
}
