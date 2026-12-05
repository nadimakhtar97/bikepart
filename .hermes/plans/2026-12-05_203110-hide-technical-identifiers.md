# Hide technical identifiers from normal shop views

## Goal

Remove SKU and internal product identifiers from ordinary BikePart screens so staff see
task-relevant product information without changing identity, search, scanning, stock, receipts, or
stored data.

## Current context and assumptions

- Workspace: `C:/Users/somyp/AndroidStudioProjects/bikepart`; inspected on 2026-12-05. The app is
  Kotlin/Compose Material 3, one Gradle module (`:app`), Room-first, with Firebase sync and separate
  Drive backup.
- Read `AGENTS.md`, `SETUP.md`, `GLOSSARY.md`, `docs/agents/domain.md`, `docs/ui-guidelines.md`, and
  `.agents/skills/android-cli/SKILL.md` before implementation. The only tracked nested agent guide
  found is under `.agents/skills/android-design-guidelines/`, not the application source tree.
- **Existing work must survive.** The inspected branch is `tmp/ai-studio-changes`, not a normal
  feature branch. Modified: `AGENTS.md`,
  `app/src/main/java/com/nadim/bikepart/ui/carts/CartEditorScreen.kt`,
  `app/src/main/java/com/nadim/bikepart/ui/carts/CartListScreen.kt`,
  `app/src/main/res/values/strings.xml`; staged deletion: `firestore-debug.log`. Do not reset,
  stash, switch branches, or commit these changes implicitly. The cart editor already has local
  removals of checkout/pause/discard buttons; do not restore or expand those changes in this task.
- `Product.id` and `Product.sku` are permanent data identities. `SaleLine.sku` is an immutable
  checkout snapshot. Removing rendered text is NOT permission to remove any of these fields.
- This plan interprets “unnecessary information” conservatively: hide technical product metadata
  from normal browsing and transaction views, not arbitrary business information. Do not remove
  category, fitment, shelf/bin, description, quantity, on-hand/other-cart quantities, selling/buying
  prices permitted by role, stock warnings, save errors, totals, dates, or actions.
- This is **presentation cleanup, not secrecy/security**. Users may still type a known SKU into
  search; a search field may then visibly contain their input.
- **Intentional exceptions:** keep SKU in label preview/printed artwork and explicit
  duplicate/conflicting-catalog identity review; keep exact manufacturer barcodes when
  linking/reassigning them; keep receipt references and cart numbers because staff use them for
  financial lookup. Keep device designation codes used to assign offline checkout and backup/restore
  provenance used to choose/verify a recovery target. These are necessary in those dedicated
  workflows, not ordinary product metadata. Do not silently hide safety-critical review context.
- `docs/ui-guidelines.md:388-390` currently requires SKU on product rows, and `:695` names SKU in
  cart details. The new request supersedes those presentation requirements; update the guidance with
  the implementation.
- No app build, device run, or environment readiness check was performed while planning. All
  verification outputs below are **expected outcomes**, not results already obtained.

## Architecture / proposed approach

Change text composition at the existing Compose presentation boundaries, reusing `StockProductRow`so
Stock, archive browsing, cart search, and manual scan selection all inherit the same quieter row. Do
not add preferences, database migrations, a visibility policy engine, generic redaction, or per-row
“advanced” controls. Replace raw missing-product-ID fallbacks with localized unavailable-record
text, while preserving explicit identity-dependent administrative workflows.

## Exact scope matrix

Paths below are workspace-relative; line references refer to the inspected working tree and may
shift.

| File                                                                                              | Change                                                                                  | Must remain                                                                                                         |
|---------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| `app/src/main/java/com/nadim/bikepart/ui/stock/StockSearch.kt:298-343`                            | Remove the `Text(product.sku, ...)` in `StockProductRow.status`                         | Category, quantity, price, photo, health/catalog-incomplete chips, menu, click semantics                            |
| `app/src/main/java/com/nadim/bikepart/ui/products/ProductDetails.kt:154`                          | Remove SKU text from descriptive section                                                | Description, attributes, opening stock/cost, fitment/locations, histories and actions                               |
| `app/src/main/java/com/nadim/bikepart/ui/carts/CartEditorScreen.kt:104-105`                       | Remove line SKU text only                                                               | All draft/save/quantity/price/remove behavior and existing local edits                                              |
| `app/src/main/java/com/nadim/bikepart/ui/carts/CartProductPickerScreen.kt:59-60`                  | Show category only, not `SKU · category`                                                | Selected title, availability, unit price, quantity entry, scan/add actions                                          |
| `app/src/main/java/com/nadim/bikepart/ui/receiving/StockArrivals.kt:35`                           | Remove `Text(product.sku)`                                                              | Current stock, quantity/cost/selling-price fields and validation                                                    |
| `app/src/main/java/com/nadim/bikepart/ui/scanner/ContextualScanner.kt:116`                        | Remove scanned product SKU text                                                         | Scanned title, on hand, purpose-specific actions and errors                                                         |
| `app/src/main/java/com/nadim/bikepart/ui/scanner/BarcodeLinker.kt:71-82,121-129`                  | Remove row SKU and SKU in target label; use unavailable labels instead of raw IDs       | Exact scanned barcode, selection/reassignment confirmation, target identity passed to callbacks                     |
| `app/src/main/java/com/nadim/bikepart/ui/sales/SaleReceipt.kt:70`                                 | Exclude `line.sku` from supporting text                                                 | Receipt ID, cart number, snapshot title/category/fitment/description and all monetary values                        |
| `app/src/main/java/com/nadim/bikepart/ui/catalogsync/SharedCatalog.kt:77-85`                      | Show price/stock/locations, not SKU                                                     | Pagination, cache/error behavior and subscription lifecycle                                                         |
| `app/src/main/java/com/nadim/bikepart/ui/catalogsync/CatalogSyncRoute.kt:110-111,142-145,268-272` | Missing-product labels instead of raw product IDs; category instead of cutover-list SKU | Conflict reason/balance, offline sale review receipt/actor, actionable controls, explicit duplicate review identity |
| `app/src/main/res/values/strings.xml`                                                             | Add unavailable labels; change shared catalog summary placeholders with its callers     | Keep `sku` and `catalog_compare_sku` resources for intentional exceptions                                           |
| `docs/ui-guidelines.md`                                                                           | Replace conflicting row/cart SKU guidance                                               | All unrelated Material/accessibility rules                                                                          |

