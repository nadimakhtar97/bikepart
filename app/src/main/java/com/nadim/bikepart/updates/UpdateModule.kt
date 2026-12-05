package com.nadim.bikepart.updates

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import java.io.File

@Module
@InstallIn(ViewModelComponent::class)
internal object UpdateModule {
    @Provides
    @ViewModelScoped
    fun installedApp(@ApplicationContext context: Context): InstalledApp {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_SIGNING_CERTIFICATES,
        )
        return InstalledApp(
            context.packageName,
            info.longVersionCode,
            info.versionName ?: info.longVersionCode.toString(),
            Build.VERSION.SDK_INT,
            signingDigests(info),
        )
    }

    @Provides
    @ViewModelScoped
    fun updater(@ApplicationContext context: Context, installed: InstalledApp): AppUpdater {
        val http = UpdateHttp()
        return GitHubUpdater(
            installed,
            downloads = UpdateDownloads(
                File(context.filesDir, "app-updates"),
                installed,
                PackageManagerApkInspector(context),
                transfer = http::download,
            ),
            get = http::get,
        )
    }

    @Provides
    fun reminders(@ApplicationContext context: Context): UpdateReminders =
        UpdateReminders(SharedPreferencesReminderStorage(context))

    @Provides
    fun installer(@ApplicationContext context: Context, installed: InstalledApp): AppInstaller =
        AndroidAppInstaller(context, installed, PackageManagerApkInspector(context))
}
