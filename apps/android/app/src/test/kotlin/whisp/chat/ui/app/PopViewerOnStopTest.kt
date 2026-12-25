package whisp.chat.ui.app

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.feature.viewer.ViewerItem

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PopViewerOnStopTest {
    @get:Rule val compose = createComposeRule()

    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    /** State is saved right after the stop, with no recomposition in between. */
    @Test
    fun `the viewer has left the back stack by the time a stop returns`() {
        val viewer = Route.Viewer(listOf(ViewerItem("d1", "u1", "maya")))
        val friends = mutableListOf<NavKey>(Route.Friends, Route.Group("g1", "crew"), viewer)
        val navigator = Navigator(
            TopLevel.entries.associateWith { if (it == TopLevel.Friends) friends else mutableListOf<NavKey>(it.root) },
        )
        navigator.select(TopLevel.Friends)
        val owner = Owner()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { PopViewerOnStop(navigator, viewer) }
        }

        compose.runOnIdle {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            assertEquals(viewer, friends.last())
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            assertEquals(listOf(Route.Friends, Route.Group("g1", "crew")), friends)
        }
    }
}
