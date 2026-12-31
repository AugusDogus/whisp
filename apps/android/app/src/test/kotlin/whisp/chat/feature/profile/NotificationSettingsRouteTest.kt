package whisp.chat.feature.profile

import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.NotificationPreferences
import whisp.chat.testing.FakeCore
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NotificationSettingsRouteTest {
    @get:Rule val compose = createComposeRule()

    /** Answers every permission request with "allowed". */
    private object Allowing : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, true)
            }
        }
    }

    @Test
    fun `allowing notifications reports the grant without leaving the screen`() {
        val core = FakeCore().apply { onNotificationPreferences = { NotificationPreferences(messages = true, friendActivity = true) } }
        val viewModel = NotificationSettingsViewModel(core)
        var grants = 0
        var backs = 0
        compose.setContent {
            WhispTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides Allowing) {
                    NotificationSettingsRoute(viewModel, pushConfigured = true, onNotificationsGranted = { grants++ }, onBack = { backs++ })
                }
            }
        }

        compose.onNodeWithText("Turn on notifications").performClick()

        compose.runOnIdle {
            assertEquals(1, grants)
            assertEquals(0, backs)
        }
    }
}
