package whisp.chat.ui.app

import android.app.Activity
import android.app.Application
import androidx.activity.compose.LocalActivity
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

    private val viewer = Route.Viewer(listOf(ViewerItem("d1", "u1", "maya")))
    private val friends = mutableListOf<NavKey>(Route.Friends, Route.Group("g1", "crew"), viewer)
    private val owner = Owner()

    private fun show(activity: Activity) {
        val navigator = Navigator(
            TopLevel.entries.associateWith { if (it == TopLevel.Friends) friends else mutableListOf<NavKey>(it.root) },
        )
        navigator.select(TopLevel.Friends)
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalActivity provides activity) {
                PopViewerOnStop(navigator, viewer)
            }
        }
    }

    /** State is saved right after the stop, with no recomposition in between. */
    @Test
    fun `the viewer has left the back stack by the time a stop returns`() {
        show(Activity())

        compose.runOnIdle {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            assertEquals(viewer, friends.last())
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            assertEquals(listOf(Route.Friends, Route.Group("g1", "crew")), friends)
        }
    }

    /** The recreated activity pops it, which clears the view model kept for it. */
    @Test
    fun `a stop to recreate the activity keeps the viewer`() {
        show(object : Activity() {
            override fun isChangingConfigurations() = true
        })

        compose.runOnIdle {
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            assertEquals(viewer, friends.last())
        }
    }
}
