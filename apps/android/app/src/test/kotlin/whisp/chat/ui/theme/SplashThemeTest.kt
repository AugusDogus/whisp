package whisp.chat.ui.theme

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.viewinterop.AndroidView
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.robolectric.annotation.GraphicsMode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import whisp.chat.MainActivity
import whisp.chat.R
import whisp.chat.screenshots.ScreenshotOptions
import androidx.core.splashscreen.R as SplashR

/**
 * The launch screen on every supported version (androidx core-splashscreen backports
 * the Android 12 splash to Android 10 and 11) uses the Expo splash colors and icon.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29], application = Application::class)
class SplashThemeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun attribute(attr: Int): TypedValue {
        val theme = context.resources.newTheme().apply { applyStyle(R.style.Theme_Whisp_Starting, true) }
        return TypedValue().also { theme.resolveAttribute(attr, it, true) }
    }

    @Test
    fun `the launcher activity starts with the splash theme`() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(R.style.Theme_Whisp_Starting, info.theme)
    }

    @Test
    fun `the splash hands over to the app theme`() {
        assertEquals(R.style.Theme_Whisp, attribute(SplashR.attr.postSplashScreenTheme).data)
    }

    @Test
    fun `the splash shows the Expo flame on the Expo light background`() {
        assertEquals(0xFFFAFAFA.toInt(), attribute(SplashR.attr.windowSplashScreenBackground).data)
        assertEquals(R.drawable.splash_icon_inset, attribute(SplashR.attr.windowSplashScreenAnimatedIcon).resourceId)
    }

    @Test
    fun `the splash uses the Expo dark background in dark mode`() {
        RuntimeEnvironment.setQualifiers("+night")
        assertEquals(0xFF171717.toInt(), attribute(SplashR.attr.windowSplashScreenBackground).data)
    }
}

/**
 * What core-splashscreen shows on Android 10 and 11: the starting theme's window
 * background (the Expo background, the flame, and the round icon mask).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class SplashScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) {
        compose.setContent {
            AndroidView(
                factory = { context ->
                    val theme = context.resources.newTheme().apply { applyStyle(R.style.Theme_Whisp_Starting, true) }
                    val background = TypedValue().also { theme.resolveAttribute(android.R.attr.windowBackground, it, true) }
                    View(context).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackground(context.resources.getDrawable(background.resourceId, theme))
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", ScreenshotOptions.compare)
    }

    @Test
    fun splashAndroid10() = capture("splash_android10")

    @Test
    @Config(qualifiers = "+night")
    fun splashAndroid10Dark() = capture("splash_android10_dark")
}
