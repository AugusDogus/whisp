package whisp.chat.testing

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Fixture profile photos (macOS user pictures, 240 px; zebra-mono is zebra in black and white) in test resources/avatars. */
object AvatarFixtures {
    val Names = listOf(
        "eagle", "earth", "guitar", "leaf", "lotus", "owl", "parrot", "penguin", "snowflake", "sunflower", "zebra", "zebra-mono",
    )

    fun bitmap(name: String): Bitmap {
        val stream = requireNotNull(AvatarFixtures::class.java.getResourceAsStream("/avatars/$name.jpg")) {
            "missing fixture avatars/$name.jpg in app/src/test/resources"
        }
        return stream.use { requireNotNull(BitmapFactory.decodeStream(it)) { "fixture $name.jpg did not decode" } }
    }

    /** The URL a fixture stands in for, as a friend's `imageUrl`. */
    fun url(name: String): String = "https://preview.whisp.invalid/avatars/$name.jpg"
}
