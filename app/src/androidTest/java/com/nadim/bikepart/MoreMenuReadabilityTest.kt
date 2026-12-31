package com.nadim.bikepart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.settings.MoreScreen
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MoreMenuReadabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun moreMenuKeepsSafetyAndRecoveryDescriptionsReadable() {
        val member = mutableStateOf(ShopMembership("admin", ShopRole.Admin, emptySet()))
        val appearance = mutableStateOf(Appearance.Light)
        val fontScale = mutableStateOf(1f)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val shop = ShopSnapshot(emptyList(), emptyList(), 0L, Appearance.Light)
        val selected = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.value),
                LocalShopMembership provides member.value) {
                BikepartTheme(appearance.value) {
                    Surface(Modifier.width(320.dp).height(650.dp)) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            MoreScreen(shop, false, {}, {}, { selected += "sync" }, {}, {}, {},
                                { selected += "inactive" }, {}, {}, {}, { selected += "backups" },
                                updates = {}, showDeveloper = false, primaryCheckoutEnabled = true)
                        }
                    }
                }
            }
        }
        val labels = listOf(R.string.product_lifecycle_archive_supporting, R.string.more_sync_status_supporting,
            R.string.more_shop_backups_supporting, R.string.more_edit_categories, R.string.more_manage_fitment,
            R.string.more_sales_history_supporting, R.string.more_reports_supporting,
            R.string.settings_theme_options).map(context::getString)
        for (theme in listOf(Appearance.Light, Appearance.Dark)) for (font in listOf(1f, 2f)) {
            compose.runOnIdle { appearance.value = theme; fontScale.value = font }
            for (label in labels) {
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertTrue("More menu must show all of '$label' at $theme/$font",
                    layouts.isNotEmpty() && layouts.all { layout ->
                        !layout.didOverflowHeight &&
                            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) == label.length &&
                            (0 until layout.lineCount).all { line ->
                                !layout.isLineEllipsized(line) &&
                                    layout.getLineLeft(line) >= -1f &&
                                    layout.getLineRight(line) <= layout.size.width + 1f
                            }
                    })
            }
            val inactive = compose.onNode(hasText(context.getString(R.string.more_archived_products)) and hasClickAction())
            inactive.performScrollTo().assertIsDisplayed()
            if (theme == Appearance.Dark && font == 2f) {
                File(context.getExternalFilesDir(null), "more-menu-dark-large.png").outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
        compose.onNode(hasText(context.getString(R.string.sync_status)) and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText(context.getString(R.string.more_archived_products)) and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasText(context.getString(R.string.more_shop_backups)) and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("sync", "inactive", "backups"), selected)
        compose.runOnIdle { member.value = ShopMembership("staff", ShopRole.Staff, emptySet()) }
        compose.onNodeWithText(context.getString(R.string.more_shop_backups)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.more_archived_products)).assertExists()
        compose.onNodeWithText(context.getString(R.string.more_edit_categories)).assertDoesNotExist()
    }
}
