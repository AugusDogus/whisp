package whisp.chat.feature.camera

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ShutterButtonTest {
    @get:Rule
    val compose = createComposeRule()

    private val labels = ShutterLabels(
        photo = "take photo",
        capturing = "capturing",
        startRecording = "record video",
        stopRecording = "stop recording",
        recording = "recording",
    )

    @Test
    fun `while recording the click action is announced as stopping the recording`() {
        var stopped = 0
        compose.setContent {
            WhispTheme {
                ShutterButton(
                    state = ShutterState.Recording(progress = 0.25f),
                    enabled = true,
                    canRecord = true,
                    labels = labels,
                    onTap = {},
                    onHoldStart = {},
                    onHoldEnd = { stopped += 1 },
                )
            }
        }

        compose.onNodeWithContentDescription("stop recording")
            .assert(SemanticsMatcher("click labeled stop recording") { node ->
                node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == "stop recording"
            })
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, stopped)
    }
}