Inherited coverage (do not duplicate row logic or edit unless a test demonstrates need):

- `app/src/main/java/com/nadim/bikepart/ui/products/ArchivedProducts.kt` uses `StockProductRow` and
  retains title/SKU matching.
- `app/src/main/java/com/nadim/bikepart/ui/scanner/ScanManualPicker.kt` uses `StockProductRow`.
- `app/src/main/java/com/nadim/bikepart/ui/checkout/Checkout.kt` resolves products by ID for
  calculations, not to display IDs; leave it alone.
- `app/src/main/java/com/nadim/bikepart/ui/scanner/BarcodeAssignmentHistory.kt` inherits
  human-readable labels through `barcodeTargetLabel`; keep assignment revision context.
- `app/src/main/java/com/nadim/bikepart/ui/backups/DriveBackupControls.kt`,
  `app/src/main/java/com/nadim/bikepart/ui/backups/PhoneReplacementControls.kt`, and
  `app/src/main/java/com/nadim/bikepart/ui/backups/BackupStorageControls.kt` contain deliberate
  recovery/selection context; leave unchanged in this bounded cleanup.
- Do not generically replace `CatalogSyncRoute.catalogValue` strings or strip UUID-looking
  substrings: that function also renders legitimate free text and explicit conflict comparisons.

## Implementation workflow

Each numbered edit/run below is a 2–5 minute focused action, excluding Gradle/device wait time.
Execute vertical slices: add **one** test, verify a meaningful RED, make its small production
change, verify GREEN, then proceed. Do not paste every test and make every production edit at once.

### 0. Establish a safe implementation workspace (read-only, 3 minutes)

Run from the root:

```sh
git status --short
git branch --show-current
git diff -- app/src/main/java/com/nadim/bikepart/ui/carts/CartEditorScreen.kt app/src/main/java/com/nadim/bikepart/ui/carts/CartListScreen.kt app/src/main/res/values/strings.xml
java -version
adb devices
```

Expected: identify current local changes, JDK 25, and a test target listed as `device` before
instrumentation. Read `SETUP.md` for API 37.1 and Build Tools 37.0.0. Do not print local Firebase
configuration, signing files, or credentials.

If the working tree is still dirty, obtain the user's decision about carrying forward those changes
or using a separate approved checkout before branch/commit actions. Normal implementation should be
on `feature/hide-technical-identifiers` based on `develop`; do not move the user's dirty working
tree to achieve that automatically. No commits are authorized by this plan alone. When
implementation/commits are authorized, commit each green slice with only its scoped hunks
(`git add -p`, never `git add .`).

Use only an approved synthetic-data device/emulator. Instrumentation can install the app; never run
the commands below against a live shop phone. With multiple connected devices, set `ANDROID_SERIAL`
to the approved serial first.

### 1. Add the reusable component-test fixture (3–5 minutes)

Create `app/src/androidTest/java/com/nadim/bikepart/ProductMetadataVisibilityTest.kt` with the
following scaffolding. This is test infrastructure; add the individual test methods in the later
slices. It uses public model constructors already in `shop/Shop.kt`, `shop/Carts.kt`, and
`shop/Sales.kt`; no Firebase calls, Room, or app activity session is required.

```kotlin
package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.carts.CartEditor
import com.nadim.bikepart.ui.carts.CartProductPicker
import com.nadim.bikepart.ui.products.ProductDetails
import com.nadim.bikepart.ui.receiving.StockArrivalForm
import com.nadim.bikepart.ui.sales.SaleReceipt
import com.nadim.bikepart.ui.scanner.BarcodeLinker
import com.nadim.bikepart.ui.scanner.barcodeTargetLabel
import com.nadim.bikepart.ui.stock.StockProductRow
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ProductMetadataVisibilityTest {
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
    private val cart = Cart(
        "internal-cart-sentinel", 1, "Test customer", 0,
        listOf(CartLine(product.id, 1, 250))
    )
    private val shop = ShopSnapshot(
        categories = listOf(Category("brakes", "Brakes")),
        products = listOf(product), revision = 1, appearance = Appearance.Light,
        carts = listOf(cart), datasetId = "test-dataset",
    )
    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            BikepartTheme(Appearance.Light) {
                CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { content() }
                }
            }
        }
    }
    private fun assertNoProductIdentifiers() {
        for (value in listOf(product.sku, product.id)) {
            compose.onAllNodesWithText(value, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
            compose.onAllNodesWithContentDescription(
                value,
                substring = true,
                useUnmergedTree = true
            )
                .assertCountEquals(0)
        }
    }
}
```

