package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.ShopPredictiveDialog
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Keep the selected calendar dates in UTC at the picker boundary.
 * The calling screen still owns its applied filter and device-local query zone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShopDateRangeDialog(
    initialFrom: LocalDate?,
    initialUntil: LocalDate?,
    onDismiss: () -> Unit,
    onApply: (LocalDate, LocalDate) -> Unit,
) {
    val picker = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialFrom?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
        initialSelectedEndDateMillis = initialUntil?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
        initialDisplayMode = DisplayMode.Input,
    )
    ShopPredictiveDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(ShopSpacing.content),
            ) {
                DateRangePicker(
                    picker,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    showModeToggle = true,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.cancel))
                    }
                    TextButton(
                        enabled = picker.selectedStartDateMillis != null && picker.selectedEndDateMillis != null,
                        onClick = {
                            val from = Instant.ofEpochMilli(requireNotNull(picker.selectedStartDateMillis))
                                .atZone(ZoneOffset.UTC).toLocalDate()
                            val until = Instant.ofEpochMilli(requireNotNull(picker.selectedEndDateMillis))
                                .atZone(ZoneOffset.UTC).toLocalDate()
                            onApply(from, until)
                        },
                    ) { Text(stringResource(R.string.apply_dates)) }
                }
            }
        }
    }
}
