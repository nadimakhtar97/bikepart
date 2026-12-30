package com.nadim.bikepart.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner

internal const val SHOP_BACK_TARGET_SCALE = 0.9f

internal data class ShopBackPreview(val progress: State<Float>, val swipeEdge: Int)

/** Framework animation duration scale, not a separate app preference. */
@Composable
internal fun shopMotionEnabled(): Boolean =
    (rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f

/** Non-route Back owners (selection, fullscreen dialogs, demo root).
 * Progress is visual only. The existing dismissal runs on completion, never
 * on progress or cancellation; the latest enabled flag also guards stale events.
 */
@Composable
internal fun rememberShopLocalBackPreview(enabled: Boolean, onBack: () -> Unit): ShopBackPreview {
    val state = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(state, isBackEnabled = enabled, onBackCompleted = {
        if (enabled) onBack()
    })
    return rememberShopBackPreview(state.transitionState, enabled)
}

@Composable
internal fun rememberShopBackPreview(
    transition: NavigationEventTransitionState,
    enabled: Boolean,
): ShopBackPreview {
    val systemMotionEnabled = shopMotionEnabled()
    val motion = enabled && systemMotionEnabled
    val event = (transition as? NavigationEventTransitionState.InProgress)?.latestEvent
    var lastEdge by remember { mutableIntStateOf(NavigationEvent.EDGE_LEFT) }
    val edge = event?.swipeEdge ?: lastEdge
    if (event != null) SideEffect { lastEdge = edge }
    val progress = animateFloatAsState(
        targetValue = if (motion) event?.progress?.coerceIn(0f, 1f) ?: 0f else 0f,
        // Track the finger immediately. Ease back only after cancellation.
        animationSpec = if (event != null || !motion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "shop back preview",
    )
    return ShopBackPreview(progress, edge)
}

internal fun Modifier.shopBackPreview(preview: ShopBackPreview): Modifier = graphicsLayer {
    val progress = preview.progress.value
    val scale = 1f - (1f - SHOP_BACK_TARGET_SCALE) * progress
    scaleX = scale
    scaleY = scale
    val direction = when (preview.swipeEdge) {
        NavigationEvent.EDGE_LEFT -> 1f
        NavigationEvent.EDGE_RIGHT -> -1f
        else -> 0f
    }
    translationX = direction * 12.dp.toPx() * progress
}

/** Fullscreen custom dialogs keep their own window and Back owner. Do not
 * intercept the underlying activity stack, apply dates, or delete photos.
 * Standard Material dialogs/sheets keep their built-in behavior.
 */
@Composable
internal fun ShopPredictiveDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest, properties = properties) {
        val owner = LocalView.current.findViewTreeNavigationEventDispatcherOwner()
        if (owner == null) {
            // The native dialog remains the fallback on unsupported hosts.
            content()
        } else {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                val preview = rememberShopLocalBackPreview(properties.dismissOnBackPress, onDismissRequest)
                Box(Modifier.fillMaxSize().shopBackPreview(preview)) { content() }
            }
        }
    }
}