`BarcodeTarget` and `BarcodeTargetKind` are in `com.nadim.bikepart.shop` and are covered by the
wildcard import.

### 2. RED → GREEN: common product rows (3 minutes editing + runs)

Add this method inside `ProductMetadataVisibilityTest`:

```kotlin
@Test
fun stockRowHidesIdentifiersButKeepsBusinessSummary() {
    show { StockProductRow(shop, product, loadPhoto = { null }, onOpen = {}) }
    compose.onNodeWithText(product.title).assertExists()
    compose.onNodeWithText("Brakes", substring = true).assertExists()
    compose.onNodeWithText("₹250", substring = true).assertExists()
    assertNoProductIdentifiers()
}
```

RED command:

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.ProductMetadataVisibilityTest#stockRowHidesIdentifiersButKeepsBusinessSummary
```

Expected RED: assertion count is nonzero for `SKU-SENTINEL-987654`, not a compilation/device/setup
error.

GREEN edit in `app/src/main/java/com/nadim/bikepart/ui/stock/StockSearch.kt`: delete only this whole
`Text` call inside `StockProductRow.status`:

```kotlin
Text(
    product.sku, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
)
```

Keep the existing Column/FlowRow and chips; do not redesign row spacing. Rerun the exact command:
expected `BUILD SUCCESSFUL`, test passes. This covers the common renderer for Stock, archived
products, manual picker results, and cart search results. Conditional green commit message:
`Hide SKU in shared product rows`.

### 3. RED → GREEN: product details (3 minutes editing + runs)

Add:

```kotlin
@Test
fun productDetailsHideIdentifiersButKeepDescriptionAndStock() {
    show {
        ProductDetails(
            shop = shop, product = product, onEdit = {}, onManage = {},
            loadPhoto = { null }, busy = false, onCopy = {}, onTemplate = {},
            onCorrection = {}, onArchive = {}, onReceive = {}, onLabels = {},
            sellingPriceStatus = null, correctionHistory = {},
        )
    }
    compose.onNodeWithText(product.description).assertExists()
    compose.onNodeWithText("5 pieces").assertExists()
    assertNoProductIdentifiers()
}
```

Run the Task 2 command with method suffix`#productDetailsHideIdentifiersButKeepDescriptionAndStock`.
Expected RED: SKU is still present.

Delete only
`Text(stringResource(R.string.sku, product.sku), style = MaterialTheme.typography.bodyMedium)` from
`app/src/main/java/com/nadim/bikepart/ui/products/ProductDetails.kt`. Keep the divider: it still
separates attributes from opening-stock history. Rerun to GREEN.

Before the slice commit, update the old UI expectations without deleting persistence checks:

- `app/src/androidTest/java/com/nadim/bikepart/ArchivalWorkflowTest.kt:68`: replace the visible
  `SKU:` assertion with
  `compose.onAllNodesWithText("SKU:", substring = true, useUnmergedTree = true).assertCountEquals(0)`.
- `app/src/androidTest/java/com/nadim/bikepart/ShopWorkflowTest.kt`,
  `createEditAndReopenProductThroughTheApp`: replace extraction of SKU from Compose semantics with
  retrieval from Room, and compare the same SKU after reopening:

```kotlin
val context = ApplicationProvider.getApplicationContext<Context>()
val originalSku = kotlinx.coroutines.runBlocking {
    com.nadim.bikepart.shop.Shop.open(context).use {
        it.snapshot().products.single { p -> p.title == title }.sku
    }
}
```

At the old `compose.onNodeWithText(sku).assertExists()` location insert:

```kotlin
compose.onAllNodesWithText("SKU:", substring = true, useUnmergedTree = true).assertCountEquals(0)
kotlinx.coroutines.runBlocking {
    com.nadim.bikepart.shop.Shop.open(context).use {
        org.junit.Assert.assertEquals(
            originalSku,
            it.snapshot().products.single { p -> p.title == title }.sku
        )
    }
}
```

Use the existing `ApplicationProvider` and `Context` imports; the snippet declares its own
method-local context and fully qualifies coroutine/shop/assertion references. Do not remove its
edit/reopen/price-sync assertions.

