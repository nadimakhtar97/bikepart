package com.nadim.bikepart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.MotorcycleMake
import com.nadim.bikepart.shop.MotorcycleModel
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.StorageLocation
import com.nadim.bikepart.ui.catalog.FindingLookupsRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FindingLookupSettingsTest {
    @get:Rule val compose = createComposeRule()

    private val base = ShopSnapshot(
        emptyList(), emptyList(), 0, Appearance.Light,
        makes = listOf(MotorcycleMake("hero", "Hero", true), MotorcycleMake("honda", "Honda")),
        models = listOf(MotorcycleModel("splendor", "hero", "Splendor"), MotorcycleModel("shine", "honda", "Shine")),
        locations = listOf(StorageLocation("shelf", "Shelf A-01")),
    )

    @Test fun retirementRequiresConfirmationAndCancelDoesNotWrite() {
        val calls = mutableListOf<String>()
        compose.setContent {
            BikepartTheme {
                FindingLookupsRoute(base, false,
                    { calls.add(it) }, { calls.add(it) }, { calls.add(it) }, { _, _ -> }, { _, _, _ -> }, { _, _ -> })
            }
        }
        compose.onNodeWithContentDescription("Retire Honda").assertIsDisplayed()
        capture("01-list")
        compose.onNodeWithContentDescription("Retire Honda").performScrollTo().performClick()
        compose.onNodeWithText("Retire Honda?").assertIsDisplayed()
        capture("02-confirmation")
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
        compose.onNodeWithContentDescription("Retire Honda").performScrollTo().performClick()
        compose.onNode(hasText("Retire") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(listOf("honda"), calls) }
    }

    @Test fun retiredMakeDoesNotReportItsModelAsActiveAndAddMakeIsReachable() {
        val data = mutableStateOf(base.copy(makes = base.makes.take(1), models = base.models.take(1)))
        compose.setContent {
            BikepartTheme {
                FindingLookupsRoute(data.value, false, {}, {}, {}, { _, _ -> }, { _, _, _ -> }, { _, _ -> })
            }
        }
        compose.onNodeWithText("No active makes").assertExists()
        compose.onNodeWithText("Retired makes (1)").performScrollTo().performClick()
        capture("03-retired-only")
        compose.onNodeWithContentDescription("Add make to create a model").performScrollTo().performClick()
        compose.onNodeWithText("Make name").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Retired or unavailable models (1)").performScrollTo().performClick()
        compose.onNodeWithText("Unavailable · make retired").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { data.value = base }
        compose.onNodeWithText("Add model").assertExists()
    }

    @Test fun emptySearchShowsClearActionAndRevealsMatchingRetiredName() {
        compose.setContent {
            BikepartTheme { FindingLookupsRoute(base, false, {}, {}, {}, { _, _ -> }, { _, _, _ -> }, { _, _ -> }) }
        }
        compose.onNodeWithContentDescription("Search makes, models or locations").performTextInput("xyz")
        compose.onNodeWithText("No matching names").assertExists()
        compose.onNodeWithContentDescription("Search makes, models or locations").performImeAction()
        capture("04-no-results")
        compose.onNodeWithText("Clear search").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Search makes, models or locations").performTextReplacement("Hero")
        compose.onNode(hasText("Hero") and !hasSetTextAction()).assertExists()
        compose.onNodeWithText("Hero · Splendor").assertExists()
    }

    @Test fun rejectedCreationKeepsNameAndQueryUntilSuccessfulSave() {
        val data = mutableStateOf(base.copy(makes = base.makes.take(1), models = base.models.take(1)))
        val error = mutableStateOf<ShopError?>(null)
        val attempts = mutableListOf<String>()
        compose.setContent {
            BikepartTheme {
                FindingLookupsRoute(data.value, false, {}, {}, {},
                    { name, done ->
                        attempts.add(name)
                        if (name == "Hero") error.value = ShopError("That make is retired")
                        else {
                            data.value = data.value.copy(makes = data.value.makes + MotorcycleMake("new", name))
                            done()
                        }
                    },
                    { _, _, _ -> }, { _, _ -> }, error.value, { error.value = null })
            }
        }
        compose.onNodeWithContentDescription("Search makes, models or locations").performTextInput("xyz")
        compose.onNodeWithContentDescription("Search makes, models or locations").performImeAction()
        compose.onNodeWithContentDescription("Add make to create a model").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Make name").performTextInput("Hero")
        compose.onNode(hasText("Add make") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithContentDescription("Make name").assertTextContains("Hero")
        compose.onNodeWithText("That make is retired").assertExists()
        compose.onNodeWithContentDescription("Make name").performTextReplacement("Bajaj")
        compose.onNode(hasText("Add make") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Add model").assertExists()
        compose.onNodeWithText("No matching names").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("Hero", "Bajaj"), attempts) }
    }

    @Test fun remoteRetirementDismissesStaleConfirmation() {
        val data = mutableStateOf(base)
        val calls = mutableListOf<String>()
        compose.setContent {
            BikepartTheme {
                FindingLookupsRoute(data.value, false, { calls.add(it) }, {}, {},
                    { _, _ -> }, { _, _, _ -> }, { _, _ -> })
            }
        }
        compose.onNodeWithContentDescription("Retire Honda").performScrollTo().performClick()
        compose.onNodeWithText("Retire Honda?").assertIsDisplayed()
        compose.runOnIdle {
            data.value = base.copy(makes = base.makes.map { if (it.id == "honda") it.copy(retired = true) else it })
        }
        compose.onNodeWithText("Retire Honda?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
    }

    @Test fun darkLargeTextRetireRemainsReachable() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                BikepartTheme(Appearance.Dark) {
                    Box(Modifier.width(320.dp)) {
                        FindingLookupsRoute(base, false, {}, {}, {}, { _, _ -> }, { _, _, _ -> }, { _, _ -> })
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Retire Honda").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Retire Honda?").assertIsDisplayed()
        capture("05-dark-large")
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("fitmentScreenshots") != "true") return
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Compose is idle before system dialog/IME/window transitions have necessarily settled.
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(800)
        compose.waitForIdle()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val output = File(requireNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "fitment-$name.png")
        output.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

}
