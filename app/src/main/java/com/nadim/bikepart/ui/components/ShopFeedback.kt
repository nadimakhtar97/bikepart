package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun ShopEmptyState(title: String, description: String, icon: Int) {
    Column(Modifier.fillMaxWidth().padding(vertical = ShopSpacing.section),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(painterResource(icon), contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(ShopSpacing.content).size(24.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.semantics { heading() })
        Text(description, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(max = ShopSpacing.emptyStateMaxWidth))
    }
}

private val LocalErrorSnackbar = compositionLocalOf<SnackbarHostState?> { null }

@Composable
internal fun BoxScope.ErrorSnackbarHost(screen: Any = Unit, content: @Composable () -> Unit) {
    val state = remember(screen) { SnackbarHostState() }
    CompositionLocalProvider(LocalErrorSnackbar provides state, content = content)
    SnackbarHost(
        hostState = state,
        modifier = Modifier.align(Alignment.BottomCenter)
            .widthIn(max = ShopSpacing.bottomCardMaxWidth)
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            )
            .padding(ShopSpacing.content),
    ) { data ->
        Snackbar(snackbarData = data, modifier = Modifier.testTag("shop-error-snackbar"))
    }
}

/**
 * Short indeterminate waits (< ~5s, per the loading-indicator guidelines)
 * use the morphing Expressive loading indicator. `LoadingIndicator` is still
 * behind [ExperimentalMaterial3ExpressiveApi] in Material3 1.5.0, so the
 * opt-in is isolated in this wrapper — call sites never see it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ShopLoadingIndicator(modifier: Modifier = Modifier) {
    LoadingIndicator(modifier = modifier)
}

/**
 * Determinate, visible progress (downloads) uses the wavy Expressive linear
 * indicator; the fill stays truthful to [progress].
 */
@Composable
internal fun ShopProgressIndicator(progress: () -> Float, modifier: Modifier = Modifier) {
    LinearWavyProgressIndicator(progress = progress, modifier = modifier)
}

/** Indeterminate linear progress for verifying/checking states. */
@Composable
internal fun ShopIndeterminateProgressIndicator(modifier: Modifier = Modifier) {
    LinearWavyProgressIndicator(modifier = modifier)
}

@Composable
internal fun ErrorSnackbar(message: String?, blocking: Boolean = false, attempt: Any? = message) {
    val state = LocalErrorSnackbar.current ?: return
    LaunchedEffect(state, attempt, message, blocking) {
        if (!message.isNullOrBlank()) {
            state.showSnackbar(
                message = message,
                withDismissAction = !blocking,
                duration = if (blocking) SnackbarDuration.Indefinite else SnackbarDuration.Long,
            )
        }
    }
}
