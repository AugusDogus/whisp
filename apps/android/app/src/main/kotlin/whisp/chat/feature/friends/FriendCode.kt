package whisp.chat.feature.friends

import android.content.Context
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import whisp.chat.R
import whisp.chat.core.addFriendLink
import whisp.chat.core.parseAddFriendLink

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

/** [text] as black QR modules; nothing when it is null or too long to encode. */
@Composable
private fun QrCode(text: String?, modifier: Modifier = Modifier) {
    val matrix = remember(text) { text?.let(::qrMatrix) }
    Canvas(modifier) {
        if (matrix == null) return@Canvas
        val cell = size.width / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) {
                    // A hair of overlap so neighboring modules never show a seam.
                    drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                }
            }
        }
    }
}

/** The modules for [text] with a 2-module quiet zone; the white card's padding adds the rest. */
internal fun qrMatrix(text: String): BitMatrix? = try {
    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
} catch (_: WriterException) {
    null
}
