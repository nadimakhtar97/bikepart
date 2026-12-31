package com.nadim.bikepart.shop


import com.nadim.bikepart.R
import com.nadim.bikepart.printing.PrintProfiles
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

enum class LabelMedia(@param:androidx.annotation.StringRes val label: Int) {
    Package(R.string.package_50_30_mm),
    SharedBin(R.string.shared_bin_70_40_mm);

    val widthMm get() = PrintProfiles.label(this).widthMm
    val heightMm get() = PrintProfiles.label(this).heightMm
}

data class LabelPreferences(val media: LabelMedia = LabelMedia.Package, val copies: Long = PrintProfiles.label(media).defaultCopies)

fun parseLabelCopies(context: android.content.Context, text: String): Long = parseWhole(context, text, ProductField.LabelCopies).also {
    if (!com.nadim.bikepart.printing.validLabelCopies(it)) throw ShopValidation(ProductField.LabelCopies, context.getString(R.string.label_copies_must_be_a_positive))
}

object LabelQr {
    /** Four white modules on every edge; callers render whole modules without filtering. */
    fun modules(payload: String): BitMatrix {
        require(ItemQr.parse(payload).kind == "product") { "Labels require a stocked product." }
        return QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
    }
}

/** Only stable display fields cross into the rasterizer. Price and stock resolve on scan. */
internal data class LabelContent(
    val title: String,
    val category: String?,
    val fitment: String?,
    val brand: String?,
    val detail: String?,
)

internal fun ShopSnapshot.labelContent(product: Product): LabelContent {
    val category = categories.singleOrNull { !it.deleted && it.id == product.categoryId }?.name
    val fitment = models.asSequence().filter { !it.retired && it.id in product.modelIds }
        .mapNotNull { model ->
            makes.firstOrNull { !it.retired && it.id == model.makeId }?.let { "${it.name} ${model.name}" }
        }.sorted().joinToString(", ").ifBlank { null }
    // A motorcycle make is not a part manufacturer. Only trust explicit, active attributes.
    val brand = attributes.asSequence().filter {
        !it.retired && it.categoryId == product.categoryId && (it.productId == null || it.productId == product.id) &&
            LookupNames.key(it.name) in setOf("brand", "manufacturer")
    }.sortedBy { LookupNames.key(it.name) }.firstNotNullOfOrNull { definition ->
        when (val value = product.attributes[definition.id]) {
            is AttributeValue.Text -> value.text.trim().ifEmpty { null }
            is AttributeValue.Choices -> options.singleOrNull {
                !it.retired && it.definitionId == definition.id && it.id == value.optionIds.singleOrNull()
            }?.name
            else -> null
        }
    }
    return LabelContent(product.title, category, fitment, brand, product.description.trim().ifEmpty { null })
}
