package whisp.chat.feature.viewer

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import whisp.chat.ui.app.sharedAvatar
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.burnOut
import whisp.chat.ui.theme.WhispTheme

/** The decrypt hero's face, for tests: the bloom grows out of exactly where it is. */
internal const val DECRYPT_FACE_TAG = "decrypt-face"

/** The decrypt hero's halo, which the face is centered in. */
private val HeroHalo = 200.dp

/** One turn of the decrypt hero's cookie (iOS turns its ring at the same pace). */
private const val DECRYPT_TURN_MS = 2_600

/** A soft graphite lift on the ink, so nothing here is ever flat black. */
@Composable
internal fun Modifier.viewerBackdrop(): Modifier = background(WhispTheme.brand.ink).drawBehind {
    drawRect(
        Brush.radialGradient(
            0f to Color(0xFF26262B).copy(alpha = 0.9f),
            1f to Color.Transparent,
            center = Offset(size.width / 2, size.height * 0.42f),
            radius = size.maxDimension * 0.7f,
        ),
    )
}

/** Share one rotation across decryption and rendering, even while their faces overlap. */
@Composable
internal fun rememberOpeningTurn(): State<Float>? {
    if (!WhispTheme.ambientMotion) return null
    return rememberInfiniteTransition(label = "decrypt").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(DECRYPT_TURN_MS, easing = LinearEasing)),
        label = "turn",
    )
}

/** The shape spinning behind the sender doubles as the progress indicator. */
@Composable
internal fun BoxScope.OpeningHero(
    senderId: String?,
    name: String,
    imageUrl: String?,
    description: String,
    source: String? = null,
    turn: State<Float>? = rememberOpeningTurn(),
) {
    val brand = WhispTheme.brand
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    Box(
        modifier = Modifier
            .align(Alignment.Center)
            // Compiles the burn shader while the wait is visible anyway, so the first
            // burn starts on time (an exact pass-through until then).
            .burnOut({ 0f }, warm = WhispTheme.ambientMotion)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            },
        contentAlignment = Alignment.Center,
    ) {
        // The halo: faint accent light behind the cookie, so the hero glows rather
        // than sits. Faint because the viewer is always dark (spec 3.2).
        Box(
            Modifier
                .size(HeroHalo)
                .background(Brush.radialGradient(listOf(brand.signal.copy(alpha = 0.14f), Color.Transparent))),
        )
        Box(
            Modifier
                .size(132.dp)
                .graphicsLayer { rotationZ = turn?.value ?: 0f }
                .background(
                    Brush.sweepGradient(listOf(brand.signal, brand.signalLight, brand.signal, brand.signalLight, brand.signal)),
                    cookie,
                ),
        )
        if (senderId != null) {
            Avatar(
                name = name,
                id = senderId,
                imageUrl = imageUrl,
                size = 96.dp,
                modifier = Modifier
                    .sharedAvatar(source)
                    .testTag(DECRYPT_FACE_TAG),
            )
        }
    }
}
