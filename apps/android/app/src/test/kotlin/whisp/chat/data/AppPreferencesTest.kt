package whisp.chat.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.feature.camera.Lens

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AppPreferencesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `finishing onboarding is observable and persisted`() {
        val preferences = AppPreferences(context)
        val observed = preferences.onboardingComplete
        assertFalse(observed.value)

        preferences.completeOnboarding()

        // A screen recreated after onboarding finished reads the same flow.
        assertTrue(observed.value)
        assertTrue(AppPreferences(context).onboardingComplete.value)
    }

    @Test
    fun `auto save asks once per account even after declining or changing the setting directly`() {
        val first = AppPreferences(context).autoSave("one")
        assertFalse(first.enabled.value)
        assertTrue(first.consumePrompt())
        assertFalse(first.consumePrompt())
        val reopened = AppPreferences(context).autoSave("one")
        assertFalse(reopened.enabled.value)
        assertFalse(reopened.consumePrompt())
        reopened.setEnabled(true)
        assertTrue(AppPreferences(context).autoSave("one").enabled.value)
        val second = AppPreferences(context).autoSave("two")
        assertFalse(second.enabled.value)
        second.setEnabled(true)
        second.setEnabled(false)
        assertFalse(AppPreferences(context).autoSave("two").consumePrompt())
    }

    @Test
    fun `the last used camera is remembered`() {
        assertEquals(Lens.Back, AppPreferences(context).cameraLens)

        AppPreferences(context).cameraLens = Lens.Front

        // Expo kept this as camera.preferredPosition.
        assertEquals(Lens.Front, AppPreferences(context).cameraLens)
    }

    @Test
    fun `dismissed update version code is persisted`() {
        assertEquals(0, AppPreferences(context).dismissedUpdateVersionCode)

        AppPreferences(context).dismissedUpdateVersionCode = 1037

        assertEquals(1037, AppPreferences(context).dismissedUpdateVersionCode)
    }
}
