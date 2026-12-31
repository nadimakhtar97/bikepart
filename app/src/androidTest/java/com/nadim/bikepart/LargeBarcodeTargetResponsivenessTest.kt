package com.nadim.bikepart

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.ui.scanner.BarcodeLinker
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real screen diagnostic; no device-dependent timing threshold or real data. */
class LargeBarcodeTargetResponsivenessTest {
    @get:Rule val compose = createComposeRule()
    @Test fun exactSkuSearchAndSnapshotReplacementRemainCorrect() {
        val initial = LargeCatalogSearchMeasurementTest().snapshot(50_000)
        val current = mutableStateOf(initial, referentialEqualityPolicy())
        val saves = mutableListOf<BarcodeTarget>()
        val heartbeat = Handler(Looper.getMainLooper())
        val active = AtomicBoolean(true)
        val largest = AtomicLong()
        val pulse = object : Runnable {
            var last = 0L
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                if (last != 0L) largest.accumulateAndGet(now - last, ::maxOf)
                last = now
                if (active.get()) heartbeat.postDelayed(this, 16)
            }
        }
        heartbeat.post(pulse)
        val start = SystemClock.elapsedRealtime()
        fun await(text: String) = compose.waitUntil(60_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        try {
            compose.setContent {
                BikepartTheme(Appearance.Light) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BarcodeLinker(current.value, "1234567890123", false, {}, {}, { target, _ -> saves += target })
                    }
                }
            }
            val search = compose.onNodeWithText("Find barcode target")
            search.performScrollTo().assertExists()
            val field = SystemClock.elapsedRealtime() - start
            await("Product: ${initial.products.first().title}")
            val initialMs = SystemClock.elapsedRealtime() - start
            val exact = initial.products.last()
            val queryAt = SystemClock.elapsedRealtime()
            search.performTextInput(exact.sku)
            await("Product: ${exact.title}")
            val queryMs = SystemClock.elapsedRealtime() - queryAt
            compose.onNodeWithText("Product: ${exact.title}").performScrollTo().performClick()
            compose.onNodeWithText("Save barcode link").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(BarcodeTarget(BarcodeTargetKind.Product, exact.id)), saves) }
            // Independently allocated equal snapshot must not leave an async result stale.
            compose.runOnIdle { current.value = initial.copy(products = initial.products.map { it.copy() }) }
            await("Product: ${exact.title}")
            val updated = exact.copy(title = "Current replacement label", quantity = 7)
            compose.runOnIdle { current.value = initial.copy(products = initial.products.dropLast(1) + updated) }
            await("Product: ${updated.title}")
            compose.onNodeWithText("Product: ${exact.title}").assertDoesNotExist()
            compose.runOnIdle { current.value = initial.copy(products = initial.products.dropLast(1)) }
            await("No active products found. Use manual search to find or create a product first.")
            compose.onNodeWithText("Save barcode link").assertDoesNotExist()
            Log.i("LargeBarcodeTarget", "size=50000 fieldMs=$field initialMs=$initialMs queryMs=$queryMs mainMaxGapMs=${largest.get()}")
        } finally { active.set(false); heartbeat.removeCallbacks(pulse) }
    }
}