Run:

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.ProductMetadataVisibilityTest,com.nadim.bikepart.ArchivalWorkflowTest,com.nadim.bikepart.ShopWorkflowTest
```

Expected GREEN: these tests pass, identifiers remain stable in Room but no longer render in details.
Conditional commit: `Hide SKU in product details and preserve identity coverage`.

### 4. RED → GREEN: cart lines (3 minutes editing + runs)

Add:

```kotlin
@Test
fun cartLineHidesIdentifiersButKeepsQuantityAndQuote() {
    show {
        CartEditor(
            shop, cart, CartDraft(cart), false, null,
            edit = { _, _, _ -> }, add = {}, dismissStockNotice = {}, retry = {}, reload = {})
    }
    compose.onNodeWithText(product.title).assertExists()
    compose.onNodeWithContentDescription("Pieces · ${product.title}").assertExists()
    assertTrue(
        compose.onAllNodesWithText("₹250", substring = true).fetchSemanticsNodes().isNotEmpty()
    )
    assertNoProductIdentifiers()
}
```

The multiple-match assertion is deliberate: unit price, line total, and cart total legitimately
repeat this amount.

Run Task 2 command with suffix `#cartLineHidesIdentifiersButKeepsQuantityAndQuote`. Expected RED:SKU
assertion fails after all useful-info assertions succeed. In
`app/src/main/java/com/nadim/bikepart/ui/carts/CartEditorScreen.kt` delete only:

```kotlin
Text(
    product.sku, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)
```

Rerun to GREEN. Do not remove on-hand/other-cart/quoted-price text, alter buffered drafts, fix
unrelated hardcoded strings, or touch the user's cart action changes. Conditional commit:
`Remove cart line SKU clutter`.

### 5. RED → GREEN: selected cart product (3 minutes editing + runs)

Add:

```kotlin
@Test
fun selectedCartProductShowsCategoryWithoutSku() {
    show { CartProductPicker(shop, cart, false, null, { null }, {}, { _, _ -> }) }
    compose.onNodeWithText(product.title).performClick()
    assertTrue(
        compose.onAllNodesWithText("Brakes", substring = true).fetchSemanticsNodes().isNotEmpty()
    )
    compose.onNodeWithText("On hand: 5 pieces").assertExists()
    assertNoProductIdentifiers()
}
```

Run Task 2 command with suffix `#selectedCartProductShowsCategoryWithoutSku`. Expected RED: selected
summary includes SKU even though common rows no longer do.

In `app/src/main/java/com/nadim/bikepart/ui/carts/CartProductPickerScreen.kt`, replace its
selected-product category `Text` with:

```kotlin
Text(
    shop.categories.single { it.id == product.categoryId }.name,
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
)
```

Rerun to GREEN. Conditional commit: `Simplify selected cart product summary`.

### 6. RED → GREEN: receiving (3 minutes editing + runs)

Add:

```kotlin
@Test
fun receivingHidesIdentifiersButKeepsCurrentStockAndFields() {
    show { StockArrivalForm(product, false, null, {}, { _, _, _ -> }) }
    compose.onNodeWithText(product.title).assertExists()
    compose.onNodeWithText("Current stock: 5 pieces").assertExists()
    assertNoProductIdentifiers()
}
```

Run Task 2 command with suffix `#receivingHidesIdentifiersButKeepsCurrentStockAndFields`. Check the
exact current-stock English string in `app/src/main/res/values/strings.xml` before running; if
different, construct the assertion through
`ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.current_stock_pieces, "5")`
instead of guessing English.

Expected RED: SKU present. Delete only `Text(product.sku)` from
`app/src/main/java/com/nadim/bikepart/ui/receiving/StockArrivals.kt`. Rerun to GREEN. Conditional
commit: `Hide receiving form SKU`.

### 7. RED → GREEN: receipt line metadata (3 minutes editing + runs)

Add:

```kotlin
@Test
fun receiptHidesProductIdentifiersButKeepsReceiptReferenceAndSnapshot() {
    val sale = Sale(
        "receipt-reference", cart.id, cart.number, "Test customer", 1_700_000_000_000L,
        1, 250, 300, 50,
        listOf(
            SaleLine(
                product.id, product.sku, "Original sale title", "Original category",
                "Original description", "Original fitment", 1, 250, 5, 4, -1
            )
        ),
    )
    show { SaleReceipt(sale, history = {}) }
    compose.onNodeWithText("Original sale title").assertExists()
    compose.onNodeWithText("Original description", substring = true).assertExists()
    compose.onNodeWithText(sale.id, substring = true).assertExists()
    assertNoProductIdentifiers()
}
```

Run Task 2 command with suffix `#receiptHidesProductIdentifiersButKeepsReceiptReferenceAndSnapshot`.
Expected RED: SKU inside a merged supporting string. In
`app/src/main/java/com/nadim/bikepart/ui/sales/SaleReceipt.kt`, change:

```kotlin
supporting = listOf(line.category, line.fitment, line.description)
    .filter { it.isNotBlank() }
    .joinToString(" · "),
```

Do not resolve historical text from `shop.products`, mutate a Sale, or remove its receipt ID. Rerun
to GREEN. Conditional commit: `Remove product SKU from receipt presentation`.

### 8. RED → GREEN: barcode targets and missing-record fallback (two 3–5 minute slices)

8a. Add:

```kotlin
@Test
fun barcodeTargetLabelUsesTitleWithoutSku() {
    show { Text(shop.barcodeTargetLabel(BarcodeTarget(BarcodeTargetKind.Product, product.id))) }
    compose.onNodeWithText(product.title).assertExists()
    assertNoProductIdentifiers()
}
```

