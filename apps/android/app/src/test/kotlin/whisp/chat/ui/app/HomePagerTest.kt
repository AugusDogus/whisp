package whisp.chat.ui.app

import android.app.Application
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import kotlinx.coroutines.awaitCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HomePagerTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `visiting either end of the pager keeps the opposite tab ready`() {
        lateinit var pager: PagerState
        val mounted = mutableSetOf<TopLevel>()
        val removed = mutableListOf<TopLevel>()
        compose.setContent {
            pager = rememberPagerState(initialPage = TopLevel.Camera.ordinal) { TopLevel.entries.size }
            HomePager(pager, swipeable = true, onBack = null) { tab ->
                if (tab != TopLevel.Camera) {
                    DisposableEffect(tab) {
                        mounted.add(tab)
                        onDispose { removed.add(tab) }
                    }
                }
                Box(Modifier.fillMaxSize())
            }
        }
        compose.runOnIdle { assertEquals(setOf(TopLevel.Friends, TopLevel.Profile), mounted) }
        for (tab in listOf(TopLevel.Friends, TopLevel.Camera, TopLevel.Profile, TopLevel.Camera)) {
            compose.runOnIdle { pager.requestScrollToPage(tab.ordinal) }
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(tab.ordinal, pager.currentPage)
                assertEquals(emptyList<TopLevel>(), removed)
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the center cropped preview cannot cover Friends during a swipe or after settling`() {
        lateinit var pager: PagerState
        compose.mainClock.autoAdvance = false
        compose.setContent {
            pager = rememberPagerState(initialPage = TopLevel.Camera.ordinal) { TopLevel.entries.size }
            HomePager(pager, swipeable = true, onBack = null) { tab ->
                if (tab == TopLevel.Camera) {
                    // A tall screen makes the scaled preview wider than the camera page.
                    Box(Modifier.fillMaxSize().drawBehind {
                        drawRect(Color.Red, Offset(-size.width / 2, 0f), Size(2 * size.width, size.height))
                    })
                } else {
                    Box(Modifier.fillMaxSize().background(Color.Blue))
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        for (offset in listOf(0.5f, 0f)) {
            compose.runOnIdle { pager.requestScrollToPage(TopLevel.Friends.ordinal, offset) }
            compose.mainClock.advanceTimeBy(100)
            val pixels = compose.onRoot().captureToImage().toPixelMap()
            val boundary = (pixels.width * (1 - offset)).toInt()
            assertEquals(Color.Blue, pixels[boundary - 2, pixels.height / 2])
            if (offset > 0) assertEquals(Color.Red, pixels[boundary + 2, pixels.height / 2])
        }
    }

    @Test
    fun `quick returns keep the camera view attached but five seconds away releases it`() {
        lateinit var pager: PagerState
        val views = mutableListOf<View>()
        var detachments = 0
        var inView = false
        var chromeDisposals = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            pager = rememberPagerState(initialPage = TopLevel.Camera.ordinal) { TopLevel.entries.size }
            HomePager(pager, swipeable = true, onBack = null) { tab ->
                if (tab == TopLevel.Camera) {
                    val visible = LocalPageInView.current
                    SideEffect { inView = visible }
                    // The chrome stays composed; only the live surface comes and goes.
                    DisposableEffect(Unit) { onDispose { chromeDisposals++ } }
                    if (LocalCameraLive.current) AndroidView(
                        factory = { context ->
                            object : View(context) {
                                override fun onDetachedFromWindow() {
                                    detachments++
                                    super.onDetachedFromWindow()
                                }
                            }.also(views::add)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        fun move(tab: TopLevel) {
            compose.runOnIdle { pager.requestScrollToPage(tab.ordinal) }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { assertEquals(tab.ordinal, pager.currentPage) }
        }
        compose.mainClock.advanceTimeBy(100)
        for (side in listOf(TopLevel.Friends, TopLevel.Profile)) {
            move(side)
            compose.mainClock.advanceTimeBy(3_000)
            compose.runOnIdle {
                assertTrue(views.single().isAttachedToWindow)
                assertFalse(inView)
            }
            move(TopLevel.Camera)
            compose.runOnIdle {
                assertEquals(1, views.size)
                assertEquals(0, detachments)
                assertTrue(inView)
            }
        }
        move(TopLevel.Friends)
        compose.mainClock.advanceTimeBy(5_100)
        compose.runOnIdle { assertFalse(views.single().isAttachedToWindow) }
        move(TopLevel.Camera)
        compose.runOnIdle {
            assertEquals(2, views.size)
            assertEquals(0, chromeDisposals)
        }
    }

    @Test
    fun `the camera runs only from the first frame it is seen until five seconds after it leaves`() {
        lateinit var pager: PagerState
        var binds = 0
        var releases = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // Starts on Friends: the camera page is composed beside it, never seen.
            pager = rememberPagerState(initialPage = TopLevel.Friends.ordinal) { TopLevel.entries.size }
            HomePager(pager, swipeable = true, onBack = null) { tab ->
                if (tab == TopLevel.Camera) {
                    CameraLiveEffect(Unit) {
                        binds++
                        try {
                            awaitCancellation()
                        } finally {
                            releases++
                        }
                    }
                }
                Box(Modifier.fillMaxSize())
            }
        }
        fun move(tab: TopLevel, offset: Float = 0f) {
            compose.runOnIdle { pager.requestScrollToPage(tab.ordinal, offset) }
            compose.mainClock.advanceTimeBy(100)
        }
        compose.mainClock.advanceTimeBy(10_000)
        compose.runOnIdle { assertEquals(0, binds) }
        // A drag that shows a sliver of the camera starts it.
        move(TopLevel.Friends, 0.1f)
        compose.runOnIdle { assertEquals(1, binds) }
        move(TopLevel.Friends)
        compose.mainClock.advanceTimeBy(3_000)
        move(TopLevel.Camera)
        compose.runOnIdle { assertEquals(1 to 0, binds to releases) }
        move(TopLevel.Profile)
        compose.mainClock.advanceTimeBy(5_100)
        compose.runOnIdle { assertEquals(1 to 1, binds to releases) }
        move(TopLevel.Camera)
        compose.runOnIdle { assertEquals(2 to 1, binds to releases) }
    }
}
