package whisp.chat.ui.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ScopedViewModelStoreTest {
    @get:Rule
    val compose = createComposeRule()

    class Probe : ViewModel() {
        var cleared = false

        override fun onCleared() {
            cleared = true
        }
    }

    @Test
    fun `leaving composition clears the scope and coming back starts fresh`() {
        var shown by mutableStateOf(true)
        val seen = mutableListOf<Probe>()
        compose.setContent {
            if (shown) {
                val probe = viewModel(viewModelStoreOwner = rememberScopedViewModelStoreOwner("signed-out")) { Probe() }
                if (seen.lastOrNull() !== probe) seen += probe
            }
        }

        compose.runOnIdle { shown = false }
        compose.runOnIdle { assertTrue(seen.single().cleared) }
        compose.runOnIdle { shown = true }
        compose.waitForIdle()

        assertNotSame(seen.first(), seen.last())
    }
}
