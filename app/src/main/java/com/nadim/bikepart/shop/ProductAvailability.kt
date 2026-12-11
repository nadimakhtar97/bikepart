package com.nadim.bikepart.shop

/** Shared active-selection boundary. History/detail reads deliberately do not use this. */
val Product.availableForSelection: Boolean get() = !archived && !deleted
