package com.nadim.bikepart.shop

/** Shared active-selection boundary. History/detail reads deliberately do not use this. */
val Product.availableForSelection: Boolean get() = !archived && !deleted

/** Keep empty products searchable, but disable picker actions until stock returns. */
internal val Product.availableForDraftPicker: Boolean get() = availableForSelection && quantity > 0
