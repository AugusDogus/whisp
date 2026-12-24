package whisp.chat.dev

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import coil3.compose.AsyncImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import whisp.chat.BuildConfig
import whisp.chat.feature.camera.DemoCamera
import whisp.chat.feature.camera.RecordingResult
import whisp.chat.media.WhispPlayer
import java.io.File

/**
 * Debug-only demo mode, the Android side of iOS's `-WhispDemoMedia <dir>`: when
 * the app's demo folder holds `photo-*` images or `video-*` clips, the camera
 * shows and captures those instead of CameraX. Without files nothing changes.
 *
 *     adb shell mkdir -p /sdcard/Android/data/whisp.chat.dev/files/demo-media
 *     adb push photo-1.jpg video-1.mp4 /sdcard/Android/data/whisp.chat.dev/files/demo-media/
 *
 * Release builds compile `src/release/.../DemoMode.kt` instead, which has no
 * demo path (verified by `verifyReleaseHasNoDemoMode`).
 */
object DemoMode {
    const val previewReceipts = BuildConfig.PREVIEW_RECEIPTS

    internal fun receiptCore(context: Context, scope: kotlinx.coroutines.CoroutineScope) = if (previewReceipts) ReceiptCore(context, scope) else null

    /** The folder demo media is read from (app-specific external storage; adb can write it). */
    fun folder(context: Context): File? = context.getExternalFilesDir(FOLDER)

    fun camera(context: Context): DemoCamera? {
        val media = DemoMedia.read(folder(context)) ?: return null
        return FolderDemoCamera(media)
    }

    private const val FOLDER = "demo-media"
}

/** The still the demo camera shows as its scene (tests find it by this tag). */
internal const val DEMO_SCENE_TAG = "demo-scene"

/** The demo folder's photos and clips, each sorted by name. Null when it has neither. */
internal data class DemoMedia(val photos: List<File>, val videos: List<File>) {
    companion object {
        private val PhotoExtensions = setOf("jpg", "jpeg", "png", "webp")

        fun read(folder: File?): DemoMedia? {
            val files = folder?.listFiles()?.filter { it.isFile }.orEmpty().sortedBy { it.name }
            val photos = files.filter { it.name.startsWith("photo-") && it.extension.lowercase() in PhotoExtensions }
            val videos = files.filter { it.name.startsWith("video-") && it.extension.lowercase() == "mp4" }
            return if (photos.isEmpty() && videos.isEmpty()) null else DemoMedia(photos, videos)
        }
    }
}

private class FolderDemoCamera(private val media: DemoMedia) : DemoCamera {
    private var photoIndex by mutableIntStateOf(0)
    private var videoIndex = 0

    /** The clip playing while "recording", or null for the still. */
    private var recording by mutableStateOf<File?>(null)
    private var stop: CompletableDeferred<Unit>? = null

    private fun currentPhoto(): File? = media.photos.takeIf { it.isNotEmpty() }?.let { it[photoIndex % it.size] }

    @Composable
    override fun Viewfinder(modifier: Modifier) {
        val clip = recording
        val still = currentPhoto()
        Box(modifier) {
            when {
                // Until the clip's first frame, the scene stays (a starting player is black, for seconds on an emulator).
                clip != null -> Clip(clip, shutter = { still?.let { Scene(it) } })
                still != null -> Crossfade(still, label = "demo-still") { file -> Scene(file) }
                // Only clips: the next one loops, still, as the scene.
                else -> Clip(media.videos[videoIndex % media.videos.size])
            }
        }
    }

    @Composable
    private fun Scene(file: File) {
        AsyncImage(
            model = file,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().testTag(DEMO_SCENE_TAG),
        )
    }

    override suspend fun capture(file: File): Boolean {
        val source = currentPhoto() ?: return false
        val written = withContext(Dispatchers.IO) {
            runCatching {
                if (source.extension.lowercase() in setOf("jpg", "jpeg")) {
                    source.copyTo(file, overwrite = true)
                } else {
                    val bitmap = BitmapFactory.decodeFile(source.path) ?: error("Could not decode ${source.name}")
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                }
            }.isSuccess
        }
        photoIndex += 1
        return written
    }

    override suspend fun record(file: File, maxDurationMs: Long): RecordingResult {
        if (media.videos.isEmpty()) return RecordingResult.Failed
        val source = media.videos[videoIndex % media.videos.size]
        videoIndex += 1
        val copied = withContext(Dispatchers.IO) { runCatching { source.copyTo(file, overwrite = true) }.isSuccess }
        if (!copied) return RecordingResult.Failed
        val done = CompletableDeferred<Unit>()
        stop = done
        recording = source
        withTimeoutOrNull(maxDurationMs) { done.await() }
        recording = null
        stop = null
        return RecordingResult.Saved
    }

    override fun stopRecording() {
        stop?.complete(Unit)
    }
}

/** A clip looping silently, cropped like the viewfinder, with [shutter] until its first frame. */
@OptIn(UnstableApi::class)
@Composable
private fun Clip(file: File, shutter: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Color.Black)) }) {
    val context = LocalContext.current
    val player = remember(file) {
        WhispPlayer.create(context).apply {
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    ContentFrame(player = player, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), shutter = shutter)
}
