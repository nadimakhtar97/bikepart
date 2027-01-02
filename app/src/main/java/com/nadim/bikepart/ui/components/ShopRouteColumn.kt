package com.nadim.bikepart.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.ui.theme.ShopSpacing

internal val LocalShopRouteBack = compositionLocalOf<() -> Unit> { {} }

internal val ShopRouteScaffoldModifier: Modifier = Modifier.fillMaxSize()

@Composable
internal fun ShopRouteColumn(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    bottomSpacing: Dp = 0.dp,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.surface)
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            Column(
                modifier
                    .fillMaxWidth()
                    .widthIn(max = ShopSpacing.formWidth)
                    .verticalScroll(scrollState)
                    .padding(ShopSpacing.content)
                    .padding(bottom = bottomSpacing),
                verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
                content = content,
            )
        }
    }
}

/** A single lazy scroll owner with the same surface, width and insets as a shop route. */
@Composable
internal fun ShopRouteLazyColumn(
    state: LazyListState,
    contentPadding: PaddingValues,
    bottomSpacing: Dp,
    content: LazyListScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxSize()
            .background(colors.surface)
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().widthIn(max = ShopSpacing.formWidth),
                state = state,
                contentPadding = PaddingValues(
                    start = ShopSpacing.content,
                    end = ShopSpacing.content,
                    top = ShopSpacing.content,
                    bottom = ShopSpacing.content + bottomSpacing,
                ),
                content = content,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShopRouteAppBar(
    title: String,
    showBack: Boolean,
    enabled: Boolean = true,
    searchMode: Boolean = false,
    searchBar: (@Composable RowScope.() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val back = LocalShopRouteBack.current
    if (searchMode && searchBar != null) {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            verticalAlignment = Alignment.CenterVertically,
            content = searchBar,
        )
    } else {
        CenterAlignedTopAppBar(
            scrollBehavior = scrollBehavior,
            title = { Text(title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { if (showBack) ShopBackButton(onClick = back, enabled = enabled) },
            actions = { actions?.invoke() },
        )
    }
}
