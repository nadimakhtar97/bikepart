package com.nadim.bikepart

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.stock.StockRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in, synthetic measurement of the actual Stock route rather than search CPU alone.
 * Timing is diagnostic; no device-dependent timing threshold. The loader records attempted
 * local cache reads and returns no image, so network and image decoding are not measured.
 */
class StockRenderingMeasurementTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fiveThousandProducts() = measure(5_000)
    @Test fun fiftyThousandProducts() = measure(50_000)

    private fun measure(size: Int) {
        val initial = LargeCatalogSearchMeasurementTest().snapshot(size)
        val snapshot = initial.copy(products = initial.products.mapIndexed { index, product ->
            // Stable synthetic IDs, no real product photos or app storage.
            product.copy(photo = PhotoReference(index.toString(16).padStart(64, '0'), 1))
        })
        val uniqueLoads = ConcurrentHashMap.newKeySet<PhotoReference>()
        val calls = AtomicInteger()
        val open = mutableListOf<String>()
        val start = SystemClock.elapsedRealtime()
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                    StockRoute(snapshot, false, rememberSaveableStateHolder(), 0, null, "",
                        loadPhoto = {
                            calls.incrementAndGet()
                            uniqueLoads.add(it)
                            null
                        }, onAdd = {}, onOpen = { open.add(it) }, onScan = {}, onProductAction = { _, _ -> })
                }
            }
        }
        fun awaitTitle(index: Int) = compose.waitUntil(60_000) {
            compose.onAllNodesWithText(snapshot.products[index].title).fetchSemanticsNodes().isNotEmpty()
        }
        fun record(phase: String, elapsed: Long, lastIndex: Int) {
            compose.waitForIdle()
            var previous = -1
            var stableSince = SystemClock.elapsedRealtime()
            // Count attempts after the local asynchronous loader settles, not
            // merely the first callback. This delay is outside elapsedMs.
            compose.waitUntil(10_000) {
                val current = calls.get()
                val now = SystemClock.elapsedRealtime()
                if (current != previous) {
                    previous = current
                    stableSince = now
                }
                now - stableSince >= 300
            }
            val lastVisible = compose.onNodeWithText(snapshot.products[lastIndex].title).isDisplayed()
            Log.i(TAG, "products=$size phase=$phase elapsedMs=$elapsed calls=${calls.get()} unique=${uniqueLoads.size} lastVisible=$lastVisible")
        }
        awaitTitle(0)
        compose.onNodeWithText("$size matching products").assertExists()
        // Allow IO-dispatched cache-miss callbacks to settle. No assertion that
        // all off-screen rows must load: a future lazy list may load fewer.
        compose.waitUntil(30_000) { uniqueLoads.isNotEmpty() }
        record("initial", SystemClock.elapsedRealtime() - start, 39)
        assertTrue(uniqueLoads.size <= 40)

        // The lazy list has one header, 40 product items and a footer.
        // Scroll to the footer rather than expecting off-screen nodes.
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(41)
        val more = compose.onNodeWithText("Show more products")
        more.assertIsDisplayed()
        val moreAt = SystemClock.elapsedRealtime()
        more.performClick()
        compose.waitUntil(60_000) {
            list.fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].rowCount == 82
        }
        record("expanded", SystemClock.elapsedRealtime() - moreAt, 79)
        assertTrue(uniqueLoads.size <= 80)
        // Preserve the newly admitted item's identity while scrolling to it.
        list.performScrollToIndex(80)
        compose.onNodeWithText(snapshot.products[79].title).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(snapshot.products[79].id), open) }
    }

    private companion object { const val TAG = "StockRenderingMeasurement" }
}
