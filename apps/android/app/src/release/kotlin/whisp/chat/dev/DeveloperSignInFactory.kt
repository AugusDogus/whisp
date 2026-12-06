package whisp.chat.dev

import kotlinx.coroutines.CoroutineScope
import whisp.chat.core.WhispCoreInterface
import whisp.chat.feature.auth.DeveloperSignIn

/** Release builds never offer developer sign-in. */
@Suppress("UNUSED_PARAMETER")
fun developerSignIn(core: WhispCoreInterface, scope: CoroutineScope, apiBaseUrl: String): DeveloperSignIn? = null
