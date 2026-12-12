package com.nadim.bikepart.ui.products

/** A form that leaves its opening price unchanged must not write over a newer price in Room. */
internal fun sellingPriceEditOrNull(openingPrice: String?, draftPrice: String): String? =
    draftPrice.takeIf { openingPrice != null && it.trim() != openingPrice }
