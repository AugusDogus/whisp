package whisp.chat.feature.viewer

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.testing.FakeCore

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ViewerRecreationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `rotating keeps the whisp open and leaving the app releases it`() {
        val releases = mutableListOf<String>()
        val core = FakeCore().apply {
            onOpenWhisp = { id -> OpenedWhisp(id, "m-$id", "u1", MediaKind.VIDEO, "/$id.mp4") }
            onAcknowledge = {}
            onRelease = { releases += it }
        }
        val viewModel = ViewerViewModel(core, listOf("d1"), CoroutineScope(Dispatchers.Unconfined))
        val scenario = compose.activityRule.scenario
        fun show() {
            scenario.onActivity { it.setContent { CloseWhenStopped(viewModel) } }
            compose.waitForIdle()
        }
        show()
        assertEquals(true, viewModel.state.value is ViewerUiState.Showing)

        scenario.recreate()
        show()
        assertEquals(true, viewModel.state.value is ViewerUiState.Showing)
        assertEquals(emptyList<String>(), releases)

        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(ViewerUiState.Closed, viewModel.state.value)
        assertEquals(listOf("d1"), releases)
    }
}
