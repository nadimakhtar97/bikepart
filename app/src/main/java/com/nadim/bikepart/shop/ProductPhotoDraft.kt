package com.nadim.bikepart.shop

import java.io.Serializable

internal const val MAX_PRODUCT_PHOTOS = 20

/** A thumbnail uses either an existing private reference or an unimported picker URI. */
internal data class DraftPhoto(val reference: PhotoReference? = null, val uri: String? = null) : Serializable {
    init { require((reference == null) != (uri == null)) }
}

/** Frozen baseline prevents a concurrent sync from silently retargeting an edit. */
internal data class ProductPhotoDraft(
    val original: List<PhotoReference>,
    val items: List<DraftPhoto> = original.map { DraftPhoto(reference = it) },
) : Serializable {
    init { require(items.all { it.reference == null || it.reference in original }) }

    val changed get() = items.map { it.reference } != original

    fun add(uris: List<String>) = copy(items = items + uris.distinct()
        .filterNot { uri -> items.any { it.uri == uri } }.map { DraftPhoto(uri = it) })

    fun remove(index: Int) = copy(items = items.filterIndexed { i, _ -> i != index })

    fun replace(index: Int, uri: String) = copy(items = items.mapIndexed { i, item ->
        if (i == index) DraftPhoto(uri = uri) else item
    })

    suspend fun resolve(importPhoto: suspend (String) -> PhotoReference): List<PhotoReference> =
        items.map { it.reference ?: importPhoto(requireNotNull(it.uri)) }
}

/** Only the Admin edit route supplies this change. Imports run before publishing any new rows. */
class ProductPhotoEdit internal constructor(
    internal val draft: ProductPhotoDraft,
    internal val source: (String) -> PhotoChange.Import,
)
