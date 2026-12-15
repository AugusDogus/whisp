package whisp.chat.dev

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.Account
import whisp.chat.feature.camera.CameraRoute
import whisp.chat.feature.camera.CameraViewModel
import whisp.chat.feature.camera.CaptureStore
import whisp.chat.testing.FakeCore
import whisp.chat.ui.app.HomePager
import whisp.chat.ui.app.TopLevel
import whisp.chat.ui.theme.WhispTheme
import java.io.File
import java.nio.file.Files

/**
 * The real camera route on the home pager, with demo media standing in for
 * CameraX: how much of it composes again as the pager swipes away and back.
 */
@OptIn(InternalComposeTracingApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CameraPageCompositionTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var demo: File
    private lateinit var captures: File

    /** Composable functions run since the last [take], by name. */
    private val runs = HashMap<String, Int>()
    private var counting = false

    private val tracer = object : CompositionTracer {
        override fun isTraceInProgress() = counting

        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            val name = info.substringBefore(" (").substringAfterLast('.')
            runs[name] = (runs[name] ?: 0) + 1
        }

        override fun traceEventEnd() = Unit
    }

    @Before
    fun setUp() {
        demo = checkNotNull(DemoMode.folder(app)).apply { mkdirs() }
        File(demo, "photo-1.jpg").writeBytes(byteArrayOf(0))
        captures = Files.createTempDirectory("whisp-captures").toFile()
        Composer.setTracer(tracer)
    }

    @After
    fun tearDown() {
        counting = false
        // Process-wide: never leave this test's tracer on for the next test class.
        Composer.setTracer(null)
        demo.deleteRecursively()
        captures.deleteRecursively()
    }

    private fun take(): Map<String, Int> = compose.runOnIdle { HashMap(runs).also { runs.clear() } }

    private fun scenes() = compose.onAllNodesWithTag(DEMO_SCENE_TAG).fetchSemanticsNodes().size

    private fun show(initial: TopLevel): PagerState {
        lateinit var pager: PagerState
        compose.mainClock.autoAdvance = false
        compose.setContent {
            WhispTheme(dynamicColor = false, reduceMotion = true) {
                pager = rememberPagerState(initialPage = initial.ordinal) { TopLevel.entries.size }
                HomePager(pager, swipeable = true, onBack = null) { tab ->
                    if (tab == TopLevel.Camera) {
                        CameraRoute(
                            viewModel = remember {
                                CameraViewModel(
                                    core = FakeCore(),
                                    captures = CaptureStore(captures),
                                    sends = { _, _ -> },
                                    captionBurner = { _, _, _, output, _ -> output.writeText("framed") },
                                )
                            },
                            account = Account("me", "Me", null, "me"),
                            sendNotices = emptyFlow(),
                            onOpenFriends = {},
                        )
                    } else {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        return pager
    }

    private fun PagerState.move(tab: TopLevel, offset: Float = 0f) {
        compose.runOnIdle { requestScrollToPage(tab.ordinal, offset) }
        compose.mainClock.advanceTimeBy(100)
    }

    @Test
    fun swipingAwayAndBackNeverComposesTheCameraRouteAgain() {
        val pager = show(TopLevel.Camera)
        assertEquals("demo media shows on first open", 1, scenes())
        counting = true
        take()

        // A drag that brings Friends partly in, then lets go back on the camera.
        pager.move(TopLevel.Friends, 0.5f)
        pager.move(TopLevel.Camera)
        val drag = take()
        pager.move(TopLevel.Friends)
        val leave = take()
        compose.mainClock.advanceTimeBy(1_000)
        pager.move(TopLevel.Camera)
        val warm = take()
        pager.move(TopLevel.Friends)
        compose.mainClock.advanceTimeBy(5_100)
        val linger = take()
        assertEquals("the demo scene leaves with the live camera", 0, scenes())
        pager.move(TopLevel.Friends, 0.5f)
        val coldDrag = take()
        pager.move(TopLevel.Camera)
        val cold = take()
        assertEquals("demo media shows again on return", 1, scenes())

        val phases = listOf(
            "drag" to drag, "leave" to leave, "warm_return" to warm, "linger" to linger,
            "cold_drag" to coldDrag, "cold_return" to cold,
        )
        for ((phase, counts) in phases) {
            println(
                "BENCH_ANDROID|camera_page_${phase}_compositions|route=${counts["CameraRoute"] ?: 0}" +
                    "|screen=${counts["CameraScreen"] ?: 0}|controls=${counts["ViewfinderControls"] ?: 0}" +
                    "|total=${counts.values.sum()}|top=${counts.entries.sortedByDescending { it.value }.take(8).joinToString(",") { "${it.key}:${it.value}" }}",
            )
        }
        for ((phase, counts) in phases) {
            assertEquals("CameraRoute runs while $phase", 0, counts["CameraRoute"] ?: 0)
            assertEquals("CameraScreen runs while $phase", 0, counts["CameraScreen"] ?: 0)
        }
    }

    @Test
    fun aPrecomposedCameraShowsNoViewfinderUntilItComesIntoView() {
        val pager = show(TopLevel.Friends)
        assertEquals("composed beside Friends, nothing live", 0, scenes())
        pager.move(TopLevel.Friends, 0.25f)
        assertEquals("live from the first frame it is seen", 1, scenes())
    }
}
