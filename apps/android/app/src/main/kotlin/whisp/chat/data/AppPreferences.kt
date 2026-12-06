package whisp.chat.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import whisp.chat.feature.camera.Lens
import java.util.UUID

/**
 * Small, non-secret app state in private (backup-excluded) preferences: whether
 * onboarding finished, the per-install ID for push registration, and the Expo
 * push token last registered (so turning notifications off can unregister it).
 */
class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("whisp.app", Context.MODE_PRIVATE)

    private val onboarding = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDING, false))

    /**
     * Whether onboarding finished. Observed rather than read once, so a screen
     * recreated mid-onboarding (rotation, dark mode) still sees it finish.
     */
    val onboardingComplete: StateFlow<Boolean> = onboarding.asStateFlow()

    fun completeOnboarding() {
        prefs.edit { putBoolean(KEY_ONBOARDING, true) }
        onboarding.value = true
    }

    /** Generated once per install; Expo's token exchange keys devices by it. */
    val installationId: String
        @Synchronized get() = prefs.getString(KEY_INSTALLATION, null) ?: UUID.randomUUID().toString().also { id ->
            prefs.edit(commit = true) { putString(KEY_INSTALLATION, id) }
        }

    var expoPushToken: String?
        get() = prefs.getString(KEY_EXPO_TOKEN, null)
        set(value) = prefs.edit { if (value == null) remove(KEY_EXPO_TOKEN) else putString(KEY_EXPO_TOKEN, value) }

    /** The camera last used (Expo `camera.preferredPosition`). */
    var cameraLens: Lens
        get() = if (prefs.getString(KEY_LENS, null) == LENS_FRONT) Lens.Front else Lens.Back
        set(value) = prefs.edit { putString(KEY_LENS, if (value == Lens.Front) LENS_FRONT else LENS_BACK) }

    private companion object {
        const val KEY_ONBOARDING = "onboarding.complete"
        const val KEY_INSTALLATION = "push.installation-id"
        const val KEY_EXPO_TOKEN = "push.expo-token"
        const val KEY_LENS = "camera.lens"
        const val LENS_FRONT = "front"
        const val LENS_BACK = "back"
    }
}