Run with suffix `#barcodeTargetLabelUsesTitleWithoutSku`; expected RED: returned label includes SKU.
Change the product branch of `barcodeTargetLabel` in
`app/src/main/java/com/nadim/bikepart/ui/scanner/BarcodeLinker.kt` from formatted title/SKU to
`.let { it.title }`. Leave fallback until 8b. Rerun to GREEN.

8b. Add:

```kotlin
@Test
fun unavailableBarcodeTargetsDoNotExposeInternalIds() {
    show {
        Text(
            shop.barcodeTargetLabel(
                BarcodeTarget(
                    BarcodeTargetKind.Product,
                    "missing-product-id"
                )
            )
        )
        Text(
            shop.barcodeTargetLabel(
                BarcodeTarget(
                    BarcodeTargetKind.Template,
                    "missing-template-id"
                )
            )
        )
    }
    compose.onNodeWithText("missing-product-id").assertDoesNotExist()
    compose.onNodeWithText("missing-template-id").assertDoesNotExist()
    compose.onNodeWithText("Product unavailable").assertExists()
    compose.onNodeWithText("Template unavailable").assertExists()
}
```

Run with suffix `#unavailableBarcodeTargetsDoNotExposeInternalIds`; expected RED: missing IDs
rendered. Add these resources to `app/src/main/res/values/strings.xml` (check for duplicate names
first):

```xml

<string name="product_unavailable">Product unavailable</string><string name="template_unavailable">
Template unavailable
</string>
```

Replace the whole existing `barcodeTargetLabel` definition with:

```kotlin
@Composable
internal fun ShopSnapshot.barcodeTargetLabel(target: BarcodeTarget): String = when (target.kind) {
    BarcodeTargetKind.Product -> products.find { it.id == target.id }?.title
        ?: stringResource(R.string.product_unavailable)
    BarcodeTargetKind.Template -> templates.find { it.id == target.id }?.let {
        stringResource(R.string.template, it.catalog.title)
    } ?: stringResource(R.string.template_unavailable)
}
```

Rerun to GREEN. This fixes assignment-history label fallbacks as well.

8c. Add:

```kotlin
@Test
fun barcodeLinkResultsHideSkuButKeepBarcodeAndSelection() {
    show { BarcodeLinker(shop, "1234567890123", false, {}, {}, { _, _ -> }) }
    compose.onNodeWithText("1234567890123", substring = true).assertExists()
    compose.onNodeWithText(product.title, substring = true).performClick()
    assertNoProductIdentifiers()
}
```

Run with suffix `#barcodeLinkResultsHideSkuButKeepBarcodeAndSelection`; expected RED: SKU still in
row status. In `BarcodeLinker`, replace the complete product
`status = { Row(...) { StockHealthIndicator(product); Text(product.sku, ...) } }` assignment with:

```kotlin
status = { StockHealthIndicator(product) }
```

Remove `Row`, `Arrangement`, and `ShopSpacing` imports only if now unused. Keep
`.sku.contains(query, true)` search, selected target IDs, revision confirmation, exact barcode, and
callbacks unchanged. Rerun to GREEN. Conditional commits after 8a/b and 8c:
`Use readable barcode target labels`, `Simplify barcode linking product rows`.

### 9. RED → GREEN: scanned product summary (3–5 minutes editing + runs)

In `app/src/androidTest/java/com/nadim/bikepart/RoomCatalogEmulatorTest.kt`, helper
`verifyNativeScreens`, replace the assertion around line 1262:

```kotlin
compose.onAllNodesWithText(product.price.sku, substring = true, useUnmergedTree = true)
    .assertCountEquals(0)
```

This assertion runs after delivering an actual QR frame and checking product title/on-hand stock.
Run this class with the isolated catalog emulator configuration described in Tests/validation below.
Expected RED: scanner still shows SKU, not a skipped emulator test.

Then delete only `Text(target.product.sku)` from
`app/src/main/java/com/nadim/bikepart/ui/scanner/ContextualScanner.kt`. Run the same emulator
command to GREEN. Also run local `ScanWorkflowTest`; scanning/manual fallback/action behavior must
stay intact. No new scanner API or fake camera implementation is needed. Conditional commit:
`Hide SKU after product scans`.

### 10. RED → GREEN: catalog cutover list and missing product labels (three short slices)

Add imports to `ProductMetadataVisibilityTest.kt`:

```kotlin
import com.nadim.bikepart.ui.catalogsync.CatalogSyncRoute
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.sync.OfflineSaleReview
```

Add this helper inside the class. It renders the existing route directly; **do not wrap this route
in `show`**, because the route owns its scrolling container.

```kotlin
private fun showCatalog(
    sync: CatalogSyncOverview = CatalogSyncOverview(reviews = emptyList()),
    stock: StockSyncOverview = StockSyncOverview(),
) {
    compose.setContent {
        BikepartTheme(Appearance.Light) {
            CompositionLocalProvider(LocalShopMembership provides TestShopSession.admin) {
                CatalogSyncRoute(
                    shop = shop, sync = sync, stockSync = stock, busy = false,
                    deviceDesignationId = "test-phone-code",
                    onAssignOfflineCheckout = { _, _, _, _, _ -> },
                    onRetryStockChange = {}, onReconcileOfflineSale = { _, _, _ -> },
                    onRetireOfflineCheckout = { _, _, _ -> }, onDecision = { _, _ -> },
                )
            }
        }
    }
}
```

