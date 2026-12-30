package whisp.chat.push

import android.app.Application
import androidx.activity.ComponentDialog
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import whisp.chat.core.Account
import whisp.chat.core.CoreException
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.core.NotificationTarget
import whisp.chat.core.SessionState
import whisp.chat.data.UiError
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.testing.FakeCore
import whisp.chat.ui.app.AppState
import whisp.chat.ui.app.Navigator
import whisp.chat.ui.app.OpeningWhisp
import whisp.chat.ui.app.Route
import whisp.chat.ui.app.TopLevel
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NotificationOpensTest {
    @get:Rule val compose = createComposeRule()
    private val me = Account("me", "Alex", null, null)
    private val core = FakeCore().apply { session = SessionState.SignedIn(me) }
    private val opens = NotificationOpens(core)
    private val target = NotificationTarget.Whisp("u1", "d1")
    private val routes = mutableListOf<List<Route>>()

    @Test
    fun directTapShowsTheCachedSenderWhileWaitingForTheInbox() {
        opens.open(target)
        compose.setContent { WhispTheme { OpeningWhisp(opens, AppState.SignedIn(me), true) } }
        compose.onNodeWithContentDescription("Opening whisp").assertDoesNotExist()
        compose.runOnIdle { core.publishFriends(listOf(Friend("u1", "Avery", null, 1u))) }
        compose.onNodeWithContentDescription("Opening whisp from Avery").assertIsDisplayed()
        compose.onNodeWithText("Opening whisp").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(opens.pending)
    }

    @Test
    fun cancelDuringColdStartPreventsReplayAfterSignIn() = runTest {
        core.session = SessionState.Unknown
        opens.open(target)
        val request = requireNotNull(opens.pending)
        compose.setContent { WhispTheme { OpeningWhisp(opens, AppState.Loading, true) } }
        compose.onNodeWithText("Opening whisp").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Opening whisp").assertDoesNotExist()
        core.session = SessionState.SignedIn(me)
        opens.resolve(request, me.id, routes::add)
        assertNull(opens.pending)
        assertTrue(routes.isEmpty())
    }

    @Test
    fun systemBackDismissesTheRequestWithoutNavigating() {
        opens.open(NotificationTarget.GroupWhisp("g"))
        compose.setContent { WhispTheme { OpeningWhisp(opens, AppState.SignedIn(me), true) } }
        compose.onNodeWithText("Opening whisp").assertIsDisplayed()
        compose.runOnIdle {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog)
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithText("Opening whisp").assertDoesNotExist()
        assertNull(opens.pending)
    }

    @Test
    fun pendingTapExcludesOtherViewersAndLateResultsAfterCancel() = runTest {
        val nav = Navigator(
            stacks = TopLevel.entries.associateWith { mutableListOf(it.root) },
            openingMessage = { opens.pending?.isMessage == true },
        )
        val viewer = Route.Viewer(listOf(ViewerItem("other", "u2", "Other")))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        core.onRefreshInbox = { started.complete(Unit); release.await(); emptyList() }
        opens.open(target)
        val job = launch { opens.resolve(requireNotNull(opens.pending), me.id, nav::openNotification) }
        started.await()
        nav.push(Route.Camera, viewer)
        assertEquals(Route.Camera, nav.top)
        opens.cancel()
        nav.push(Route.Camera, viewer)
        release.complete(Unit)
        job.join()
        assertEquals(viewer, nav.top)
        assertNull(opens.pending)
    }

    @Test
    fun onlyNewestTapCanNavigateEvenIfTheFirstCompletesLast() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        core.onRefreshInbox = { started.complete(Unit); release.await(); emptyList() }
        opens.open(target)
        val first = requireNotNull(opens.pending)
        val job = launch { opens.resolve(first, me.id, routes::add) }
        started.await()
        opens.open(NotificationTarget.GroupWhisp("g"))
        opens.cancel(first)
        core.onRefreshInbox = { emptyList() }
        core.onGroups = { listOf(GroupSummary("g", "Crew", 2u, emptyList(), null, false, 1u)) }
        opens.resolve(requireNotNull(opens.pending), me.id, routes::add)
        release.complete(Unit)
        job.join()
        assertEquals(listOf(listOf(Route.Friends, Route.Group("g", "Crew"))), routes)
    }

    @Test
    fun rotationKeepsTheTapButLeavingTheAppDiscardsIt() = runTest {
        opens.open(target)
        val request = requireNotNull(opens.pending)
        opens.onStop(changingConfigurations = true)
        assertEquals(request, opens.pending)
        opens.onStop(changingConfigurations = false)
        opens.resolve(request, me.id, routes::add)
        assertTrue(routes.isEmpty())
        assertNull(opens.pending)
    }

    @Test
    fun sameTargetRetapOwnsTheResultAndOldDismissCallbacksAreIgnored() = runTest {
        opens.open(target)
        val original = requireNotNull(opens.pending)
        opens.open(target)
        opens.cancel(original)
        opens.resolve(original, me.id, routes::add)
        core.onRefreshInbox = { emptyList() }
        opens.resolve(requireNotNull(opens.pending), me.id, routes::add)
        assertEquals(listOf(listOf(Route.Friends)), routes)
    }

    @Test
    fun offlineRetryCannotCrossAccounts() = runTest {
        core.onRefreshInbox = { throw CoreException.Network("offline") }
        opens.open(target)
        opens.resolve(requireNotNull(opens.pending), me.id, routes::add)
        assertEquals(UiError.Offline, opens.pending?.error)
        compose.setContent { WhispTheme { OpeningWhisp(opens, AppState.SignedIn(me), true) } }
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("Opening whisp").assertIsDisplayed()
        core.session = SessionState.SignedIn(me.copy(id = "other"))
        opens.resolve(requireNotNull(opens.pending), "other", routes::add)
        assertNull(opens.pending)
        assertTrue(routes.isEmpty())
        core.session = SessionState.SignedOut
        opens.open(target)
        assertNull(opens.pending)
    }
}
