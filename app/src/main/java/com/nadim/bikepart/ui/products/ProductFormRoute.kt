package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.catalog.ProductLookups
import com.nadim.bikepart.ui.components.PhotoLoader

internal enum class ProductFormMode { Create, Edit, Template }

internal data class ProductFormRouteContext(
    val shop: ShopSnapshot,
    val product: Product?,
    val busy: Boolean,
    val error: ShopError?,
    val stateHolder: SaveableStateHolder,
    val stateKey: String,
    val routeKey: String,
    val lookups: ProductLookups,
    val loadPhoto: PhotoLoader,
    val onManageCategory: (String) -> Unit,
    val onChange: () -> Unit,
    val onSave: (ProductFormMode, ProductFormInput) -> Unit,
    val header: (@Composable () -> Unit)? = null,
    val recoveredCameraDraft: CameraRecoveryDraft? = null,
    val persistCameraDraft: ((CameraFormState, String?, Int?) -> Boolean)? = null,
)

/**
 * Keep unsaved fields with the form. Only Edit receives the existing product, so using
 * catalog details to start a new draft cannot accidentally edit the source. Pass the mode
 * with the submitted values so the caller can choose the write.
 */
@Composable
internal fun ProductFormRoute(
    context: ProductFormRouteContext,
    mode: ProductFormMode,
    initialCatalog: CatalogDraft? = null,
) {
    Column(
        if (mode != ProductFormMode.Template) Modifier.widthIn(max = ShopSpacing.formWidth).fillMaxSize() else Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ShopSpacing.content),
    ) {
        context.stateHolder.SaveableStateProvider(context.stateKey) {
            key(context.routeKey) {
                context.header?.invoke()
                ProductForm(
                    shop = context.shop,
                    product = if (mode == ProductFormMode.Edit) context.product else null,
                    busy = context.busy,
                    error = context.error,
                    onChange = context.onChange,
                    lookups = context.lookups,
                    loadPhoto = context.loadPhoto,
                    onManageCategory = context.onManageCategory,
                    initialCatalog = if (mode == ProductFormMode.Edit) null else initialCatalog,
                    templateMode = mode == ProductFormMode.Template,
                    recoveredCameraDraft = context.recoveredCameraDraft,
                    persistCameraDraft = context.persistCameraDraft,
                    compactLayout = mode != ProductFormMode.Template,
                    save = { context.onSave(mode, it) },
                )
            }
        }
    }
}