10a. Add:

```kotlin
@Test
fun cutoverProductsShowCategoryWithoutSku() {
    showCatalog(
        sync = CatalogSyncOverview(
            reviews = emptyList(),
            cutoverProductIds = setOf(product.id)
        )
    )
    compose.onNodeWithText(product.title).performScrollTo().assertIsDisplayed()
    assertNoProductIdentifiers()
}
```

Run with suffix `#cutoverProductsShowCategoryWithoutSku`; expected RED: cutover row SKU. In
`app/src/main/java/com/nadim/bikepart/ui/catalogsync/CatalogSyncRoute.kt` replace only
`supporting = product.sku` with:

```kotlin
supporting = shop.categories.single { it.id == product.categoryId }.name,
```

At `app/src/androidTest/java/com/nadim/bikepart/RoomCatalogEmulatorTest.kt:923`, replace the cutover
SKU visible assertion with:

```kotlin
compose.onAllNodesWithText(
    independent.products.single().sku,
    substring = true,
    useUnmergedTree = true
)
    .assertCountEquals(0)
```

Keep its existing `Independent pad` wait and all synchronization assertions. Rerun focused test to
GREEN.

10b. Add:

```kotlin
@Test
fun missingStockConflictProductUsesUnavailableLabel() {
    showCatalog(
        stock = StockSyncOverview(
            conflicts = listOf(
                StockSyncOutboxRow(
                    "test-operation", "missing-product-id", "test-admin", "test-dataset",
                    "arrival", "{}", 1, conflict = "test conflict", remoteBalance = 0
                ),
            )
        )
    )
    compose.onNodeWithText("Product unavailable", substring = true).performScrollTo()
        .assertIsDisplayed()
    compose.onAllNodesWithText("missing-product-id", substring = true, useUnmergedTree = true)
        .assertCountEquals(0)
}
```

Run with suffix `#missingStockConflictProductUsesUnavailableLabel`; expected RED: unavailable label
missing because raw ID is rendered. Change the title expression to:

```kotlin
val title = shop.products.firstOrNull { it.id == row.productId }?.title
    ?: if (row.kind == "sale") stringResource(R.string.stock_sync_sale)
    else stringResource(R.string.product_unavailable)
```

Rerun to GREEN. Keep conflict reason and remote balance.

10c. Add:

```kotlin
@Test
fun missingOfflineReviewProductUsesUnavailableLabel() {
    showCatalog(
        stock = StockSyncOverview(
            offlineSaleReviews = listOf(
                OfflineSaleReview(
                    "test-receipt", "test-admin", "test-dataset",
                    """{"lines":[{"productId":"missing-product-id","quantity":1}],"totalRupees":250}"""
                ),
            )
        )
    )
    compose.onNodeWithText("Product unavailable", substring = true).performScrollTo()
        .assertIsDisplayed()
    compose.onAllNodesWithText("missing-product-id", substring = true, useUnmergedTree = true)
        .assertCountEquals(0)
}
```

Run with suffix `#missingOfflineReviewProductUsesUnavailableLabel`; expected RED: raw ID fallback.
Change only:

```kotlin
val title = shop.products.firstOrNull { it.id == productId }?.title
    ?: stringResource(R.string.product_unavailable)
```

Rerun to GREEN. Keep receipt/actor review references and do not alter `review.saleId` passed to
reconciliation. Conditional commit for these green slices:
`Remove technical product metadata from catalog status views`.

### 11. Shared catalog display seam, then RED → GREEN (two 3–5 minute actions)

11a. The current `SharedCatalog` combines Firestore subscription with a small row. Extract only the
existing row body into this function **in the same file**,
`app/src/main/java/com/nadim/bikepart/ui/catalogsync/SharedCatalog.kt`, preserving existing behavior
first:

```kotlin
@Composable
internal fun SharedCatalogProduct(product: SharedProduct, position: ShopListPosition) {
    val summary = stringResource(
        R.string.shared_catalog_product,
        product.sku, indianNumber(product.priceRupees), indianNumber(product.onHand),
    )
    ShopListPanel(position, title = product.title) {
        Text(summary)
        if (product.locationNames.isNotEmpty()) Text(product.locationNames.joinToString())
    }
}
```

Replace the loop body with `SharedCatalogProduct(product, ShopListPosition(index, page.size))`. This
is a behavior-preserving test seam only; no new state, repository, or API. Compile with
`./gradlew :app:compileDebugKotlin`; expected `BUILD SUCCESSFUL`.

11b. Add imports to `ProductMetadataVisibilityTest.kt`:

```kotlin
import com.nadim.bikepart.sync.SharedProduct
import com.nadim.bikepart.ui.catalogsync.SharedCatalogProduct
import com.nadim.bikepart.ui.components.ShopListPosition
```

Add:

