package com.nadim.bikepart.ui.sales

import java.math.BigInteger

internal fun groupedRupees(value: BigInteger): String {
    val digits = value.toString()
    if (digits.length <= 3) return digits
    return digits.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + digits.takeLast(3)
}
