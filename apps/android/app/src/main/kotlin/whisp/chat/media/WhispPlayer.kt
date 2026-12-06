package whisp.chat.media

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer

/** Players for whisp videos (review and viewer). */
object WhispPlayer {
    /**
     * A player that behaves like other media apps: it takes audio focus (pausing or
     * ducking music, pausing for calls) and pauses when headphones are unplugged.
     */
    fun create(context: Context): ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
}
