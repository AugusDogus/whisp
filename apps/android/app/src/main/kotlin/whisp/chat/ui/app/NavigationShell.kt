package whisp.chat.ui.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.core.Account
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.EmberBadge
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.theme.WhispTheme

/**
 * Space the navigation bar takes at the bottom of a screen drawn under it (the
 * pages of the home pager). Constant while the bar slides away, so the shutter
 * never jumps. Zero where the bar is laid out beside or below the content.
 */
val LocalNavigationBarSpace = staticCompositionLocalOf { 0.dp }

/** How the navigation chrome sits on the current screen. */
enum class ChromeMode {
    /** Solid bar below the content (screens pushed from Friends or Profile). */
    Docked,

    /**
     * The bar over the home pager (Friends, Camera, Profile), drawn over every page.
     * It stays put while the pages swipe and fades from solid to transparent as the
     * camera comes into view ([NavigationShell]'s `overMedia`).
     */
    Paged,

    /** No bar: recording or reviewing a capture. It slides away. */
    Hidden,

    /**
     * No bar: the viewer covers the whole screen, dark from its first frame. The bar
     * leaves at once rather than sliding away over it.
     */
    Covered,
    ;

    val showsBar: Boolean get() = this == Docked || this == Paged
}

/**
 * whisp's navigation suite: a [ShortNavigationBar] on phones and a collapsed
 * [WideNavigationRail] from 600dp, with Friends, Camera and Profile. Over the home
 * pager the bar is solid on Friends and Profile and transparent over the camera,
 * blending as the pages swipe; it slides away while recording, in review and in
 * the viewer.
 */
