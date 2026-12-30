package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.PrimaryLocalAuthorityRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner
import com.nadim.bikepart.sync.PrimaryCheckoutPublicKey
import dagger.hilt.android.testing.HiltAndroidTest
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real MainActivity form and confirmation dialog -> selected primary Room
 * ledger, while disconnected. Firebase fixture verifies the workspace first. */
@HiltAndroidTest
class PrimaryCatalogFormUiTest : VerifiedActivityTest() {
    override val fixtureDatabase = "primary-catalog-form-${UUID.randomUUID()}.db"
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun createDeleteRestoreUseSelectedPrimaryLedger() {
        grantNotificationPermission()
        shopSession.primaryCheckoutEnabled = true
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val signer = PrimaryCheckoutDeviceSigner(PrimaryCheckoutPublicKey.from(keys.public), keys.private)
        shopSession.primaryDeviceOverride = signer
        val context = ApplicationProvider.getApplicationContext<Context>()
        runBlocking {
            val member = fixtureMembership(requireNotNull(shopSession.actorUid()))
            val marker = requireNotNull(shopSession.verifiedShopReader?.verifiedShop(member) { true })
            val db = Shop.openDatabase(context, fixtureDatabase)
            try {
                db.dao().putPrimaryAuthority(PrimaryLocalAuthorityRow(projectId = "demo-bikepart-ci",
                    shopId = "synthetic-shop", datasetId = marker.datasetId, liveEpoch = marker.epoch,
                    checkoutFence = 0L, authorityEpoch = 1L, installationId = signer.publicIdentity.installationId))
            } finally { db.close() }
        }
        fun await(text: String) = compose.waitUntil(20_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        fun ledger() = runBlocking { repository.currentShop().pendingPrimaryLedger() }
        fun snapshot() = runBlocking { repository.currentShop().snapshot() }
        val title = "Synthetic primary catalog part"
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await("Add product")
                compose.onNodeWithText("Add product").performClick()
                compose.onNodeWithText("Title (required)").performTextInput(title)
                compose.onNodeWithContentDescription("Search categories").performScrollTo().performTextInput("Bolts")
                compose.onNode(hasText("Bolts") and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
                compose.onNodeWithText("Opening stock (pieces)").performScrollTo().performTextReplacement("3")
                compose.onNodeWithContentDescription("Selling price (whole rupees)").performScrollTo().performTextReplacement("80")
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithText("Save product").scrollProductSaveIntoView().performClick()
                await("Product details")
                compose.waitUntil(20_000) { snapshot().products.any { it.title == title } }
                val product = snapshot().products.single { it.title == title }
                assertEquals(3L, product.quantity)
                assertEquals(product.id, ledger().single().operationId)
                assertEquals("catalog-stock", ledger().single().kind)
                compose.confirmProductLifecycleAction("Delete product")
                compose.waitUntil(20_000) { snapshot().products.single { it.id == product.id }.deleted }
                await("Deleted product")
                compose.confirmProductLifecycleAction("Restore product")
                compose.waitUntil(20_000) { !snapshot().products.single { it.id == product.id }.deleted }
                assertEquals(3L, snapshot().products.single { it.id == product.id }.quantity)
                assertEquals(listOf(1L, 2L, 3L), ledger().map { it.sequence })
                assertTrue(ledger().all { it.kind == "catalog-stock" })
            }
        } finally {
            runBlocking { repository.close() }
            context.deleteDatabase(fixtureDatabase)
        }
    }
}
