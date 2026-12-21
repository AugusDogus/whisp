package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.FriendActivity
import whisp.chat.core.MediaKind
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class FriendGlyphTest {
    @get:Rule val compose = createComposeRule()

    @Test fun receiptFillAndVideoMarkFollowOpenState() {
        val now = Instant.now()
        // Solid receipts use ink at their center. The video play mark reverses it.
        val cases = listOf(
            FriendActivity.Sent(MediaKind.PHOTO, now, opened = false) to true,
            FriendActivity.Sent(MediaKind.PHOTO, now, opened = true) to false,
            FriendActivity.Sent(MediaKind.VIDEO, now, opened = false) to false,
            FriendActivity.Sent(MediaKind.VIDEO, now, opened = true) to true,
            FriendActivity.Received(MediaKind.PHOTO, now, unread = true) to true,
            FriendActivity.Received(MediaKind.PHOTO, now, unread = false) to false,
            FriendActivity.Received(MediaKind.VIDEO, now, unread = true) to false,
            FriendActivity.Received(MediaKind.VIDEO, now, unread = false) to true,
        )
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                Column {
                    cases.forEachIndexed { index, (activity, _) ->
                        Box(Modifier.testTag("row$index").background(Color.White)) {
                            ActivityLine(activity, now)
                        }
                    }
                }
            }
        }
        val center = with(compose.density) { 9.dp.roundToPx() }
        val pixels = cases.indices.map { compose.onNodeWithTag("row$it").captureToImage().toPixelMap() }
        val ink = pixels.first()[center, pixels.first().height / 2]
        assertTrue(ink != Color.White)
        pixels.forEachIndexed { index, row ->
            assertEquals(cases[index].first.toString(), if (cases[index].second) ink else Color.White, row[center, row.height / 2])
            assertTrue("Missing accent in row $index", (0 until center * 2).any { row[it, row.height / 2] == ink })
        }
    }
}