```kotlin
@Test
fun sharedCatalogShowsPriceStockAndLocationWithoutSku() {
    show {
        SharedCatalogProduct(
            SharedProduct(product.title, product.sku, 250, 5, listOf("Shelf A")),
            ShopListPosition.Single
        )
    }
    compose.onNodeWithText(product.title).assertExists()
    compose.onNodeWithText("Shelf A").assertExists()
    compose.onNodeWithText("₹250 · 5 on hand").assertExists()
    assertNoProductIdentifiers()
}
```

Run with suffix `#sharedCatalogShowsPriceStockAndLocationWithoutSku`; expected RED: old summary
includes SKU. In `app/src/main/res/values/strings.xml` change the existing resource (not the SKU
resource):

```xml

<string name="shared_catalog_product">₹%1$s · %2$s on hand</string>
```

Change `SharedCatalogProduct`'s `stringResource` arguments to
`indianNumber(product.priceRupees), indianNumber(product.onHand)` only. Update all translations of
that resource if any exist; source search during planning found it only in `values/strings.xml`.
Rerun to GREEN. No subscription, pagination, or SharedProduct wire-model edits. Conditional commit:
`Simplify shared catalog product summaries`.

### 12. Update documented presentation policy (2 minutes)

In `docs/ui-guidelines.md`, replace the existing product-row rule with:

> Product rows show title, category, combined quantity/price and meaningful stock status. Do not
> render permanent SKU or internal product IDs in ordinary browse, detail, cart, receiving,
> scanner-result or receipt-line views. Keep identifiers in data and search; show them only where the
> task requires identity verification, such as label preview/printing and duplicate catalog review.
> Preserve useful fitment and storage-location information.

Change the cart-detail sentence around line 695 to:

> Cart lines retain stock, other-cart demand and quoted unit price information without displaying
> SKU or internal product IDs.

Do not document expandable details as a new feature in this task: the current cart implementation
already shows those business values directly. Preserve unrelated UI guidance.

Run `git diff --check`: expected no output, exit 0. Conditional commit:
`Document task-focused product metadata visibility`.

## Tests / validation

### Test authoring corrections and anti-brittleness rules

- Test the actual Compose UI, not source text or a regex that searches Kotlin files. Search is an
  audit aid, not a regression test.
- The scaffolding intentionally uses standalone Compose tests, not `@HiltAndroidTest`:
  `TestShopSession.admin` is a value; no injected dependencies are required. Match existing
  runner/dependencies in `app/build.gradle.kts`.
- Task 4 already uses `assertTrue` for repeated amounts. Preserve that non-unique assertion; do not
  use a single-node matcher for a value repeated in the same view.

- Fix import/test syntax failures before recording RED. A compilation error, unavailable device,
  missing Firebase config, or skipped emulator is not a valid failing visibility test.
- Use unmerged-tree absence assertions, including content descriptions. Do not merely make text
  transparent, truncate it to zero, or hide it from screenshots while leaving it in accessibility
  semantics.
- For a lazy/scrolling route, first scroll the target row into composition and assert useful
  content, then assert identifier absence. This prevents a test passing because the target never
  rendered.
- Do not delete or weaken `LabelWorkflowTest` SKU assertions at lines 146 and 202: they are
  intentional label-preview checks.
- Keep model/search/backup tests that assert SKU is stable. Only obsolete **rendering** expectations
  change.

### Build and JVM checks

