package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.LiveEditCounts
import com.nadim.bikepart.shop.OfflineStockAllocation
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.sync.OfflineSaleReview
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.settings.MoreScreen
import com.nadim.bikepart.ui.settings.SyncStatusRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class SyncStatusAccessibilityTest(
    private val appearance: Appearance,
    private val fontScale: Float,
) {
    companion object {
        private const val AUTOMATIC_HELP =
            "BikePart saves on this phone first. Sync runs automatically when the phone can connect to the shop."
        private const val MORE_SUPPORTING = "Automatic; open only to check progress"
        private const val INSUFFICIENT_STOCK_REASON = "Not enough stock on the other phone"

        private val INTERNAL_IDENTIFIERS = listOf(
            "internal-dataset-sentinel",
            "internal-product-sentinel",
            "internal-operation-sentinel",
            "internal-actor-sentinel",
            "insufficient-stock",
            "stock-changed",
            "missing-stock-head",
        )

        @JvmStatic
        @Parameterized.Parameters(name = "{0}-{1}")
        fun configurations(): List<Array<Any>> =
            listOf(Appearance.Light, Appearance.Dark).flatMap { mode ->
                listOf(1f, 2f).map { scale -> arrayOf<Any>(mode, scale) }
            }
    }

    @get:Rule
    val compose = createComposeRule()

    private val product = Product(
        id = "internal-product-sentinel",
        sku = "SKU-SENTINEL-987654",
        title = "Workshop brake pad",
        categoryId = "brakes",
        description = "Rear brake replacement",
        priceRupees = 250,
        quantity = 5,
    )
    private val shop = ShopSnapshot(
        categories = listOf(Category("brakes", "Brakes")),
        products = listOf(product),
        revision = 1,
        appearance = Appearance.Light,
        datasetId = "internal-dataset-sentinel",
        offlineStockAllocations = mapOf(
            product.id to OfflineStockAllocation("phone-code-sentinel", 2)
        ),
    )
    private val conflict = StockSyncOutboxRow(
        operationId = "internal-operation-sentinel",
        productId = product.id,
        actorUid = "internal-actor-sentinel",
        datasetId = "internal-dataset-sentinel",
        kind = "correction",
        payload = "{}",
        revision = 1,
        conflict = "insufficient-stock",
        remoteBalance = 3,
    )
    private val review = OfflineSaleReview(
        saleId = "receipt-sentinel-1",
        actorUid = "internal-actor-sentinel",
        datasetId = "internal-dataset-sentinel",
        payloadJson = """{"lines":[{"productId":"internal-product-sentinel","quantity":1}],"totalRupees":250}""",
    )
    private val stockSync = StockSyncOverview(
        pending = 2,
        pendingOfflineSales = 1,
        conflicts = listOf(conflict),
        activeOfflineDesignationId = "phone-code-sentinel",
        offlineSaleReviews = listOf(review),
    )
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun render(scrollable: Boolean = true, narrow: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            BikepartTheme(appearance) {
                CompositionLocalProvider(
                    LocalShopMembership provides TestShopSession.admin,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        if (scrollable) {
                            Column(Modifier.verticalScroll(rememberScrollState())) { content() }
                        } else if (narrow) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                Box(Modifier.width(320.dp).fillMaxHeight()) { content() }
                            }
                        } else content()
                    }
                }
            }
        }
    }

    @Composable
    private fun SyncStatus(
        stock: StockSyncOverview = stockSync,
        live: LiveSyncOverview = LiveSyncOverview(edits = LiveEditCounts(held = 3)),
        photo: ProductPhotoSyncStatus = ProductPhotoSyncStatus.Ready,
        snapshot: ShopSnapshot = shop,
    ) {
        SyncStatusRoute(
            shop = snapshot,
            liveSync = live,
            stockSync = stock,
            photoStatus = photo,
            busy = false,
            deviceDesignationId = "phone-code-sentinel",
            onAssignOfflineCheckout = { _, _, _, _, _ -> },
            onRetryStockChange = {},
            onReconcileOfflineSale = { _, _, _ -> },
            onRetireOfflineCheckout = { _, _, _ -> },
        )
    }

    @Composable
    private fun More() {
        MoreScreen(
            shop = shop,
            busy = false,
            onOpenAppearance = {},
            onGoogleAccount = {},
            onSyncStatus = {},
            onDeveloperOption = {},
            onCategories = {},
            onFindingLookups = {},
            onArchived = {},
            onSales = {},
            onReports = {},
            onTemplates = {},
            onBackups = {},
            updates = {},
        )
    }

    private fun assertNoInternalIdentifiers() {
        for (value in INTERNAL_IDENTIFIERS) {
            compose.onAllNodesWithText(value, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
            compose.onAllNodesWithContentDescription(
                value,
                substring = true,
                useUnmergedTree = true,
            ).assertCountEquals(0)
        }
    }

    private fun assertNoManualSyncControls() {
        for (label in listOf(
            "Catalog sync",
            "Publish catalog",
            "Publish local catalog",
            "Open shared catalog",
            "Shared catalog",
            "Connect photo sync",
            "Sync now",
            "Start sync",
        )) {
            compose.onAllNodesWithText(label, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    private fun assertClickableTargetsMeetMinimum() {
        val clickableNodes = compose.onAllNodes(
            hasClickAction(),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().filter {
            it.layoutInfo.isPlaced && it.boundsInRoot.width > 0f && it.boundsInRoot.height > 0f
        }
        assertTrue("Expected at least one clickable control", clickableNodes.isNotEmpty())
        val minimum = with(compose.density) { 48.dp.toPx() }
        clickableNodes.forEach { node ->
            val bounds = node.boundsInRoot
            assertTrue(
                "Clickable control ${node.id} is narrower than 48dp: ${bounds.width}px " +
                    "with bounds $bounds and semantics ${node.config}",
                bounds.width >= minimum,
            )
            assertTrue(
                "Clickable control ${node.id} is shorter than 48dp: ${bounds.height}px " +
                    "with bounds $bounds and semantics ${node.config}",
                bounds.height >= minimum,
            )
        }
    }

    @Test
    fun connectionAndWaitingAreSeparateFromRejectedEdits() {
        val edits = mutableStateOf(LiveEditCounts())
        render(scrollable = false) {
            SyncStatus(StockSyncOverview(), LiveSyncOverview(active = true, enrolled = true, edits = edits.value))
        }
        compose.onNodeWithText("Photo sync is connected.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Live sync is active.").assertExists()
        compose.onNodeWithContentDescription("0 edits saved on this phone, not sent").assertExists()
        compose.onNodeWithContentDescription("0 edits queued to send").assertExists()
        compose.onNodeWithContentDescription("0 edits awaiting a server result").assertExists()
        compose.onNodeWithContentDescription("The server rejected 0 edits").assertExists()
        compose.onNodeWithText("Needs review").assertDoesNotExist()
        compose.runOnIdle { edits.value = LiveEditCounts(held = 1, queued = 2, awaitingResult = 3) }
        compose.onNodeWithContentDescription("1 edit saved on this phone, not sent").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("2 edits queued to send").assertExists()
        compose.onNodeWithContentDescription("3 edits awaiting a server result").assertExists()
        compose.onNodeWithText("Needs review").assertDoesNotExist()
        compose.runOnIdle { edits.value = edits.value.copy(rejected = 1) }
        compose.onNodeWithText("Needs review").assertExists()
        compose.onNodeWithContentDescription("The server rejected 1 edit").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("1 edit saved on this phone, not sent").assertExists()
        assertNoManualSyncControls()
    }

    @Test
    fun statusRemainsAccessibleAcrossThemesAndLargeText() {
        render(scrollable = false) { SyncStatus() }
        compose.onNodeWithContentDescription("1 stock change needs review").assertExists()
        compose.onNodeWithContentDescription("1 stock change waiting to sync").assertExists()
        compose.onNodeWithContentDescription("1 offline sale waiting to sync").assertExists()
        val resources = context.resources
        compose.onNodeWithText(resources.getString(R.string.sync_status)).assertIsDisplayed()
        compose.onNodeWithContentDescription("This phone has not confirmed live sync for the shop.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("This phone is not set up to send product edits yet.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("3 edits saved on this phone, not sent")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(product.title)
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.private_photo_ready))
            .performScrollTo()
            .assertIsDisplayed()

        assertNoInternalIdentifiers()

        compose.onNodeWithText(AUTOMATIC_HELP).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(INSUFFICIENT_STOCK_REASON, substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(
            resources.getString(R.string.stock_sync_offline_review_receipt, "receipt-sentinel-1"),
            substring = true,
        ).performScrollTo().assertIsDisplayed()
        val phoneLabel = resources.getString(R.string.offline_stock_this_phone, "phone-code-sentinel")
        val saveLabel = resources.getString(R.string.offline_stock_save_allocation)
        compose.onAllNodesWithText(phoneLabel).assertCountEquals(0)
        compose.onAllNodesWithText(saveLabel).assertCountEquals(0)
        compose.onNodeWithText(resources.getString(R.string.offline_stock_edit_allocation))
            .performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(phoneLabel).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(saveLabel).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.offline_stock_hide_allocation))
            .performScrollTo().assertIsDisplayed().performClick()
        compose.onAllNodesWithText(phoneLabel).assertCountEquals(0)
        compose.onAllNodesWithText(saveLabel).assertCountEquals(0)
        assertNoManualSyncControls()
    }

    @Test
    fun exactQueueArithmeticAndPhotoStatesRemainIndependent() {
        val photo = mutableStateOf(ProductPhotoSyncStatus.Retry)
        val live = mutableStateOf(LiveSyncOverview(active = true, enrolled = false,
            edits = LiveEditCounts(held = 51, queued = 2, awaitingResult = 3, rejected = 1, unsupportedRuntime = true)))
        val stock = mutableStateOf(stockSync.copy(pending = 3, pendingOfflineSales = 2,
            conflicts = listOf(conflict, conflict.copy(operationId = "internal-operation-sentinel-sale", kind = "sale"))))
        render(scrollable = false, narrow = fontScale >= 2f) { SyncStatus(stock.value, live.value, photo.value) }
        compose.onNodeWithContentDescription("51 edits saved on this phone, not sent").assertIsDisplayed()
        compose.onNodeWithContentDescription("2 edits queued to send").assertExists()
        compose.onNodeWithContentDescription("3 edits awaiting a server result").assertExists()
        compose.onNodeWithContentDescription("The server rejected 1 edit").assertExists()
        compose.onNodeWithText(context.getString(R.string.sync_unsupported_runtime)).assertExists()
        compose.onNodeWithText(context.getString(R.string.sync_rejection_help)).assertExists()
        compose.onNodeWithContentDescription("2 stock changes waiting to sync").assertExists()
        compose.onNodeWithContentDescription("1 offline sale waiting to sync").assertExists()
        compose.onNodeWithContentDescription("2 stock changes need review").assertExists()
        capture("pending-top")
        compose.onNodeWithText(context.getString(R.string.private_photo_retry)).performScrollTo().assertIsDisplayed()
        capture("pending-photo")
        compose.onNodeWithContentDescription("2 stock changes need review").performScrollTo().assertIsDisplayed()
        capture("pending-stock")
        val photoMessages = mapOf(
            ProductPhotoSyncStatus.Connect to R.string.private_photo_access_needed,
            ProductPhotoSyncStatus.AccountMismatch to R.string.private_photo_account_mismatch,
            ProductPhotoSyncStatus.Ready to R.string.private_photo_ready,
            ProductPhotoSyncStatus.Syncing to R.string.private_photo_syncing,
            ProductPhotoSyncStatus.Retry to R.string.private_photo_retry,
            ProductPhotoSyncStatus.Conflict to R.string.private_photo_conflict,
        )
        photoMessages.forEach { (status, message) ->
            compose.runOnIdle { photo.value = status }
            compose.onNodeWithText(context.getString(message)).performScrollTo().assertIsDisplayed()
        }
        compose.runOnIdle {
            live.value = LiveSyncOverview(active = fontScale < 2f, enrolled = fontScale < 2f)
            photo.value = if (fontScale < 2f) ProductPhotoSyncStatus.Ready else ProductPhotoSyncStatus.Connect
            stock.value = StockSyncOverview()
        }
        compose.onNodeWithContentDescription("0 edits saved on this phone, not sent").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("The server rejected 0 edits").assertExists()
        compose.onNodeWithText(context.getString(R.string.sync_rejection_help)).assertDoesNotExist()
        compose.onAllNodesWithText("All synced", substring = true).assertCountEquals(0)
        compose.onNodeWithText(context.getString(R.string.sync_product_edits_heading)).performScrollTo().assertIsDisplayed()
        capture(if (fontScale < 2f) "healthy-top" else "unconfirmed-top")
        compose.onNodeWithContentDescription(if (fontScale < 2f) "Live sync is active." else "This phone has not confirmed live sync for the shop.").performScrollTo().assertIsDisplayed()
        capture(if (fontScale < 2f) "healthy-connection" else "unconfirmed-connection")
        assertNoInternalIdentifiers()
        assertNoManualSyncControls()
    }

    @Test
    fun managedPhotoQueueAndStorageFullRemainVisibleOnDashboard() {
        val photo = mutableStateOf(ProductPhotoSyncStatus.Ready)
        val managed = shop.copy(managedPhotoMode = true, managedPhotoPendingCount = 2)
        render(scrollable = false, narrow = fontScale >= 2f) { SyncStatus(photo = photo.value, snapshot = managed) }
        val pending = context.resources.getQuantityString(R.plurals.managed_photo_pending_updates, 2, 2)
        compose.onNodeWithText(context.getString(R.string.private_photo_syncing)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(pending).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { photo.value = ProductPhotoSyncStatus.StorageFull }
        compose.onNodeWithText(context.getString(R.string.managed_photo_storage_full)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(pending).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { photo.value = ProductPhotoSyncStatus.Connect }
        compose.onNodeWithText(context.getString(R.string.managed_storage_connect_needed)).performScrollTo().assertIsDisplayed()
    }

    private fun capture(label: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        // The first screenshot can otherwise catch the activity window transition.
        android.os.SystemClock.sleep(400)
        val name = "sync-dashboard-$label-${appearance.name}-${fontScale.toInt()}"
        val output = java.io.File(context.getExternalFilesDir(null), "$name.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            output.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        instrumentation.uiAutomation.executeShellCommand("cp ${output.absolutePath} /data/local/tmp/$name.png")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    }

    @Test
    fun syncStatusEntryRemainsAdminOnly() {
        render {
            CompositionLocalProvider(LocalShopMembership provides com.nadim.bikepart.sync.ShopMembership(
                "synthetic-staff", com.nadim.bikepart.sync.ShopRole.Staff, com.nadim.bikepart.sync.ShopPermission.entries.toSet())) { More() }
        }
        compose.onNodeWithText(context.getString(R.string.sync_status)).assertDoesNotExist()
    }

    @Test
    fun statusControlsMeetMinimumTouchTarget() {
        val showingMore = mutableStateOf(false)
        render(scrollable = false) { if (showingMore.value) More() else SyncStatus() }
        assertClickableTargetsMeetMinimum()

        compose.runOnIdle { showingMore.value = true }
        compose.waitForIdle()
        assertClickableTargetsMeetMinimum()
    }

    @Test
    fun moreScreenOffersAccessibleSyncStatusEntry() {
        render { More() }
        val syncTitle = context.getString(R.string.sync_status)
        compose.onNodeWithText(syncTitle).assertIsDisplayed()
        compose.onNodeWithText(MORE_SUPPORTING).assertIsDisplayed()

        val row = compose.onNode(hasText(syncTitle) and hasClickAction()).fetchSemanticsNode()
        val minimum = with(compose.density) { 64.dp.toPx() }
        assertTrue(
            "Sync status row is shorter than 64dp: ${row.boundsInRoot.height}px " +
                "with bounds ${row.boundsInRoot}",
            row.boundsInRoot.height >= minimum,
        )

        assertNoInternalIdentifiers()
    }
}
