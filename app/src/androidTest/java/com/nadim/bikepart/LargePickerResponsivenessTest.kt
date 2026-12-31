package com.nadim.bikepart

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.carts.CartProductPicker
import com.nadim.bikepart.ui.scanner.ScanManualPicker
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Main-looper responsiveness diagnostic for the two actual picker composables.
 * Uses synthetic immutable snapshots; timing is evidence, not a device-dependent assertion. */
class LargePickerResponsivenessTest {
    @get:Rule val compose = createComposeRule()

    private class MainHeartbeat {
        private val handler = Handler(Looper.getMainLooper())
        private val largest = AtomicLong()
        private val active = AtomicBoolean()
        private var last = 0L
        private val pulse = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                if (last != 0L) largest.accumulateAndGet(now - last, ::maxOf)
                last = now
                if (active.get()) handler.postDelayed(this, 16)
            }
        }
        fun start() { active.set(true); handler.post(pulse) }
        fun stop(): Long {
            active.set(false)
            handler.removeCallbacks(pulse)
            return largest.get()
        }
    }

    private fun measure(cartPicker: Boolean) {
        val initial = LargeCatalogSearchMeasurementTest().snapshot(50_000)
        val current = mutableStateOf(initial)
        val cart = Cart("synthetic-cart", 1, "", 0, emptyList())
        val selected = mutableListOf<String>()
        val searchLabel = if (cartPicker) "Search products for draft" else "Search products manually"
        val label = if (cartPicker) "cart" else "manual"
        val heartbeat = MainHeartbeat()
        heartbeat.start()
        val started = SystemClock.elapsedRealtime()
        try {
            compose.setContent {
                CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                    BikepartTheme(Appearance.Light) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            if (cartPicker) CartProductPicker(current.value, cart, false, null, { null }, {}, { id, _ -> selected.add(id) })
                            else ScanManualPicker(current.value, catalog = false, busy = false, loadPhoto = { null }, select = { selected.add(it) })
                        }
                    }
                }
            }
            fun await(text: String) = compose.waitUntil(30_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            val search = compose.onNodeWithContentDescription(searchLabel)
            search.assertIsDisplayed().assertIsEnabled()
            val fieldMs = SystemClock.elapsedRealtime() - started
            await(initial.products.first().title)
            val initialMs = SystemClock.elapsedRealtime() - started
            val exact = initial.products.last()
            val queryAt = SystemClock.elapsedRealtime()
            search.performTextInput(exact.sku)
            await(exact.title)
            val queryMs = SystemClock.elapsedRealtime() - queryAt
            compose.onNodeWithText(exact.title).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(exact.id), selected) }
            // A different snapshot with the same identity fields and product ID
            // must refresh labels/balance before allowing another selection.
            val updated = exact.copy(title = "Current replacement label", quantity = 7)
            compose.runOnIdle { current.value = initial.copy(products = initial.products.dropLast(1) + updated) }
            await(updated.title)
            compose.onNodeWithText(exact.title).assertDoesNotExist()
            compose.onNodeWithText(updated.title).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(exact.id, exact.id), selected) }
            Log.i("LargePickerResponsiveness", "picker=$label size=50000 fieldMs=$fieldMs initialMs=$initialMs queryMs=$queryMs mainMaxGapMs=${heartbeat.stop()}")
        } finally {
            heartbeat.stop()
        }
    }

    @Test fun cartPickerUsesCurrentSearchAndSnapshot() = measure(true)
    @Test fun manualPickerUsesCurrentSearchAndSnapshot() = measure(false)
}
