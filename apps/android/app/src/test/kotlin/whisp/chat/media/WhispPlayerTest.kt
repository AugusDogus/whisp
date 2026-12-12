package whisp.chat.media

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class WhispPlayerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `plays as a movie and asks for audio focus`() {
        val player = WhispPlayer.create(context)
        try {
            assertEquals(C.USAGE_MEDIA, player.audioAttributes.usage)
            assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, player.audioAttributes.contentType)

            // Focus is only requested once there is something to play.
            player.setMediaItem(MediaItem.fromUri("file:///whisp.mp4"))
            player.prepare()
            player.playWhenReady = true
            val audio = shadowOf(context.getSystemService(AudioManager::class.java))
            // The request is made on the playback thread.
            val deadline = System.currentTimeMillis() + 5_000
            while (audio.lastAudioFocusRequest == null && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            assertNotNull(audio.lastAudioFocusRequest)
        } finally {
            player.release()
        }
    }
}
