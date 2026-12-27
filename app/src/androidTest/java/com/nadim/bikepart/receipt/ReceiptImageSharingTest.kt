package com.nadim.bikepart.receipt

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleLine
import org.junit.Assert.*
import org.junit.Test

class ReceiptImageSharingTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val sale = Sale("hidden-sale", "hidden-cart", 90, "Private customer", 1_700_000_000_000L,
        1, 150, 160, 10, listOf(SaleLine("hidden-product", "hidden-sku",
            "A brake pad with a sufficiently long product name that must wrap clearly without clipping on the receipt image",
            "Parts", "hidden detail", "", 2, 75, 10, 8, -2)),
        customerPhone = "9876543210", displayNumber = 3)

    @Test fun imageIsBoundedPrivateReadablePngWithTemporaryReadGrant() {
        val document = requireNotNull(receiptShareDocument(sale))
        val attachment = requireNotNull(createReceiptImage(context, document))
        try {
            assertEquals("content", attachment.uri.scheme)
            assertEquals("${context.packageName}.fileprovider", attachment.uri.authority)
            assertTrue(attachment.uri.path!!.startsWith("/receipt_shares/"))
            context.contentResolver.openInputStream(attachment.uri).use { stream ->
                val bitmap = BitmapFactory.decodeStream(stream)
                try {
                    assertEquals(RECEIPT_WIDTH, bitmap.width)
                    assertTrue(bitmap.height in 1..RECEIPT_MAX_HEIGHT)
                    assertEquals(android.graphics.Color.WHITE, bitmap.getPixel(0, 0))
                    assertTrue((48 until bitmap.height step 8).any { y ->
                        (48 until bitmap.width - 48 step 8).any { x -> bitmap.getPixel(x, y) != android.graphics.Color.WHITE }
                    })
                } finally { bitmap.recycle() }
            }
            val intent = receiptImageIntent(attachment.uri, "com.whatsapp.w4b")
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals("image/png", intent.type)
            assertEquals("com.whatsapp.w4b", intent.`package`)
            assertEquals(attachment.uri, intent.clipData!!.getItemAt(0).uri)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
            assertNull(intent.getStringExtra(Intent.EXTRA_TEXT))
            assertFalse(document.rows.joinToString().contains("9876543210"))
        } finally { attachment.delete() }
    }

    @Test fun exactTextRecipientUsesOnlyInstalledWhatsAppAndNeverBrowserFallback() {
        val text = requireNotNull(receiptTextRequest(sale))
        val launches = mutableListOf<Intent>()
        val none = AndroidReceiptShareLauncher(context, canStart = { false }, start = { launches += it })
        assertFalse(none.openText(text))
        assertTrue(launches.isEmpty())
        val business = AndroidReceiptShareLauncher(context, canStart = { it.`package` == "com.whatsapp.w4b" },
            start = { launches += it })
        assertTrue(business.openText(text))
        val intent = launches.single()
        assertEquals("com.whatsapp.w4b", intent.`package`)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https", intent.data!!.scheme)
        assertEquals("wa.me", intent.data!!.host)
        assertEquals("/919876543210", intent.data!!.path)
        assertEquals(text.message, intent.data!!.getQueryParameter("text"))
        assertFalse(intent.data!!.getQueryParameter("text")!!.contains("9876543210"))
    }

    @Test fun imageFallbackRequiresSeparateExplicitChooserAndNoContactIsPreselected() {
        val image = requireNotNull(createReceiptImage(context, requireNotNull(receiptShareDocument(sale))))
        try {
            val launches = mutableListOf<Intent>()
            val launcher = AndroidReceiptShareLauncher(context, canStart = { false }, start = { launches += it })
            assertFalse(launcher.openWhatsAppImage(image.uri))
            assertTrue(launches.isEmpty())
            assertTrue(launcher.openOtherImageChooser(image.uri, "Choose an app"))
            assertEquals(Intent.ACTION_CHOOSER, launches.single().action)
            val chooser = launches.single().getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND, chooser.action)
            assertNull(chooser.`package`)
            assertNull(chooser.data)
            assertNull(chooser.getStringExtra(Intent.EXTRA_TEXT))
        } finally { image.delete() }
    }

    @Test fun expiredReceiptCacheIsPrunedWithoutTouchingOtherCachedFiles() {
        val directory = java.io.File(context.cacheDir, "receipt_shares").apply { mkdirs() }
        val old = java.io.File.createTempFile("receipt_expired_", ".png", directory).apply { writeText("synthetic") }
        val unrelated = java.io.File.createTempFile("unrelated_", ".png", directory).apply { writeText("synthetic") }
        val cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(2)
        assertTrue(old.setLastModified(cutoff))
        assertTrue(unrelated.setLastModified(cutoff))
        try {
            val image = requireNotNull(createReceiptImage(context, requireNotNull(receiptShareDocument(sale))))
            try {
                assertFalse(old.exists())
                assertTrue(unrelated.exists())
            } finally { image.delete() }
        } finally { old.delete(); unrelated.delete() }
    }

    @Test fun extremelyLongReceiptFailsWithoutAllocatingUnboundedBitmap() {
        val rows = List(500) { "Long receipt line ".repeat(20) }
        assertNull(createReceiptImage(context, ReceiptShareDocument(rows)))
    }
}
