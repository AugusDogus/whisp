package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.DiscordProfile
import whisp.chat.core.Friend
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.testing.FakeCore
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class FriendProfileDiscordTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `tapping Discord with nothing to open it does not crash`() {
        // Starting an activity nothing handles throws, as on a device without a browser.
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        val core = FakeCore().apply {
            onDiscordProfile = { DiscordProfile("Maya Chen", "maya", null, null, needsRefresh = false) }
        }
        val viewModel = FriendProfileViewModel(core, "u-maya")
        val safety = UserSafetyViewModel(core)
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendProfileRoute(
                    viewModel, safety, "u-maya", "Maya Chen", "me",
                    onBack = {}, onOpenWhisps = { _, _ -> }, onSend = {}, onHistory = { _, _ -> }, onGone = {},
                )
            }
        }
        compose.runOnIdle { core.publishFriends(listOf(Friend("u-maya", "Maya Chen", null, 0u, discordId = "42"))) }
        compose.onNodeWithContentDescription("Open in Discord").performClick()
        compose.waitForIdle()
    }
}
