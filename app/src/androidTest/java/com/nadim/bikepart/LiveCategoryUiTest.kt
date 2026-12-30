package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.CategoryAttribute
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeOption
import com.nadim.bikepart.ui.catalog.CategoryFieldManagement
import com.nadim.bikepart.ui.catalog.CategoryFieldActions
import com.nadim.bikepart.ui.catalog.ProductLookups
import com.nadim.bikepart.ui.products.ProductForm
import com.nadim.bikepart.ui.products.ProductFormInput
import com.nadim.bikepart.ui.products.ProductDetails
import com.nadim.bikepart.ui.products.ProductDetailActions
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.catalog.CategorySettings
import com.nadim.bikepart.ui.catalog.CategoriesRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Component rendering contracts, not application/Room/sync workflow verification. */
@RunWith(Parameterized::class)
class LiveCategoryUiTest(
    private val appearance: Appearance,
    private val fontScale: Float,
) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}-{1}")
        fun configurations(): List<Array<Any>> =
            listOf(Appearance.Light, Appearance.Dark).flatMap { mode ->
                listOf(1f, 2f).map { scale -> arrayOf<Any>(mode, scale) }
            }
    }

    @get:Rule val compose = createComposeRule()

    private val category = Category("brakes", "Brakes")
    private val shop = ShopSnapshot(
        categories = listOf(category), products = emptyList(), revision = 1,
        appearance = Appearance.Light, datasetId = "category-ui-fixture",
    )

    private fun show(member: ShopMembership = ShopMembership("sample-admin", ShopRole.Admin, emptySet()), route: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            BikepartTheme(appearance) {
                CompositionLocalProvider(
                    LocalShopMembership provides member,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        if (route) content() else Column(Modifier.verticalScroll(rememberScrollState())) { content() }
                    }
                }
            }
        }
    }

    @Test fun activeCategoryDeletionRequiresConfirmationAndExplainsRetainedData() {
        show { CategorySettings(shop, false, {}, { _, _ -> }) }
        // Establish useful content before looking for the missing lifecycle action.
        compose.onNodeWithText(category.name).assertExists()
        compose.onNodeWithContentDescription("Actions for ${category.name}")
            .performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete category?").assertIsDisplayed()
        compose.onNodeWithText(
            "Products, fields, receipts and stock are kept. This category will no longer be available for new products or fields."
        ).assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.onNodeWithText("Delete category?").assertDoesNotExist()
        compose.onNodeWithContentDescription("Rename ${category.name}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Actions for ${category.name}").performClick()
        compose.onNodeWithText("Rename ${category.name}").assertIsEnabled()
    }

    @Test fun categoryCreationKeepsRequiredNameLabelAndCallback() {
        var created: String? = null
        show(route = true) { CategoriesRoute(shop, false, {}, { _, _ -> }, { created = it }) }
        compose.onNodeWithText(category.name).assertExists()
        compose.onNodeWithText("New category").performClick()
        compose.onNode(hasText("New category") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Category name").assertIsDisplayed()
            .performTextReplacement("Workshop replacement parts")
        compose.onNode(hasText("Add category") and hasAnyAncestor(isDialog()))
            .assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("Workshop replacement parts", created) }
    }

    @Test fun deletedCategoryRemainsReachableButCannotBeRenamed() {
        var opened: String? = null
        var restored: String? = null
        show {
            CategorySettings(shop.copy(categories = listOf(category.copy(deleted = true))),
                false, { opened = it }, { _, _ -> }, onRestore = { restored = it })
        }
        compose.onNodeWithText(category.name).assertExists().performScrollTo().performClick()
        compose.runOnIdle { assertEquals(category.id, opened) }
        compose.onNodeWithContentDescription("Rename ${category.name}").assertDoesNotExist()
        compose.onNodeWithText("Deleted category", substring = true).assertExists()
        compose.onNodeWithContentDescription("Restore ${category.name}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Actions for ${category.name}")
            .performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Rename ${category.name}").assertDoesNotExist()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onNodeWithText("Restore ${category.name}").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(category.id, restored) }
    }

    @Test fun deletedCategoryFieldsRemainVisibleWithoutMutationControls() {
        val field = CategoryAttribute("pad-material", category.id, "Pad material", AttributeType.SingleChoice, false, "")
        show {
            CategoryFieldManagement(
                shop.copy(categories = listOf(category.copy(deleted = true)), attributes = listOf(field)),
                category.id, false, null, {},
                CategoryFieldActions({ _, _ -> }, { _, _, _ -> }, {}, {}, { _, _ -> }, { _, _, _ -> }),
            )
        }
        compose.onNodeWithText(field.name).assertExists()
        compose.onNodeWithText("Add field").assertDoesNotExist()
        compose.onNodeWithText("Make required").assertDoesNotExist()
        compose.onNodeWithText("Mark field inactive").assertDoesNotExist()
        compose.onNodeWithText("Replace field type").assertDoesNotExist()
        compose.onNodeWithText("Add option").assertDoesNotExist()
        compose.onNodeWithText("Deleted category", substring = true).assertExists()
    }

    @Test fun categoryRetirementDialogInvalidatesStaleTargetAndRevokedPermission() {
        val field = CategoryAttribute("position", category.id, "Position", AttributeType.SingleChoice, true, "")
        val front = AttributeOption("front", field.id, "Front")
        val back = AttributeOption("back", field.id, "Back")
        val initial = shop.copy(attributes = listOf(field), options = listOf(front, back))
        var current by mutableStateOf(initial)
        var member by mutableStateOf(ShopMembership("sample-admin", ShopRole.Admin, emptySet()))
        val writes = mutableListOf<String>()
        show {
            CompositionLocalProvider(LocalShopMembership provides member) {
                CategoryFieldManagement(current, category.id, false, null, {},
                    CategoryFieldActions({ _, _ -> }, { _, _, _ -> }, { writes.add(it) },
                        { writes.add(it) }, { _, _ -> }, { _, _, _ -> }))
            }
        }
        compose.onNodeWithContentDescription("Mark Front inactive").performScrollTo().performClick()
        compose.onNodeWithText("Mark Front inactive?").assertIsDisplayed()
        compose.onNodeWithText("Mark inactive").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { assertEquals(emptyList<String>(), writes); current = current.copy(options = listOf(front, back.copy(retired = true))) }
        compose.onNodeWithText("Mark Front inactive?").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mark Front inactive").performScrollTo().performClick()
        compose.onNodeWithText("Mark Front inactive?").assertIsDisplayed()
        compose.onNodeWithText("This is the last active option.", substring = true).assertExists()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.onNodeWithText("Mark field inactive").performScrollTo().performClick()
        compose.onNodeWithText("Mark Position inactive?").assertIsDisplayed()
        compose.runOnIdle { member = ShopMembership("sample-staff", ShopRole.Staff, emptySet()) }
        compose.onNodeWithText("Mark Position inactive?").assertDoesNotExist()
        compose.onNodeWithText("Mark field inactive").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mark Front inactive").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), writes) }
    }

    @Test fun ownerCannotRestoreDeletedCategory() {
        show(ShopMembership("sample-owner", ShopRole.Owner, com.nadim.bikepart.sync.ShopPermission.entries.toSet())) {
            CategorySettings(shop.copy(categories = listOf(category.copy(deleted = true))), false, {}, { _, _ -> })
        }
        compose.onNodeWithText(category.name).assertExists()
        compose.onNodeWithContentDescription("Restore ${category.name}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Actions for ${category.name}").assertDoesNotExist()
    }

    @Test fun staffCannotRestoreDeletedCategory() {
        show(ShopMembership("sample-staff", ShopRole.Staff, com.nadim.bikepart.sync.ShopPermission.entries.toSet())) {
            CategorySettings(shop.copy(categories = listOf(category.copy(deleted = true))), false, {}, { _, _ -> })
        }
        compose.onNodeWithText(category.name).assertExists()
        compose.onNodeWithContentDescription("Restore ${category.name}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Actions for ${category.name}").assertDoesNotExist()
    }

    @Test fun newProductCategoryDropdownExcludesDeletedCategories() {
        val retained = Category("retained", "Retained workshop category", deleted = true)
        show {
            ProductForm(
                shop.copy(categories = listOf(category, retained)), null, false, null, {},
                ProductLookups { _, _, _ -> }, { null }, {}, save = {},
            )
        }
        compose.onNodeWithText("Title (required)").assertExists()
        compose.onNodeWithText("Search categories").performScrollTo().performClick()
        compose.onNodeWithText(category.name).assertIsDisplayed()
        compose.onNodeWithText(retained.name).assertDoesNotExist()
    }

    @Test fun existingProductKeepsDeletedCategoryAndCanSaveOtherFields() {
        val item = Product("sample-pad", "SAMPLE-PAD", "Sample brake pad", category.id,
            "Original description", 250, 5)
        val retainedShop = shop.copy(categories = listOf(category.copy(deleted = true)), products = listOf(item))
        var saved: ProductFormInput? = null
        show {
            ProductForm(retainedShop, item, false, null, {}, ProductLookups { _, _, _ -> },
                { null }, {}, save = { saved = it })
        }
        compose.onNodeWithText(category.name).assertExists()
        compose.onNodeWithText(
            "This category was deleted. Its existing products and field values are kept. Choose an active category to move this product."
        ).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Title (required)").performScrollTo()
            .performTextReplacement("Updated brake pad")
        compose.onNodeWithText("Save product").scrollProductSaveIntoView().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(category.id, saved?.catalog?.categoryId)
            assertEquals("Updated brake pad", saved?.catalog?.title)
        }
    }

    @Test fun existingProductDetailKeepsDeletedCategoryLabelAndReceiveAction() {
        val item = Product("sample-pad", "SAMPLE-PAD", "Sample brake pad", category.id,
            "Retained product description", 250, 5)
        show {
            ProductDetailActions(item, false, onEdit = {})
            ProductDetails(
                shop = shop.copy(categories = listOf(category.copy(deleted = true)), products = listOf(item)),
                product = item, loadPhoto = { null }, busy = false,
                onCorrection = {}, onReceive = {},
                onLabels = {},
            )
        }
        compose.onNodeWithText(item.title).assertExists()
        compose.onNodeWithText(category.name, substring = true).assertExists()
        compose.onNodeWithContentDescription("More product actions").performClick()
        compose.onNodeWithText("Edit details").assertIsEnabled()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Receive stock").performScrollTo().assertIsEnabled()
    }

    @Test fun categoryRowOpensForReadOnlyStaffWithoutMutationControls() {
        var opened: String? = null
        show(ShopMembership("read-only", ShopRole.Staff, emptySet())) {
            CategorySettings(shop, false, { opened = it }, { _, _ -> error("Unexpected rename") })
        }
        compose.onNodeWithContentDescription("Actions for ${category.name}").assertDoesNotExist()
        compose.onNodeWithText(category.name).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(category.id, opened) }
    }

    @Test fun editableStaffUsesOneMenuWithoutOpeningRow() {
        var opened: String? = null
        show(ShopMembership("editor", ShopRole.Staff, setOf(com.nadim.bikepart.sync.ShopPermission.EditProducts))) {
            CategorySettings(shop, false, { opened = it }, { _, _ -> })
        }
        val menu = compose.onNodeWithContentDescription("Actions for ${category.name}")
        menu.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        menu.performClick()
        compose.onNodeWithText("Rename ${category.name}").assertIsEnabled()
        compose.onNodeWithText("Delete").assertIsEnabled()
        compose.runOnIdle { assertEquals(null, opened) }
    }

    @Test fun categoryRenameKeepsRequiredNameLabelAndStableIdentity() {
        var renamed: Pair<String, String>? = null
        show { CategorySettings(shop, false, {}, { id, name -> renamed = id to name }) }
        compose.onNodeWithText(category.name).assertExists()
        compose.onNodeWithContentDescription("Rename ${category.name}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Actions for ${category.name}")
            .performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Rename ${category.name}").performClick()
        compose.onNodeWithText("Category name").assertIsDisplayed()
            .performTextReplacement("Motorcycle braking parts")
        compose.onNodeWithText("Save ${category.name}").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(category.id to "Motorcycle braking parts", renamed) }
    }
}
