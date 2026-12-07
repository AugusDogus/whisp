package whisp.chat.feature.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import java.io.File

/**
 * A stand-in for the camera that shows and captures real photos and videos from
 * a folder, for demos and design renders (the emulator's camera only films a
 * test scene). Only debug builds provide one (`whisp.chat.dev.DemoMode`); release
 * builds have no implementation at all.
 */
interface DemoCamera {
    /** What the lens "sees": the photo the next capture takes, or the clip being recorded. */
    @Composable
    fun Viewfinder(modifier: Modifier)

    /** Writes the current photo to [file] as a JPEG, then moves to the next one. */
    suspend fun capture(file: File): Boolean

    /** Writes the next clip to [file] and plays it until [stopRecording] or [maxDurationMs]. */
    suspend fun record(file: File, maxDurationMs: Long): RecordingResult

    fun stopRecording()
}
