package com.nadim.bikepart.sync

import android.content.Context
import java.util.UUID

/** Stable per-installation identifier used to reserve stock for one offline checkout phone. */
internal object OfflineDevice {
    fun designationId(context: Context): String {
        val preferences = context.applicationContext.getSharedPreferences("offline_stock_device", Context.MODE_PRIVATE)
        preferences.getString("designationId", null)?.let { return it }
        val created = UUID.randomUUID().toString()
        return synchronized(this) {
            preferences.getString("designationId", null) ?: created.also {
                check(preferences.edit().putString("designationId", it).commit())
            }
        }
    }
}
