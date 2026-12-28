package com.nadim.bikepart.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent

internal enum class ShopRouteMotion { Forward, Back, Peer, Snap }

private val primaryScreens = setOf(Screen.Home, Screen.Stock, Screen.Carts, Screen.More)
private val immediateScreens = setOf(
    Screen.Scan, Screen.Create, Screen.Edit, Screen.TemplateForm,
    Screen.Cart, Screen.CartProducts, Screen.Checkout, Screen.Receipt,
    Screen.Labels, Screen.Backups, Screen.GoogleAccount, Screen.DeveloperOption,
)

/** The navigation axis expresses hierarchy, not the order of primary tabs.
 * Camera, payment, sensitive settings and system-owned workflows stay immediate.
 */
internal fun shopRouteMotion(from: Screen?, to: Screen?, popping: Boolean): ShopRouteMotion = when {
    from == null || to == null || from == to || from in immediateScreens || to in immediateScreens -> ShopRouteMotion.Snap
    from in primaryScreens && to in primaryScreens -> ShopRouteMotion.Peer
    popping -> ShopRouteMotion.Back
    else -> ShopRouteMotion.Forward
}

/** Reselecting the current primary destination must not reset its list or form.
 * Explicit search/filter shortcuts are separate navigation actions.
 */
internal fun shouldSelectPrimaryTab(route: Screen, selected: Screen, target: Screen): Boolean =
    route != target || selected != target

private const val MOTION_ROUTE = "bikepart.motion.route"
private val noMotion = EnterTransition.None togetherWith ExitTransition.None

/** Shared Navigation 3 boundary for all shop destinations. The routes still
 * share selected product/cart/form state, so only the active entry may compose
 * a live screen. Material motion is applied to that screen, never to duplicated
 * action/effect owners. Predictive Back moves the active surface before commit;
 * it does not compose an unsafe previous route with the current selection.
 */
@Composable
internal fun ShopNavigationDisplay(
    backStack: List<Screen>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    motionAllowed: Boolean = true,
    content: @Composable (Screen) -> Unit,
) {
    val currentContent = rememberUpdatedState(content)
    val currentRoute = rememberUpdatedState(backStack.lastOrNull())
    // Place the gate OUTSIDE the built-in saveable-state decorator. Disposing
    // the whole provider saves the inactive route; removing only its children
    // would unregister their rememberSaveable values before they can be saved.
    val activeOnly = remember {
        NavEntryDecorator<Screen> { entry ->
            if (entry.metadata[MOTION_ROUTE] == currentRoute.value) entry.Content()
        }
    }
    val saveable = rememberSaveableStateHolderNavEntryDecorator<Screen>()
    val motion = MaterialTheme.motionScheme
    val spatial = motion.fastSpatialSpec<IntOffset>()
    val effects = motion.fastEffectsSpec<Float>()
    val scale = motion.fastSpatialSpec<Float>()
    val distance = with(LocalDensity.current) { 12.dp.roundToPx() }
    val logicalDirection = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1

    fun transition(kind: ShopRouteMotion): ContentTransform = if (!motionAllowed) noMotion else when (kind) {
        ShopRouteMotion.Snap -> noMotion
        // A small effect, not a full crossfade: the outgoing live route is gone.
        ShopRouteMotion.Peer -> fadeIn(effects, initialAlpha = 0.92f) togetherWith ExitTransition.None
        ShopRouteMotion.Forward, ShopRouteMotion.Back -> {
            val direction = if (kind == ShopRouteMotion.Forward) logicalDirection else -logicalDirection
            (slideInHorizontally(spatial) { direction * distance } + fadeIn(effects, initialAlpha = 0.96f)) togetherWith
                ExitTransition.None
        }
    }

    NavDisplay(
        backStack = backStack,
        onBack = onBack,
        // A stable surface prevents the underlying window/theme from showing
        // through the small translation or the gesture preview.
        modifier = modifier.background(MaterialTheme.colorScheme.surface),
        entryDecorators = listOf(activeOnly, saveable),
        entryProvider = { key -> NavEntry(key, metadata = mapOf(MOTION_ROUTE to key)) { rendered -> currentContent.value(rendered) } },
        transitionSpec = {
            transition(shopRouteMotion(initialState.entries.lastOrNull()?.metadata?.get(MOTION_ROUTE) as? Screen,
                targetState.entries.lastOrNull()?.metadata?.get(MOTION_ROUTE) as? Screen, popping = false))
        },
        popTransitionSpec = {
            transition(shopRouteMotion(initialState.entries.lastOrNull()?.metadata?.get(MOTION_ROUTE) as? Screen,
                targetState.entries.lastOrNull()?.metadata?.get(MOTION_ROUTE) as? Screen, popping = true))
        },
        predictivePopTransitionSpec = { swipeEdge ->
            val kind = shopRouteMotion(initialState.entries.lastOrNull()?.metadata?.get(MOTION_ROUTE) as? Screen,
                targetState.entries.lastOrNull()?.metadata?.get(MOTION_ROUTE) as? Screen, popping = true)
            if (!motionAllowed || kind == ShopRouteMotion.Snap) noMotion else {
                val direction = if (swipeEdge == NavigationEvent.EDGE_RIGHT) -1 else 1
                EnterTransition.None togetherWith (scaleOut(scale, targetScale = 0.97f) +
                    slideOutHorizontally(spatial) { direction * distance } + fadeOut(effects, targetAlpha = 0.94f))
            }
        },
    )
}
