package com.nadim.bikepart.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.nadim.bikepart.ui.ShopPredictiveDialog
import androidx.compose.ui.window.DialogProperties
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.DraftPhoto
import com.nadim.bikepart.ui.theme.shopIconPainter

@Composable
internal fun Modifier.viewPhoto(index: Int, open: (Int) -> Unit): Modifier {
    val label = stringResource(R.string.photos_view, index + 1)
    return semantics { contentDescription = label }.clickable { open(index) }
}

/** The pager keeps the same index after deletion, clamping to the previous page at the end. */
@Composable
internal fun ProductPhotoViewer(
    photos: List<DraftPhoto>,
    start: Int,
    load: PhotoLoader,
    close: () -> Unit,
    delete: ((Int) -> Unit)? = null,
) {
    if (photos.isEmpty()) return
    ShopPredictiveDialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        val pager = rememberPagerState(initialPage = start.coerceIn(photos.indices)) { photos.size }
        val current = pager.currentPage.coerceIn(photos.indices)
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) {
                        Icon(shopIconPainter(R.drawable.ic_close), stringResource(R.string.shared_close))
                    }
                    Text(stringResource(R.string.photos_position, current + 1, photos.size),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                    if (delete != null) IconButton(
                        enabled = !pager.isScrollInProgress,
                        onClick = { delete(current) },
                    ) {
                        Icon(shopIconPainter(R.drawable.ic_delete), stringResource(R.string.photos_delete))
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().testTag("photoPager")) { index ->
                    val item = photos[index]
                    ProductPhoto(item.reference, load, Modifier.fillMaxSize(), item.uri, decodeSize = 2048)
                }
            }
        }
    }
}
