package whisp.chat.ui.app

import android.app.Application
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.SideEffect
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
        compose.mainClock.autoAdvance = false
        compose.setContent {
            pager = rememberPagerState(initialPage = TopLevel.Camera.ordinal) { TopLevel.entries.size }
            HomePager(pager, swipeable = true, onBack = null) { tab ->
                if (tab == TopLevel.Camera) {
                    val visible = LocalPageInView.current
                    SideEffect { inView = visible }
                    AndroidView(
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
        compose.runOnIdle { assertEquals(2, views.size) }
    }
}
