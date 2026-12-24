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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.MediaKind
import whisp.chat.core.PendingSendState
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class FriendGlyphTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unreadCountsReplaceRowBadgesAndMatchTheTapAction() {
        val now = Instant.now()
        val paused = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.BLOCKED)
        val friend = Friend("maya", "Maya", null, 0u, activity = paused, unreadCount = 2u)
        var opened: Friend? = null
        val actions = FriendsActions(onOpenWhisps = { who, _ -> opened = who })
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                Column {
                    FriendRow(friend, MediaKind.PHOTO, 0, 3, now, actions)
                    FriendRow(friend.copy(id = "eli", name = "Eli"), MediaKind.VIDEO, 1, 3, now, actions)
                    FriendRow(friend.copy(id = "theo", name = "Theo", unreadCount = 3u), null, 2, 3, now, actions)
                }
            }
        }
        compose.onNode(hasText("2 new videos")).assertExists()
        compose.onNode(hasText("3 new whisps")).assertExists()
        compose.onNode(hasText("2") or hasText("3"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(hasText("Tap to retry", substring = true)).assertDoesNotExist()
        compose.onNode(hasText("2 new photos")).performClick()
        assertEquals(friend, opened)
    }

    @Test fun shapeShowsDirectionColorShowsMediaAndFillShowsOpenState() {
        val now = Instant.now()
        val cases = listOf(MediaKind.PHOTO, MediaKind.VIDEO, null).flatMap { kind ->
            val type = kind?.name?.lowercase() ?: "whisp"
            listOf(
                FriendActivity.Sent(kind, now, opened = false) to "Sent",
                FriendActivity.Sent(kind, now, opened = true) to "They opened",
                FriendActivity.Received(kind, now, unread = true) to "New $type",
                FriendActivity.Received(kind, now, unread = false) to "You opened",
            )
        }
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
        val size = with(compose.density) { 18.dp.roundToPx() }
        val glyphs = cases.mapIndexed { index, (_, label) ->
            val tag = "row$index"
            compose.onNode(hasAnyAncestor(hasTestTag(tag)) and hasText("$label · ", substring = true)).assertExists()
            val row = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
            val top = (row.height - size) / 2
            List(size * size) { pixel -> row[pixel % size, top + pixel / size] }
        }
        val (photo, video, unknown) = glyphs.chunked(4)
        for (i in 0..3) {
            // A video uses the same silhouette as a photo, with no play cutout.
            val center = (size / 2) * size + size / 2
            for (glyph in listOf(photo[i], video[i], unknown[i])) {
                assertEquals("Center fill for ${cases[i].first}", i % 2 == 0, glyph[center] != Color.White)
                val reference = unknown[i]
                for (pixel in reference.indices) {
                    // Ignore antialiased edges where color rounding can differ.
                    if (reference[pixel] == Color.White) assertTrue(glyph[pixel].green > 0.98f)
                    if (reference[pixel].green < 0.4f) assertTrue(glyph[pixel].green < 0.75f)
                }
            }
            val red = photo[i].minBy { it.green }
            val purple = video[i].minBy { it.green }
            assertTrue("Photo glyph should be red", red.red > red.blue && red.blue > red.green)
            assertTrue("Video glyph should be purple", purple.blue > purple.red && purple.red > purple.green)
            assertNotEquals(photo[i], unknown[i])
            assertNotEquals(video[i], unknown[i])
        }
        for ((sent, opened, received, seen) in listOf(photo, video, unknown)) {
            assertNotEquals(sent, received)
            assertNotEquals(opened, seen)
            assertTrue(sent.count { it != Color.White } > opened.count { it != Color.White })
            assertTrue(received.count { it != Color.White } > seen.count { it != Color.White })
        }
    }
}
