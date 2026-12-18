package whisp.chat.dev

import android.app.Application
import android.content.Intent
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.BuildConfig
import whisp.chat.MainActivity

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PreviewLinksTest {
    @Test
    fun devHandlesItsOwnDiscordRedirectAndSharedFriendLinks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun opensDev(url: String): Boolean {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
            return intent.resolveActivity(app.packageManager)?.className == MainActivity::class.java.name
        }

        assertTrue(opensDev("${BuildConfig.AUTH_CALLBACK_SCHEME}://auth/callback/attempt"))
        assertFalse(opensDev("whisp://auth/callback/attempt"))
        assertTrue(opensDev("whisp://add/maya"))
    }
}
