package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter

/** Keep the caller's paging state alive, but collect and compose records only while expanded. */
@Composable
internal fun ShopHistoryDisclosure(title: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        ShopListRow(
            title = title,
            onClick = { expanded = !expanded },
            role = Role.Button,
            accessibilityState = stringResource(
                if (expanded) R.string.product_history_expanded else R.string.product_history_collapsed,
            ),
            trailing = {
                Icon(shopIconPainter(R.drawable.ic_expand_more), contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp).rotate(if (expanded) 180f else 0f))
            },
            wrapText = true,
        )
        if (expanded) content()
    }
}