@Composable
fun NavigationShell(
    selected: TopLevel,
    chrome: ChromeMode,
    unreadCount: Int,
    account: Account,
    onSelect: (TopLevel) -> Unit,
    /** How much of the camera's media is under the [ChromeMode.Paged] bar: 0 none, 1 all. */
    overMedia: () -> Float = { 0f },
    content: @Composable () -> Unit,
) {
    val haptics = rememberWhispHaptics()
    val select = { tab: TopLevel ->
        if (tab != selected) haptics.tick()
        onSelect(tab)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 600.dp) {
            Row(Modifier.fillMaxSize()) {
                // Covered by the viewer, the rail is gone from the viewer's first frame.
                if (chrome != ChromeMode.Covered) AnimatedVisibility(
                    visible = chrome.showsBar,
                    enter = slideInHorizontally(MaterialTheme.motionScheme.defaultSpatialSpec()) { -it } + fadeIn(),
                    exit = slideOutHorizontally(MaterialTheme.motionScheme.defaultSpatialSpec()) { -it } + fadeOut(),
                ) {
                    WideNavigationRail {
                        TopLevel.entries.forEach { tab ->
                            WideNavigationRailItem(
                                selected = tab == selected,
                                onClick = { select(tab) },
                                railExpanded = false,
                                icon = { TabIcon(tab, tab == selected, unreadCount, account, Color.Unspecified) },
                                label = { Text(stringResource(tab.label)) },
                                colors = WideNavigationRailItemDefaults.colors(),
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            }
        } else {
            CompactShell(selected, chrome, unreadCount, account, select, overMedia, content)
        }
    }
}

@Composable
private fun CompactShell(
    selected: TopLevel,
    chrome: ChromeMode,
    unreadCount: Int,
    account: Account,
    onSelect: (TopLevel) -> Unit,
    overMedia: () -> Float,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var barHeight by remember { mutableStateOf(80.dp) }
    val motion = MaterialTheme.motionScheme
    val docked = chrome == ChromeMode.Docked
    // Docked content ends above the bar; the inset animates with the bar's slide.
    // An effects spec, not a spatial spring: a spring would overshoot below zero.
    // The pager's pages are drawn under the bar and pad themselves (LocalNavigationBarSpace).
    val barSpace by animateDpAsState(if (docked) barHeight else 0.dp, motion.defaultEffectsSpec(), label = "bar-space")
    // Covered, the viewer fills the screen at once: no strip of window while the space closes.
    val contentBottom = if (chrome == ChromeMode.Covered) 0.dp else barSpace
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalNavigationBarSpace provides if (docked) 0.dp else barHeight) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = contentBottom.coerceAtLeast(0.dp))
                    .consumeWindowInsets(WindowInsets.navigationBars),
            ) { content() }
        }
        val bar = updateTransition(chrome, label = "chrome")
        // Leaving, the bar keeps the look it had: hiding for the viewer or a recording,
        // the camera's transparent bar slides away as itself, never as the solid bar.
        val shown = if (bar.targetState.showsBar) bar.targetState else bar.currentState
        val media = { if (shown == ChromeMode.Paged) overMedia().coerceIn(0f, 1f) else 0f }
        // Covered by the viewer, the bar is gone from the viewer's first frame.
        if (chrome != ChromeMode.Covered) bar.AnimatedVisibility(
            visible = { it.showsBar },
            enter = slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
            exit = slideOutVertically(motion.defaultSpatialSpec()) { it } + fadeOut(motion.fastEffectsSpec()),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            // Over the camera, its own bottom scrim (under its controls) keeps the bar legible.
            val m = media()
            val scheme = MaterialTheme.colorScheme
            val ink = lerp(scheme.onSurfaceVariant, Color.White, m)
            ShortNavigationBar(
                containerColor = scheme.surfaceContainer.copy(alpha = 1f - m),
                contentColor = ink,
                modifier = Modifier.onSizeChanged { barHeight = with(density) { it.height.toDp() } },
            ) {
                val defaults = ShortNavigationBarItemDefaults.colors()
                val colors = ShortNavigationBarItemDefaults.colors(
                    selectedIconColor = lerp(defaults.selectedIconColor, Color.White, m),
                    selectedTextColorTopIconPosition = lerp(defaults.selectedTextColor, Color.White, m),
                    selectedIndicatorColor = lerp(defaults.selectedIndicatorColor, Color.White.copy(alpha = 0.22f), m),
                    unselectedIconColor = lerp(defaults.unselectedIconColor, Color.White.copy(alpha = 0.85f), m),
                    unselectedTextColor = lerp(defaults.unselectedTextColor, Color.White.copy(alpha = 0.85f), m),
                )
                TopLevel.entries.forEach { tab ->
                    ShortNavigationBarItem(
                        selected = tab == selected,
                        onClick = { onSelect(tab) },
                        icon = { TabIcon(tab, tab == selected, unreadCount, account, if (m > 0.5f) Color.White else Color.Unspecified) },
                        label = { Text(stringResource(tab.label)) },
                        colors = colors,
                    )
                }
            }
        }
    }
}

private val TopLevel.label: Int
    get() = when (this) {
        TopLevel.Friends -> R.string.nav_friends
        TopLevel.Camera -> R.string.nav_camera
        TopLevel.Profile -> R.string.nav_profile
    }

@Composable
private fun TabIcon(tab: TopLevel, selected: Boolean, unreadCount: Int, account: Account, ring: Color) {
    when (tab) {
        TopLevel.Friends -> {
            val description = if (unreadCount > 0) {
                pluralStringResource(R.plurals.inbox_new_count, unreadCount, unreadCount)
            } else {
                null
            }
            BadgedBox(
                badge = {
                    if (unreadCount > 0) {
                        EmberBadge(unreadCount, Modifier.semantics { description?.let { contentDescription = it } })
                    }
                },
            ) {
                Icon(if (selected) Icons.Rounded.Group else Icons.Outlined.Group, contentDescription = null)
            }
        }
        TopLevel.Camera -> Icon(if (selected) Icons.Rounded.PhotoCamera else Icons.Outlined.PhotoCamera, contentDescription = null)
        TopLevel.Profile -> {
            val color = if (ring == Color.Unspecified) MaterialTheme.colorScheme.onSecondaryContainer else ring
            Avatar(
                name = account.name,
                id = account.id,
                imageUrl = account.imageUrl,
                size = 24.dp,
                modifier = if (selected) Modifier.border(2.dp, color, CircleShape) else Modifier,
            )
        }
    }
}
