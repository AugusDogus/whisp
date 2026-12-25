package whisp.chat.feature.camera

import androidx.camera.video.VideoRecordEvent.Finalize
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingResultTest {
    @Test
    fun `a take the app stopped mid-recording is kept when it has footage`() {
        assertEquals(RecordingResult.Saved, RecordingResult.of(Finalize.ERROR_SOURCE_INACTIVE, recordedBytes = 1))
        assertEquals(RecordingResult.Failed, RecordingResult.of(Finalize.ERROR_SOURCE_INACTIVE, recordedBytes = 0))
    }

    @Test
    fun `finished takes are kept and broken ones are not`() {
        assertEquals(RecordingResult.Saved, RecordingResult.of(Finalize.ERROR_NONE, recordedBytes = 1))
        assertEquals(RecordingResult.Saved, RecordingResult.of(Finalize.ERROR_DURATION_LIMIT_REACHED, recordedBytes = 1))
        assertEquals(RecordingResult.Failed, RecordingResult.of(Finalize.ERROR_NO_VALID_DATA, recordedBytes = 0))
        assertEquals(RecordingResult.Failed, RecordingResult.of(Finalize.ERROR_ENCODING_FAILED, recordedBytes = 1))
    }
}
