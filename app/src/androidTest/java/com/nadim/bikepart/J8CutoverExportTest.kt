package com.nadim.bikepart

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.validate
import com.nadim.bikepart.sync.RoomCatalogWire
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * J8 operator harness: emits exactly the cutover-export JSON that the retired
 * "Export catalog for cutover" control produced (datasetId, revision decimal
 * string, RoomCatalogWire payload), using only production encoders, from the
 * installed production database. Read-only with respect to shop data.
 */
@RunWith(AndroidJUnit4::class)
class J8CutoverExportTest {
    @Test
    fun exportCutoverJsonFromInstalledDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val shop = Shop.open(context, "shop.db")
        try {
            val snapshot = shop.snapshot()
            val seed = ConfirmedCatalog.fromSnapshot(snapshot, 1).also { it.validate(context) }
            val payload = RoomCatalogWire.encode(seed).decodeToString()
            val bundle = JSONObject()
                .put("datasetId", snapshot.datasetId)
                .put("revision", snapshot.revision.toString())
                .put("payload", payload)
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val out = File(dir, "j8-cutover-export.json")
            out.writeText(bundle.toString(), Charsets.UTF_8)
            val sha = MessageDigest.getInstance("SHA-256").digest(out.readBytes())
                .joinToString("") { "%02x".format(it) }
            println("J8_EXPORT_PATH=${out.absolutePath}")
            println("J8_EXPORT_SHA256=$sha")
            println("J8_EXPORT_BYTES=${out.length()}")
            println("J8_EXPORT_DATASET=${snapshot.datasetId}")
            println("J8_EXPORT_REVISION=${snapshot.revision}")
            println("J8_EXPORT_PRODUCTS=${snapshot.products.size}")
            println("J8_EXPORT_CATEGORIES=${snapshot.categories.size}")
            assertTrue("export file must be non-empty", out.length() > 0)
        } finally {
            shop.close()
        }
    }
}
