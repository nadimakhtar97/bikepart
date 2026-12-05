package com.nadim.bikepart.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.products.ArchivedProducts
import kotlinx.serialization.Serializable

@Serializable
sealed class Screen : NavKey, java.io.Serializable {
    @Serializable
    data object Home : Screen()
    @Serializable
    data object Stock : Screen()
    @Serializable
    data object Carts : Screen()
    @Serializable
    data object More : Screen()
    @Serializable
    data object GoogleAccount : Screen()
    @Serializable
    data object CatalogSync : Screen()
    @Serializable
    data object AppearanceSettings : Screen()
    @Serializable
    data object DeveloperOption : Screen()
    @Serializable
    data object Backups : Screen()
    @Serializable
    data object Scan : Screen()
    @Serializable
    data object ReceiveProducts : Screen()
    @Serializable
    data object CatalogSearch : Screen()
    @Serializable
    data object Arrival : Screen()
    @Serializable
    data object Cart : Screen()
    @Serializable
    data object Checkout : Screen()
    @Serializable
    data object Sales : Screen()
    @Serializable
    data object Receipt : Screen()
    @Serializable
    data object CartProducts : Screen()
    @Serializable
    data object Create : Screen()
    @Serializable
    data object Edit : Screen()
    @Serializable
    data object TemplateForm : Screen()
    @Serializable
    data object Templates : Screen()
    @Serializable
    data object TemplateDetail : Screen()
    @Serializable
    data object Correction : Screen()
    @Serializable
    data object ArchivedProducts : Screen()
    @Serializable
    data object Labels : Screen()
    @Serializable
    data object Detail : Screen()
    @Serializable
    data object Fields : Screen()
    @Serializable
    data object FindingLookups : Screen()
    @Serializable
    data object Categories : Screen()

    @Serializable
    data class CategoryDetail(val categoryId: String) : Screen()
}

internal fun ShopMembership?.allows(screen: Screen): Boolean {
    if (screen == Screen.GoogleAccount) return true
    if (this == null) return false
    return when (screen) {
        Screen.Home, Screen.Stock, Screen.More, Screen.AppearanceSettings, Screen.Scan,
        Screen.CatalogSearch, Screen.Detail, Screen.ArchivedProducts -> true
        Screen.Carts, Screen.Cart, Screen.CartProducts, Screen.Checkout -> allows(ShopPermission.Checkout)
        Screen.Sales, Screen.Receipt -> allows(ShopPermission.ReadSales)
        Screen.ReceiveProducts, Screen.Arrival -> allows(ShopPermission.ReceiveStock)
        Screen.Correction -> allows(ShopPermission.CorrectStock)
        Screen.Create, Screen.Edit, Screen.Fields, Screen.Templates, Screen.TemplateDetail,
        Screen.TemplateForm, Screen.Categories, is Screen.CategoryDetail, Screen.FindingLookups ->
            allows(ShopPermission.EditProducts)
        Screen.DeveloperOption, Screen.Backups, Screen.Labels, Screen.CatalogSync -> role == ShopRole.Admin
        Screen.GoogleAccount -> true
    }
}

internal val LocalShopMembership = staticCompositionLocalOf<ShopMembership?> { null }
