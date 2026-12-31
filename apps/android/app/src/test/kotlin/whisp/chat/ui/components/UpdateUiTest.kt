package whisp.chat.ui.components

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.Account
import whisp.chat.data.AppUpdateState
import whisp.chat.feature.profile.BuildInfo
import whisp.chat.feature.profile.ProfileNavigation
import whisp.chat.feature.profile.ProfileScreen
import whisp.chat.feature.profile.ProfileUiState
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class UpdateUiTest {
    @get:Rule val compose = createComposeRule()

    private val account = Account(
        id = "u1",
        name = "Augie",
        discordUsername = "augie",
        imageUrl = null,
    )

    private val build = BuildInfo(
        version = "0.4.26 (1036)",
        coreVersion = "0.1.0",
        bundle = "whisp.chat",
        server = "https://whisp.chat",
        cleartextAllowed = false,
        pushConfigured = true,
        pushProject = null,
        contentPolicy = "1",
        debug = false,
    )

    private val navigation = ProfileNavigation({}, {}, {}, {}, {})

    @Test
    fun `update ready banner invokes restart and dismiss`() {
        var restarts = 0
        var dismissals = 0
        compose.setContent {
            WhispTheme {
                UpdateReadyBanner(
                    onRestart = { restarts++ },
                    onDismiss = { dismissals++ },
                )
            }
        }

        compose.onNodeWithText("Update ready").assertIsDisplayed()
        compose.onNodeWithText("Restart").performClick()
        compose.onNodeWithContentDescription("Dismiss update notice").performClick()

        compose.runOnIdle {
            assertEquals(1, restarts)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun `profile hides update row when idle`() {
        compose.setContent {
            WhispTheme {
                ProfileScreen(
                    state = ProfileUiState(),
                    account = account,
                    build = build,
                    snackbarHostState = SnackbarHostState(),
                    navigation = navigation,
                    onRefresh = {},
                    onAcceptTerms = {},
                    onSignOut = {},
                    onOpenUrl = {},
                    updateState = AppUpdateState.Idle,
                )
            }
        }

        compose.onNodeWithText("Update whisp").assertDoesNotExist()
        compose.onNodeWithText("Downloading update…").assertDoesNotExist()
        compose.onNodeWithText("Update ready").assertDoesNotExist()
    }

    @Test
    fun `profile shows available update row and starts update on tap`() {
        var started = 0
        compose.setContent {
            WhispTheme {
                ProfileScreen(
                    state = ProfileUiState(),
                    account = account,
                    build = build,
                    snackbarHostState = SnackbarHostState(),
                    navigation = navigation,
                    onRefresh = {},
                    onAcceptTerms = {},
                    onSignOut = {},
                    onOpenUrl = {},
                    updateState = AppUpdateState.Available(versionCode = 1037, autoPrompt = false),
                    onStartUpdate = { started++ },
                )
            }
        }

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Update whisp"))
        compose.onNodeWithText("Update whisp").performClick()
        compose.runOnIdle { assertEquals(1, started) }
    }

    @Test
    fun `profile shows downloading update row`() {
        compose.setContent {
            WhispTheme {
                ProfileScreen(
                    state = ProfileUiState(),
                    account = account,
                    build = build,
                    snackbarHostState = SnackbarHostState(),
                    navigation = navigation,
                    onRefresh = {},
                    onAcceptTerms = {},
                    onSignOut = {},
                    onOpenUrl = {},
                    updateState = AppUpdateState.Downloading,
                )
            }
        }

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Downloading update…"))
        compose.onNodeWithText("Downloading update…").assertIsDisplayed()
    }

    @Test
    fun `profile shows downloaded update row and restarts on tap`() {
        var completed = 0
        compose.setContent {
            WhispTheme {
                ProfileScreen(
                    state = ProfileUiState(),
                    account = account,
                    build = build,
                    snackbarHostState = SnackbarHostState(),
                    navigation = navigation,
                    onRefresh = {},
                    onAcceptTerms = {},
                    onSignOut = {},
                    onOpenUrl = {},
                    updateState = AppUpdateState.Downloaded,
                    onCompleteUpdate = { completed++ },
                )
            }
        }

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Restart"))
        compose.onNodeWithText("Restart").performClick()
        compose.runOnIdle { assertEquals(1, completed) }
    }
}
