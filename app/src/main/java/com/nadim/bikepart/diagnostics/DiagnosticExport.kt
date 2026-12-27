package com.nadim.bikepart.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.LiveSyncOverview
import com.nadim.bikepart.StockSyncOverview
import com.nadim.bikepart.shop.SHOP_SCHEMA_VERSION
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopAccess
import java.io.File

private const val DiagnosticCacheLifetimeMillis = 24L * 60 * 60 * 1000

/** Create a private cache attachment only from the allowlisted diagnostic DTO. */
internal fun diagnosticShareUri(context: Context, state: DiagnosticState): Uri {
    val directory = File(context.cacheDir, "diagnostic_exports").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - DiagnosticCacheLifetimeMillis
    directory.listFiles()?.filter { it.isFile && it.name.startsWith("diagnostics_") && it.lastModified() < cutoff }?.forEach { it.delete() }
    val file = File.createTempFile("diagnostics_", ".json", directory)
    try {
        file.writeText(state.encode())
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}

/** A previously captured report may have been evicted from the cache or expired. */
internal fun diagnosticSnapshotAvailable(context: Context, uri: Uri): Boolean {
    if (uri.scheme != "content" || uri.authority != "${context.packageName}.fileprovider") return false
    val segments = uri.pathSegments
    if (segments.size != 2 || segments[0] != "diagnostic_exports") return false
    val name = segments[1]
    if (!name.matches(Regex("diagnostics_[a-zA-Z0-9_-]+\\.json"))) return false
    val file = File(File(context.cacheDir, "diagnostic_exports"), name)
    return file.isFile && file.lastModified() >= System.currentTimeMillis() - DiagnosticCacheLifetimeMillis
}

internal fun diagnosticShareIntent(uri: Uri): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = android.content.ClipData.newRawUri("diagnostics", uri)
    }

internal fun captureDiagnosticState(
    context: Context,
    access: ShopAccess.Status,
    stock: StockSyncOverview,
    live: LiveSyncOverview,
    photos: ProductPhotoSyncStatus,
): DiagnosticState {
    val manager = context.getSystemService(ActivityManager::class.java)
    val memory = runCatching {
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        DiagnosticMemory(info.availMem / 1048576, info.totalMem / 1048576, info.lowMemory)
    }.getOrNull()
    val exit = if (Build.VERSION.SDK_INT >= 30) runCatching {
        manager.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()?.let { info ->
            DiagnosticExit(
                when (info.reason) {
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
                    ApplicationExitInfo.REASON_CRASH -> "crash"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
                    ApplicationExitInfo.REASON_ANR -> "anr"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
                    ApplicationExitInfo.REASON_SIGNALED -> "signaled"
                    else -> "other"
                }, info.timestamp,
            )
        }
    }.getOrNull() else null
    return DiagnosticState(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.BUILD_TYPE, SHOP_SCHEMA_VERSION,
        BuildConfig.CONNECTED_STAGING, "developer_options", access.name, photos.name,
        live.active, live.enrolled, stock.pending, stock.pendingOfflineSales, stock.conflicts.size,
        live.edits.held, live.edits.queued, live.edits.awaitingResult, live.edits.rejected,
        live.edits.unsupportedRuntime, diagnosticConflictCounts(stock.conflicts.map { it.conflict }),
        memory, exit, diagnosticEvents.snapshot(),
    )
}
