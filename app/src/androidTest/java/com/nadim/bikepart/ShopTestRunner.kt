package com.nadim.bikepart

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.hilt.work.HiltWorkerFactory
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.components.SingletonComponent

class ShopTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, HiltTestApplication::class.java.name, context)

    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        // WorkManager lives for the process. Workers resolve bindings from the current Hilt test.
        WorkManager.initialize(app, Configuration.Builder().setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker? {
                val factory = try {
                    EntryPointAccessors.fromApplication(appContext, TestWorkerFactory::class.java).workerFactory()
                } catch (_: IllegalStateException) {
                    return null
                }
                return factory.createWorker(appContext, workerClassName, workerParameters)
            }
        }).build())
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface TestWorkerFactory {
    fun workerFactory(): HiltWorkerFactory
}
