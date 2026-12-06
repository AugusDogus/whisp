package whisp.chat.feature.profile

import android.app.Application
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DiscordBadgeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `known badges show artwork described by their label, unknown ones stay text`() {
        compose.setContent {
            WhispTheme {
                Row {
                    DiscordBadge("HypeSquad Bravery")
                    DiscordBadge("Verified Bot")
                }
            }
        }

        compose.onNodeWithContentDescription("HypeSquad Bravery").assertExists()
        compose.onNodeWithText("HypeSquad Bravery").assertDoesNotExist()
        compose.onNodeWithText("Verified Bot").assertExists()
    }
}
