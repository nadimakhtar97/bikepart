package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopDatabase
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.reports.ReportsScreen
import com.nadim.bikepart.ui.sales.SalesHistory
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.junit.Rule
import org.junit.Test

class DateRangePresentationTest {
    @get:Rule val compose = createComposeRule()
    private val from = LocalDate.of(2026, 1, 1)
    private val until = LocalDate.of(2026, 2, 2)
    private val rangeLabel get() = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).let {
        from.format(it) + " – " + until.format(it)
    }

    @Test fun reportsOnlyApplyCompleteDatesAndCancelKeepsThePreviousRange() = withSession { session ->
        compose.setContent {
            BikepartTheme { ReportsScreen(session, onOpenReceiptDay = { _, _ -> }, onOpenProduct = {}, onOpenStockHealth = {}, canShare = { false }) }
        }
        compose.onNodeWithText("Date range").performClick()
        compose.onNodeWithText("Apply dates").assertIsNotEnabled()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields.assertCountEquals(2)
        // Symmetric day/month values avoid dependence on US versus Indian input order.
        fields[0].performTextReplacement("01012026")
        compose.onNodeWithText("Apply dates").assertIsNotEnabled()
        fields[1].performTextReplacement("02022026")
        compose.onNodeWithText("Apply dates").assertIsEnabled().performClick()
        compose.onNodeWithText(rangeLabel).assertExists()
        compose.onNodeWithText("Date range").performClick()
        compose.onNodeWithText("Apply dates").assertIsEnabled()
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("")
        compose.onNodeWithText("Apply dates").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText(rangeLabel).assertExists()
    }

    @Test fun salesHistoryReopensThePrefilledRangeAndApplyPreservesBothDates() = withSession { session ->
        compose.setContent { BikepartTheme { SalesHistory(session, initialFrom = from, initialUntil = until) {} } }
        compose.onNodeWithText(rangeLabel).assertExists()
        compose.onNodeWithText("Date range").performClick()
        compose.onNodeWithText("Apply dates").assertIsEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText(rangeLabel).assertExists()
        compose.onNodeWithText("Date range").performClick()
        compose.onNodeWithText("Apply dates").performClick()
        compose.onNodeWithText(rangeLabel).assertExists()
    }

    private fun withSession(action: (SalesReadSession) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        Shop.staged(context, database, context.cacheDir).use { shop ->
            val member = ShopMembership("date-range-reader", ShopRole.Staff, setOf(ShopPermission.ReadSales))
            action(SalesReadSession(shop, member))
        }
    }
}
