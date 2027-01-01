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
class AppPreferences(context: Context, name: String = "whisp.app") {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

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

    /** Local to this account and device. A missing key means we haven't asked yet. */
    fun autoSave(accountId: String) = AutoSavePreference(prefs, "camera.auto-save.$accountId")

    /** Whether this account has already seen the one-time replay notification alert. */
    fun hasSeenReplayPrompt(accountId: String): Boolean =
        prefs.getBoolean("replay.prompt-seen.$accountId", false)

    fun markReplayPromptSeen(accountId: String) {
        prefs.edit { putBoolean("replay.prompt-seen.$accountId", true) }
    }

    private val signal = MutableStateFlow(SignalPreference.of(prefs.getString(KEY_SIGNAL, null)))

    /** Where the signal takes its hue. No settings screen offers it yet; "my color" until one does. */
    val signalPreference: StateFlow<SignalPreference> = signal.asStateFlow()

    fun setSignalPreference(value: SignalPreference) {
        prefs.edit { putString(KEY_SIGNAL, value.key) }
        signal.value = value
    }

    /**
     * The personal color last derived for the signed-in account, so a launch
     * paints it before the profile loads. Cleared on sign-out.
     */
    var personalColor: DerivedPersonalColor?
        get() = prefs.getString(KEY_PERSONAL_COLOR, null)?.let(DerivedPersonalColor::decode)
        set(value) = prefs.edit { if (value == null) remove(KEY_PERSONAL_COLOR) else putString(KEY_PERSONAL_COLOR, value.encode()) }

    /** Once Expo migration reached `Finished` and onboarding was applied, skip FFI/disk checks on later launches. */
    var legacyMigrationDone: Boolean
        get() = prefs.getBoolean(KEY_LEGACY_MIGRATION_DONE, false)
        set(value) = prefs.edit { putBoolean(KEY_LEGACY_MIGRATION_DONE, value) }

    /** The newest Google Play update versionCode whose prompt the user dismissed. */
    var dismissedUpdateVersionCode: Int
        get() = prefs.getInt(KEY_DISMISSED_UPDATE_VERSION, 0)
        set(value) = prefs.edit { putInt(KEY_DISMISSED_UPDATE_VERSION, value) }

    private companion object {
        const val KEY_SIGNAL = "signal.source"
        const val KEY_PERSONAL_COLOR = "signal.personal-color"
        const val KEY_ONBOARDING = "onboarding.complete"
        const val KEY_INSTALLATION = "push.installation-id"
        const val KEY_EXPO_TOKEN = "push.expo-token"
        const val KEY_LENS = "camera.lens"
        const val KEY_LEGACY_MIGRATION_DONE = "migration.legacy-done"
        const val KEY_DISMISSED_UPDATE_VERSION = "updates.dismissed-version"
        const val LENS_FRONT = "front"
        const val LENS_BACK = "back"
    }
}

class AutoSavePreference internal constructor(private val prefs: SharedPreferences, private val key: String) {
    private val choice = MutableStateFlow(prefs.getBoolean(key, false))
    val enabled: StateFlow<Boolean> = choice.asStateFlow()

    fun consumePrompt(): Boolean {
        if (prefs.contains(key)) return false
        // Leaving the prompt in any way other than Yes keeps automatic saving off.
        setEnabled(false)
        return true
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(key, enabled) }
        choice.value = enabled
    }
}
