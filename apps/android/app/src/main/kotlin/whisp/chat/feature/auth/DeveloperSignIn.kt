package whisp.chat.feature.auth

import android.content.Intent
import androidx.compose.runtime.Composable

/**
 * Sign-in with a session seeded on a local dev server (`tooling/native-dev`).
 * Only debug builds pointed at a local origin provide one; release builds have no
 * implementation at all (see the `release` source set).
 */
interface DeveloperSignIn {
    /** Signs in with a signed Better Auth session token. Progress shows in [Entry]. */
    fun signIn(sessionToken: String)

    /** A token handed to the activity, e.g. `adb shell am start ... --es whisp.dev.sessionToken <token>`. */
    fun sessionToken(intent: Intent): String?

    /** The sign-in screen's "Developer sign-in" button and its token dialog. */
    @Composable
    fun Entry()
}
