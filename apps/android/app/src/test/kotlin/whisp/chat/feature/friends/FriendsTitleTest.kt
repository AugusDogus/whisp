package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

/** Pull to refresh under the Friends bar. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class FriendsTitleTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private val state = FriendsUiState(
        friends = (1..30).map { Friend("u$it", "friend $it", null, 0u, unreadCount = if (it == 1) 1u else 0u) },
        inbox = listOf(InboxItem("d1", "m1", "u1", "friend 1", now.minusSeconds(60), MediaKind.PHOTO)),
        loading = false,
    )

    @Test
    fun `pulling down on the list refreshes`() {
        var refreshed = 0
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true) {
                FriendsScreen(state, Account("me", "Avery", null, "avery"), SnackbarHostState(), FriendsActions(onRefresh = { refreshed += 1 }), now = now)
            }
        }
        compose.onRoot().performTouchInput { swipe(Offset(centerX, centerY - 100f), Offset(centerX, bottom - 20f), durationMillis = 500) }
        compose.waitForIdle()
        assertEquals(1, refreshed)
    }
}
