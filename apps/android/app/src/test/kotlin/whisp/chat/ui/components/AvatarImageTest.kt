package whisp.chat.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.size.Size
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(DelicateCoilApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AvatarImageTest {
    @get:Rule
    val compose = createComposeRule()

    private val requests = mutableListOf<Pair<String?, Size>>()

    @After
    fun reset() = SingletonImageLoader.reset()

    @Test
    fun `a face asks for the same image at every size, so one load serves every screen`() {
        // Friends (64dp) and the send sheet (48dp) used to ask for different sizes: the
        // smaller cached bitmap did not count for the larger face, which loaded again
        // behind its monogram.
        val context = ApplicationProvider.getApplicationContext<Application>()
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(context)
                .components {
                    add(
                        object : Interceptor {
                            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                                requests += chain.request.memoryCacheKey to chain.size
                                return ErrorResult(null, chain.request, IllegalStateException("no network in tests"))
                            }
                        },
                    )
                }
                .build(),
        )
        compose.setContent {
            Column {
                Avatar("maya", "u1", "https://example.invalid/maya.png", size = 40.dp)
                Avatar("maya", "u1", "https://example.invalid/maya.png", size = 96.dp)
            }
        }
        compose.waitForIdle()

        assertEquals(2, requests.size)
        assertEquals(1, requests.distinct().size)
        assertEquals("https://example.invalid/maya.png", requests.first().first)
    }
}
