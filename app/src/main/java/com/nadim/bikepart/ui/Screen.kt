package com.nadim.bikepart.ui

import com.nadim.bikepart.BuildConfig
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.mayRegisterPrimaryDevice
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
    data object AdminPermissions : Screen()
    /**
     * Serialized navigation compatibility key retained for one compatibility window.
     *
     * Saved navigation state from builds that still had the manual Catalog sync screen can
     * contain this key. It must route to [SyncStatus]; delete it only when that compatibility
     * window ends.
     */
    @Deprecated("Saved navigation compatibility key; restore it to SyncStatus.")
    @Serializable
    data object CatalogSync : Screen()
    @Serializable
    data object SyncStatus : Screen()
    @Serializable
    data object Approvals : Screen()
    @Serializable
    data class ApprovalRequest(val requestId: String) : Screen()
    @Serializable
    data object PrimaryReplacementRequest : Screen()
    @Serializable
    data object PermissionChangeRequest : Screen()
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
    data class SalesForRange(val from: String, val until: String) : Screen()
    @Serializable
    data object Reports : Screen()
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
    data object PrinterSettings : Screen()
    @Serializable
    data object Detail : Screen()
    @Serializable
    data class ProductHistory(val productId: String, val kind: ProductHistoryKind) : Screen()
    @Serializable
    data object Fields : Screen()
    @Serializable
    data object FindingLookups : Screen()
    @Serializable
    data object Categories : Screen()

    @Serializable
    data class CategoryDetail(val categoryId: String) : Screen()
}

@Serializable
enum class ProductHistoryKind { Corrections, Arrivals, Sales }

@Suppress("DEPRECATION")
internal fun ShopMembership?.allows(screen: Screen, primaryCheckoutEnabled: Boolean = BuildConfig.PRIMARY_CHECKOUT_RUNTIME,
    approvalHubEnabled: Boolean = BuildConfig.BUILD_TYPE == "debug" && primaryCheckoutEnabled): Boolean {
    if (screen == Screen.GoogleAccount) return true
    if (this == null) return false
    if (role == ShopRole.PendingApproval) return false
    return when (screen) {
        Screen.Home, Screen.Stock, Screen.More, Screen.AppearanceSettings, Screen.Scan,
        Screen.CatalogSearch, Screen.Detail, Screen.ArchivedProducts -> true
        is Screen.ProductHistory -> when (screen.kind) {
            ProductHistoryKind.Corrections, ProductHistoryKind.Arrivals -> role == ShopRole.Admin
            ProductHistoryKind.Sales -> allows(ShopPermission.ReadSales)
        }
        Screen.Carts, Screen.Cart, Screen.CartProducts, Screen.Checkout -> allows(ShopPermission.Checkout)
        Screen.Sales, is Screen.SalesForRange, Screen.Receipt, Screen.Reports -> allows(ShopPermission.ReadSales)
        Screen.ReceiveProducts, Screen.Arrival -> allows(ShopPermission.ReceiveStock)
        Screen.Correction -> allows(ShopPermission.CorrectStock)
        Screen.Templates, Screen.TemplateDetail, Screen.TemplateForm ->
            BuildConfig.PRODUCT_TEMPLATES_ENABLED && allows(ShopPermission.EditProducts)
        Screen.Create, Screen.Edit, Screen.Fields, Screen.Categories, is Screen.CategoryDetail, Screen.FindingLookups ->
            allows(ShopPermission.EditProducts)
        Screen.Approvals, is Screen.ApprovalRequest -> approvalHubEnabled
        Screen.PermissionChangeRequest -> approvalHubEnabled && role in setOf(ShopRole.Owner, ShopRole.Staff)
        Screen.PrimaryReplacementRequest -> approvalHubEnabled && primaryCheckoutEnabled && role != ShopRole.Admin && allows(ShopPermission.Checkout)
        Screen.CatalogSync, Screen.SyncStatus -> role == ShopRole.Admin ||
            (primaryCheckoutEnabled && mayRegisterPrimaryDevice())
        Screen.AdminPermissions -> approvalHubEnabled && role == ShopRole.Admin
        Screen.DeveloperOption, Screen.Backups, Screen.Labels, Screen.PrinterSettings -> role == ShopRole.Admin
        Screen.GoogleAccount -> true
    }
}

internal val LocalShopMembership = staticCompositionLocalOf<ShopMembership?> { null }

@Suppress("DEPRECATION")
internal fun Screen.migratedForRestore(): Screen = when {
    this is Screen.CatalogSync -> Screen.SyncStatus
    !BuildConfig.PRODUCT_TEMPLATES_ENABLED && this in listOf(Screen.Templates, Screen.TemplateDetail, Screen.TemplateForm) -> Screen.More
    else -> this
}

internal val screenSaver: Saver<Screen, Any> = Saver(
    save = { it },
    restore = { (it as Screen).migratedForRestore() },
)

internal val screenBackStackSaver: Saver<MutableList<Screen>, Any> = listSaver(
    save = { stack -> stack.toList() },
    restore = { screens ->
        mutableStateListOf<Screen>().apply {
            screens.forEach { saved ->
                val screen = (saved as Screen).migratedForRestore()
                if (lastOrNull() != screen) add(screen)
            }
        }
    },
)
