package com.nadim.bikepart

import android.app.Application
import android.content.Context
import androidx.work.WorkManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.nadim.bikepart.printing.DevicePrintJournal
import com.nadim.bikepart.printing.PrintJournal
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.OfflineDevice
import com.nadim.bikepart.sync.SellingPriceSync
import com.nadim.bikepart.sync.SharedShop
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AppModule {
    @Binds
    abstract fun printJournal(journal: DevicePrintJournal): PrintJournal

    companion object {
        @Provides
        @Singleton
        fun firebaseAuth(): FirebaseAuth = FirebaseAuth.getInstance()

        @Provides
        @Singleton
        fun firestore(): FirebaseFirestore = FirebaseFirestore.getInstance()

        @Provides
        fun workManager(@ApplicationContext context: Context): WorkManager =
            WorkManager.getInstance(context)

        @Provides
        fun offlineDevice(@ApplicationContext context: Context): OfflineCheckoutDevice =
            OfflineDevice.credential(context)

        @Provides
        fun sellingPriceSync(sharedShop: SharedShop, auth: FirebaseAuth): SellingPriceSync =
            SellingPriceSync(sharedShop.shop(), auth)

        @Provides
        fun shopSession(application: Application, production: Provider<DefaultShopSession>): ShopSession =
            (application as ShopApplication).shopSessionOverride ?: production.get()
    }
}
