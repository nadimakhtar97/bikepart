package com.nadim.bikepart.printing


import com.nadim.bikepart.R
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.usb.*
import android.util.AtomicFile
import com.nadim.bikepart.shop.LabelMedia
import java.io.File
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject

class DevicePrintJournal @Inject constructor(@ApplicationContext context: Context) : PrintJournal {
    companion object { private val lock = Any() }
    private val file = AtomicFile(File(context.noBackupFilesDir, "label-output"))
    override fun pending(): String? = synchronized(lock) {
        try { file.openRead().use { it.readBytes().toString(Charsets.UTF_8) } }
        catch (e: java.io.FileNotFoundException) {
            // A denied or damaged journal must not be mistaken for a first run.
            if (!java.nio.file.Files.notExists(file.baseFile.toPath())) throw e
            null
        }
    }
    override fun record(description: String) = synchronized(lock) {
        val stream = file.startWrite()
        try { stream.write(description.toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }
    override fun clear() = synchronized(lock) { file.delete(); check(pending() == null) { "Could not clear print recovery record" } }
}

/** TSPL BITMAP uses MSB first, with 1 = white, 0 = ink. Never interpolate product text. */
object TsplLabel {
    fun encode(media: LabelMedia, pixels: IntArray): ByteArray {
        val layout = PrintProfiles.geometry(media)
        val (width, height) = layout
        val printer = PrintProfiles.te244
        require(pixels.size == width * height)
        val raster = ByteArray(layout.rowBytes * height) { 0xff.toByte() }
        pixels.forEachIndexed { index, color ->
            if (PrintProfiles.monochrome(color) != -1) {
                val byte = index / 8
                raster[byte] = (raster[byte].toInt() and (0x80 shr (index % 8)).inv()).toByte()
            }
        }
        // Preserve calibrated sensor/gap/ribbon settings. Each copy is a complete independent label.
        val header = "SIZE ${media.widthMm} mm,${media.heightMm} mm\r\nDIRECTION ${printer.direction}\r\nREFERENCE ${printer.referenceX},${printer.referenceY}\r\nCLS\r\nBITMAP 0,0,${layout.rowBytes},$height,0,"
        return header.toByteArray(Charsets.US_ASCII) + raster + "\r\nPRINT 1,1\r\n".toByteArray(Charsets.US_ASCII)
    }

    fun encode(media: LabelMedia, bitmap: Bitmap): ByteArray {
        val layout = PrintProfiles.geometry(media)
        require(bitmap.width == layout.width && bitmap.height == layout.height)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return encode(media, pixels)
    }
}

interface LabelUsbAccess {
    val permissionAction: String
    /** Null means permission was requested; callers must require a new explicit send. */
    fun connect(): LabelConnection?
}

interface LabelConnection : CopyTransport, AutoCloseable

class UsbLabelPrinter @AssistedInject constructor(
    @param:ApplicationContext private val context: Context,
    @Assisted private val cancelled: () -> Boolean,
) : LabelUsbAccess {
    @AssistedFactory
    interface Factory {
        fun create(cancelled: () -> Boolean): UsbLabelPrinter
    }

    private val manager = context.getSystemService(UsbManager::class.java)
    override val permissionAction = "${context.packageName}.LABEL_USB_PERMISSION"

    override fun connect(): LabelConnection? {
        val device = device()
        if (!hasPermission(device)) { requestPermission(device); return null }
        return open(device, cancelled)
    }

    fun device(): UsbDevice {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST))
            throw IOException(context.getString(R.string.this_phone_does_not_support_usb))
        val devices = manager.deviceList.values.filter {
            it.productName?.uppercase()?.replace(Regex("[^A-Z0-9]"), "")?.let { name -> name == "TE244" || name == "TSCTE244" } == true
        }
        if (devices.size != 1) throw IOException(context.getString(R.string.connect_exactly_one_te244_using_usb))
        return devices.single()
    }

    fun hasPermission(device: UsbDevice) = manager.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        val intent = Intent(permissionAction).setPackage(context.packageName)
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    fun open(device: UsbDevice, cancelled: () -> Boolean = { false }): UsbConnection {
        if (!hasPermission(device)) throw IOException(context.getString(R.string.usb_permission_is_required_allow_access))
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
        val candidates = interfaces.flatMap { usbInterface ->
            (0 until usbInterface.endpointCount).map { usbInterface.getEndpoint(it) }
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
                .map { usbInterface to it }
        }
        if (candidates.size != 1) throw IOException(context.getString(R.string.unsupported_te244_usb_transport_record_firmware))
        val (usbInterface, endpoint) = candidates.single()
        val connection = manager.openDevice(device) ?: throw IOException(context.getString(R.string.te244_unavailable_reconnect_usb_otg_and))
        if (!connection.claimInterface(usbInterface, true)) {
            connection.close()
            throw IOException(context.getString(R.string.te244_usb_interface_is_busy_or))
        }
        return UsbConnection(connection, usbInterface, endpoint, cancelled)
    }
}

class UsbConnection(private val connection: UsbDeviceConnection, private val usbInterface: UsbInterface,
    private val endpoint: UsbEndpoint, private val cancelled: () -> Boolean) : LabelConnection {
    override fun send(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            if (cancelled()) throw IOException("Cancelled USB transfer; output may be partial")
            val count = minOf(4096, bytes.size - offset)
            val written = connection.bulkTransfer(endpoint, bytes, offset, count, 2000)
            // A short write is uncertain. Never retry even its remainder automatically.
            if (written != count) throw IOException("Incomplete USB transfer")
            offset += written
        }
    }
    override fun close() { connection.releaseInterface(usbInterface); connection.close() }
}
