package whisp.chat.push

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import whisp.chat.core.NotificationTarget
import whisp.chat.ui.theme.WhispSignal

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class WhispNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `notifications use the violet signal accent`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WhispNotifications.createChannels(context)

        WhispNotifications.show(context, NotificationTarget.Whisp("u1", "d1"), "Avery", "sent you a whisp", "{}")

        val manager = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        assertEquals(WhispSignal.toArgb(), manager.allNotifications.single().color)
    }
}
