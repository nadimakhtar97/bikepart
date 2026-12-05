package com.nadim.bikepart.ui.scanner

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.BarcodeHistoryReader
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSecondaryButton

@Composable
internal fun BarcodeAssignmentHistory(
    shop: ShopSnapshot,
    code: String,
    purpose: ScanPurpose,
    history: BarcodeHistoryReader,
) {
    var cursors by remember { mutableStateOf(listOf(Long.MIN_VALUE)) }
    val after = cursors.last()
    key(after) {
        val page by remember { history.assignments(code, purpose, after) }.collectAsStateWithLifecycle(initialValue = null)
        if (page != null && cursors.size > 1) {
            ShopSecondaryButton(onClick = { cursors = cursors.dropLast(1) }) {
                Text(stringResource(R.string.barcode_history_older))
            }
        }
        page?.next?.let { next ->
            ShopSecondaryButton(onClick = { cursors = cursors + next }) {
                Text(stringResource(R.string.barcode_history_newer))
            }
        }
        val assignments = page?.rows.orEmpty()
        if (assignments.isNotEmpty()) ShopListGroup {
            assignments.forEachIndexed { index, assignment ->
                ShopListRow(
                    title = stringResource(
                        R.string.barcode_history_revision,
                        assignment.revision,
                        assignment.previousTarget?.let { shop.barcodeTargetLabel(it) } ?: stringResource(R.string.unassigned),
                        shop.barcodeTargetLabel(assignment.target),
                    ),
                    position = ShopListPosition(index, assignments.size),
                )
            }
        }
    }
}
