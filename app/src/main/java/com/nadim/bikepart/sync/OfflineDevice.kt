package com.nadim.bikepart.sync

import android.content.Context
import android.util.AtomicFile
import com.nadim.bikepart.shop.LocalBackup
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom

internal class OfflineCheckoutDevice(val secret: String) {
    init {
        require(secret.matches(Regex("[0-9a-f]{64}")))
    }

    val designationId = LocalBackup.hash(secret.toByteArray(Charsets.UTF_8))

    companion object {
        fun create(): OfflineCheckoutDevice {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return OfflineCheckoutDevice(bytes.joinToString("") { "%02x".format(it) })
        }
    }
}

/** Keep the device credential out of Android Auto Backup and portable shop backups. */
internal object OfflineDevice {
    private var cached: OfflineCheckoutDevice? = null

    @Synchronized
    fun credential(context: Context): OfflineCheckoutDevice {
        cached?.let { return it }
        val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, "offline-checkout-device"))
        val device = try {
            OfflineCheckoutDevice(file.readFully().toString(Charsets.UTF_8))
        } catch (_: FileNotFoundException) {
            OfflineCheckoutDevice.create().also { created ->
                val stream = file.startWrite()
                try {
                    stream.write(created.secret.toByteArray(Charsets.UTF_8))
                    file.finishWrite(stream)
                } catch (error: Exception) {
                    file.failWrite(stream)
                    throw error
                }
            }
        }
        return device.also { cached = it }
    }

    fun designationId(context: Context): String = credential(context).designationId
}
