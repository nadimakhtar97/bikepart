package com.nadim.bikepart

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.nadim.bikepart.shop.ShopReplaced
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltAndroidApp
class ShopApplication : Application(), Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory
    @Inject
    internal lateinit var shopRepository: ShopRepository
    @Inject
    internal lateinit var automaticBackup: AutomaticBackup
    @Inject
    internal lateinit var outboxSync: OutboxSyncScheduler

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() {
        super.onCreate()


        if (BuildConfig.DEBUG) {
            Timber.plant(object : Timber.DebugTree() {
                override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                    super.log(priority, "$TAG$tag", message, t)
                }

                override fun createStackElementTag(element: StackTraceElement): String {
                    return String.format(
                        "(%s:%s)#%s",
                        element.fileName,
                        element.lineNumber,
                        element.methodName
                    )
                }
            })
        }



        scope.launch {
            while (isActive) {
                try {
                    outboxSync.observe()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ShopReplaced) {
                    // The next iteration observes the replacement generation.
                } catch (failure: Exception) {
                    if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartSync")
                        .d("at=ShopApplication.onCreate step=outbox_schedule outcome=retry reason=unknown")
                    delay(30_000)
                }
            }
        }


        scope.launch {
            // A scheduling/storage failure must never prevent opening the sales UI.
            while (isActive) {
                try {
                    shopRepository.currentShop()
                    shopRepository.activeShop.collectLatest { shop ->
                        if (shop == null) return@collectLatest
                        try {
                            shop.snapshots.map { it.revision }.distinctUntilChanged().collect {
                                try {
                                    automaticBackup.reconcile(shop)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    Timber.w(
                                        "Could not schedule automatic backup (%s)",
                                        failure.javaClass.simpleName
                                    )
                                }
                            }
                        } catch (_: ShopReplaced) { /* Await the new generation. */
                        }
                    }
                } catch (_: ShopReplaced) { /* Reopen the newly activated root immediately. */
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Timber.w(
                        "Automatic backup observer failed; retrying in 30 seconds (%s)",
                        failure.javaClass.simpleName
                    )
                    delay(30_000)
                }
            }
        }
    }

    companion object {
        const val TAG = "BP - "
    }
}