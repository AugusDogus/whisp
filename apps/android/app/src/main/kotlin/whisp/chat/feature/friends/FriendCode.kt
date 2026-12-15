package whisp.chat.feature.friends

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import whisp.chat.R
import whisp.chat.core.addFriendLink
import whisp.chat.core.parseAddFriendLink
import java.io.File
import kotlin.coroutines.resume

/** What scanning a code gave. */
sealed interface FriendCodeScan {
    data class Found(val username: String) : FriendCodeScan

    /** A code, but not a `whisp://add/` link. */
    data object NotACode : FriendCodeScan

    /** Play services could not show the scanner (no Play services, or its module failed to install). */
    data object Failed : FriendCodeScan
}

/**
 * Scans with Google's code scanner, which brings its own camera UI and needs no
 * camera permission. [onResult] is not called when the person backs out.
 */
fun scanFriendCode(context: Context, onResult: (FriendCodeScan) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { barcode ->
            onResult(barcode.rawValue?.let(::parseAddFriendLink)?.let(FriendCodeScan::Found) ?: FriendCodeScan.NotACode)
        }
        .addOnFailureListener { onResult(FriendCodeScan.Failed) }
}

/** Finds a whisp code in a photo. */
fun interface FriendCodeReader {
    /** The username of the first whisp code in [photo], or null when there is none. */
    suspend fun username(photo: File): String?
}

/**
 * Reads photos with ML Kit, from a copy at most [MAX_SIDE] pixels on its long side.
 * A photo that can't be decoded or read has no code: the review simply offers none.
 */
class MlKitFriendCodeReader : FriendCodeReader {
    override suspend fun username(photo: File): String? {
        val bitmap = withContext(Dispatchers.IO) { decodeSmall(photo) } ?: return null
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
        )
        return try {
            suspendCancellableCoroutine { continuation ->
                scanner.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { codes ->
                        continuation.resume(codes.firstNotNullOfOrNull { it.rawValue?.let(::parseAddFriendLink) })
                    }
                    .addOnFailureListener { error ->
                        Log.w(TAG, "Reading a photo for a whisp code failed; the review offers no Add: ${error.javaClass.simpleName}")
                        continuation.resume(null)
                    }
            }
        } finally {
            scanner.close()
        }
    }

    private fun decodeSmall(photo: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(photo.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        return BitmapFactory.decodeFile(photo.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private companion object {
        const val TAG = "WhispFriendCode"
        const val MAX_SIDE = 2048
    }
}

/** Your code in a sheet: "My code", the QR, your @username and one line on what it's for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendCodeSheet(username: String, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        val link = remember(username) { addFriendLink(username) }
        FriendCode(username, link, Modifier.navigationBarsPadding().padding(bottom = 16.dp))
    }
}

/** [link]: `addFriendLink(username)`, passed in so previews and tests need no core. */
@Composable
fun FriendCode(username: String, link: String?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp),
    ) {
        Text(
            stringResource(R.string.add_friends_my_code),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            modifier = Modifier.semantics { heading() },
        )
        val label = stringResource(R.string.add_friends_code_label, username)
        // Black on white in both themes: scanners read dark modules on a light field.
        // The card's padding plus the code's own quiet modules keep it clear of the sheet.
        QrCode(
            text = link,
            modifier = Modifier
                .padding(top = 24.dp)
                .widthIn(max = 280.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .background(Color.White, MaterialTheme.shapes.extraLarge)
                .padding(12.dp)
                .semantics {
                    contentDescription = label
                    role = Role.Image
                },
        )
        Text(
            "@$username",
            style = MaterialTheme.typography.titleLargeEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 20.dp),
        )
        Text(
            stringResource(R.string.add_friends_code_body),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * [text] as a whisp code: dots for the data, rounded corner eyes and the flame
 * in a cleared center. Nothing when it is null or too long to encode.
 */
@Composable
private fun QrCode(text: String?, modifier: Modifier = Modifier) {
    val code = remember(text) { text?.let(FriendQr::of) }
    val flame = painterResource(R.drawable.whisp_flame)
    Canvas(modifier) {
        if (code == null) return@Canvas
        val cell = size.width / (code.size + 2 * FriendQr.QUIET)
        fun at(modules: Float) = (modules + FriendQr.QUIET) * cell
        for (y in 0 until code.size) {
            for (x in 0 until code.size) {
                if (code.dot(x, y)) drawCircle(Color.Black, cell * FriendQr.DOT / 2, Offset(at(x + 0.5f), at(y + 0.5f)))
            }
        }
        for ((x, y) in code.eyes) {
            drawRoundRect(
                Color.Black, Offset(at(x + 0.5f), at(y + 0.5f)), Size(6 * cell, 6 * cell),
                CornerRadius(2 * cell), style = Stroke(cell),
            )
            drawRoundRect(Color.Black, Offset(at(x + 2f), at(y + 2f)), Size(3 * cell, 3 * cell), CornerRadius(cell))
        }
        // The artwork pads the flame; scale it so the flame itself is [FriendQr.flame] tall.
        val height = code.flame * cell / FLAME_ART
        val width = height * flame.intrinsicSize.width / flame.intrinsicSize.height
        translate(at(code.size / 2f) - width / 2, at(code.size / 2f) - height / 2) {
            with(flame) { draw(Size(width, height), colorFilter = ColorFilter.tint(Color.Black)) }
        }
    }
}

/** How much of whisp_flame.png's height the flame fills (309 of 480 px), centered. */
private const val FLAME_ART = 309f / 480f

/**
 * A whisp code's layout, in modules. Encoded at the highest error correction so
 * scanners recover the data under the flame; [dot] leaves out the three eyes and
 * that cleared center, which are drawn as shapes.
 */
internal class FriendQr private constructor(private val bits: BitMatrix) {
    val size = bits.width

    /** The cleared center's width and height, tall like the flame and odd so it sits on the middle module. */
    val holeWidth = (size * 6 / 25) or 1
    val holeHeight = (size * 11 / 25) or 1

    /** The flame's height, half a module clear of the hole's edge. */
    val flame = holeHeight - 1f

    /** The top-left module of each eye. */
    val eyes = listOf(0 to 0, size - EYE to 0, 0 to size - EYE)

    fun dot(x: Int, y: Int): Boolean = bits[x, y] && !inEye(x, y) && !inHole(x, y)

    private fun inEye(x: Int, y: Int) = eyes.any { (ex, ey) -> x - ex in 0 until EYE && y - ey in 0 until EYE }

    private fun inHole(x: Int, y: Int) =
        x - (size - holeWidth) / 2 in 0 until holeWidth && y - (size - holeHeight) / 2 in 0 until holeHeight

    companion object {
        /** White modules around the code, inside the white card. */
        const val QUIET = 2

        /** A dot's diameter, in modules. */
        const val DOT = 0.9f
        private const val EYE = 7

        fun of(text: String): FriendQr? = try {
            val hints = mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H)
            FriendQr(QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints))
        } catch (_: WriterException) {
            null
        }
    }
}