Run from the approved implementation checkout:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest
git diff --check
```

Expected: Gradle `BUILD SUCCESSFUL`; APK at `app/build/outputs/apk/debug/app-debug.apk`; no
whitespace errors. Missing JDK/SDK/local Firebase config is a blocker, not permission to modify
production config or invent results.

### Local instrumentation regression gate

After each vertical slice's RED/GREEN command, run the complete new test class. At the end run:

```sh
adb devices
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.ProductMetadataVisibilityTest,com.nadim.bikepart.ShopWorkflowTest,com.nadim.bikepart.ArchivalWorkflowTest,com.nadim.bikepart.CartWorkflowTest,com.nadim.bikepart.CheckoutWorkflowTest,com.nadim.bikepart.ScanWorkflowTest,com.nadim.bikepart.SearchWorkflowTest,com.nadim.bikepart.LabelWorkflowTest,com.nadim.bikepart.LabelPreviewTest,com.nadim.bikepart.UiRefinementWorkflowTest
```

Expected: selected classes pass; no test failure or unexpected skip. Review XML results under
`app/build/outputs/androidTest-results/connected/`, not only Gradle's final line. Verify label QR
payload/decoding and SKU persistence tests remain unchanged and pass. An emulator does not verify
USB printing; this task changes no print artwork or transport.

### Catalog emulator gate for modified integration expectations

Read `tools/firestore/README.md` and
`app/src/androidTest/java/com/nadim/bikepart/RoomCatalogEmulatorTest.kt` before configuring the
isolated fixture. Use `demo-bikepart-permissions`, isolated test package/config, and approved test
device; never seed production. When local Auth/Firestore emulator ports are 9099/8080, the
device-facing command is:

```sh
adb reverse tcp:9099 tcp:9099
adb reverse tcp:8080 tcp:8080
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.RoomCatalogEmulatorTest -Pandroid.testInstrumentationRunnerArguments.catalogAuthPort=9099 -Pandroid.testInstrumentationRunnerArguments.catalogFirestorePort=8080
```

Start the local emulator services through the repo's documented Firebase workflow before this
command. If configured ports differ, use their actual values consistently, not assumed defaults.
Expected: real tests execute and pass; a class skipped because port arguments/services are absent is
**not** a pass. Stop at setup blockers and report them; do not quietly drop Task 9 verification.

### Rendered screen and interaction audit (each row is a separate short check)

Use only synthetic records. Run the existing `UiRefinementWorkflowTest`/`ArchivalWorkflowTest`
theme/font loops and supplement with the following matrix at Light/Dark and 100%/200% font scale:

| Flow                          | Evidence/acceptance                                                                                                                    |
|-------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| Stock and archived list       | No SKU; name/category/stock/price readable; no empty SKU spacer line; health/catalog-incomplete chips retained                         |
| Product detail                | No SKU; description/attributes/fitment/bin/opening stock/history accessible; edit/receive/labels actions unchanged                     |
| Cart add/select/edit          | No SKU; name/category and quantities/prices retained; quantity input, save/retry, keyboard behavior unchanged                          |
| Receiving                     | No SKU; receive quantity, buying/selling prices, validation and save action still visible                                              |
| Scan and manual selection     | Real fixture QR reaches correct product; no rendered SKU; sale/receive/catalog actions retain behavior                                 |
| Barcode link/reassign/history | Exact external barcode retained; correct product/template selected; missing targets use unavailable labels; no raw missing product IDs |
| Receipt                       | Snapshot title/category/description/fitment retained; no line SKU; receipt ID, cart number, quantities, cash/change/total retained     |
| Shared/cutover catalog        | No ordinary SKU; price/stock/locations/category retained; duplicate identity review still exposes necessary comparison information     |
| Accessibility                 | No removed identifiers in semantics; useful actions still labelled; 48dp controls and TalkBack reading order intact                    |

Use `android layout` and `android screen capture -o <artifact-path>.png` per
`.agents/skills/android-cli/SKILL.md`; select the approved device when needed. Visually inspect
every captured image. Do not run live UI-inspection tools concurrently with instrumentation (Android
UI automation is shared). Include synthetic before/after screenshots for Stock, cart, and product
detail in handoff. Report TalkBack/device/USB hardware checks separately; never imply they ran if
unavailable.

### Final source audit (read-only)

Search `app/src/main/java/com/nadim/bikepart/ui` for `product.sku`, `line.sku`, `target.id`,
`row.productId`, and `?: productId`. Review every remaining *rendering* use rather than
blanket-removing all hits. Remaining acceptable SKU uses: search predicates, label
print/preview/artwork, explicit catalog duplicate/conflict comparison. IDs in keys, navigation,
callbacks, matching, payload decoding, receipt references, device-code assignment, backup provenance
and data lookups must remain.

Run `git diff --stat`, `git diff --check`, and inspect the full patch. Confirm no `shop/`, `sync/`
data protocol, schema, QR encoder, migrations, release, dependency, credentials, or production-rule
change slipped into this UI-only feature. Existing unrelated dirty files must not be staged with the
feature.

## Risks, tradeoffs, and open questions

1. **Same-name products are less distinguishable without SKU.** Preserve
   category/fitment/storage/description and stock/price. Do not automatically merge rows or change
   product matching. Duplicate/conflict identity review remains an exception; a broader redesign for
   same-name disambiguation is separate work.
2. **UI-guideline conflict is real.** Update the two explicit SKU guidance locations with the
   implementation; do not leave contradictory policy for the next developer.
3. **“Etc.” is not a mandate to strip every number or diagnostic.** This plan keeps financial
   references, safety warnings, backup provenance, actor/device codes used by explicit admin
   actions, and literal user-authored descriptions. If the user intends those to be hidden as well,
   obtain a specific follow-up decision rather than expanding scope during implementation.
4. **Unavailable labels trade diagnostic precision for readability.** Only replace raw
   missing-product/template fallback labels; do not hide conflict reasons or rewrite catalog
   comparison payloads. Actual callbacks still use original IDs.
5. **Potential pre-existing cart issues.** Local changes already remove cart actions; preserve and
   report unrelated baseline failures rather than “fixing” them opportunistically or restoring old
   UI.
6. **Build/device/emulator prerequisites are unverified.** Report exact setup blockers and executed
   checks. Never claim a pass from a skipped test or generated screenshot.
7. **Commit policy.** Frequent, green, scoped commits are the recommended implementation cadence,
   but only after user authorization and a safe branch/checkout decision; planning itself performs
   no branch, commit, push, emulator provisioning, install, or external action.

## Definition of done

- Every scope-matrix ordinary view hides SKU/internal product identifiers visually and from
  accessibility semantics.
- Shared row behavior covers archive/manual/cart list consumers without duplicate visibility logic.
- Labels, scanning identities, SKU search, permanent stored identities and immutable receipt
  snapshots remain functional and unchanged.
- Focused tests were observed RED for the expected visibility defect and GREEN after each minimal
  change; regression/build/lint/device gates are reported accurately.
- Necessary business data and explicit identity-verification exceptions remain available.
- UI guidance agrees with the new behavior; local user work remains intact; handoff includes changed
  paths, real verification outcomes, screenshots where available, and any remaining blockers.
