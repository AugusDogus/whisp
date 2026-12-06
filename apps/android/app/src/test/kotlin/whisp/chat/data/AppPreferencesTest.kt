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
    fun `the last used camera is remembered`() {
        assertEquals(Lens.Back, AppPreferences(context).cameraLens)

        AppPreferences(context).cameraLens = Lens.Front

        // Expo kept this as camera.preferredPosition.
        assertEquals(Lens.Front, AppPreferences(context).cameraLens)
    }
}
