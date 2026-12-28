package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Post-change verification of real navigation → ViewModel → Room durable schema capture.
 * No publication, Firebase account, remote drain or product baseline is needed.
 */
@HiltAndroidTest
class LiveSchemaWorkflowTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun text(id: Int) = context.getString(id)
    private fun snapshot() = runBlocking { repository.currentShop().snapshot() }
    private fun await(label: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(label: String) {
        await(label)
        compose.onNodeWithText(label).performScrollTo().assertIsEnabled().performClick()
    }

    private fun intents(name: String): Map<String, JSONObject> = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY,
    ).use { db ->
        db.rawQuery("SELECT operationId, state, payloadJson FROM live_sync_outbox", null).use { rows ->
            buildMap {
                while (rows.moveToNext()) {
                    assertEquals("Offline UI writes must remain durable without enrolling another account", "awaiting-enrollment", rows.getString(1))
                    put(rows.getString(0), JSONObject(rows.getString(2)))
                }
            }
        }
    }

    private fun assertCaptured(name: String, previous: Set<String>, key: String, field: String, value: Any): Set<String> {
        val captured = intents(name)
        val newIds = captured.keys - previous
        assertEquals("Each UI action must atomically commit one new schema intent", 1, newIds.size)
        val payload = captured.getValue(newIds.single())
        assertEquals(TestShopSession.admin.uid, payload.getString("actorUid"))
        val changes = payload.getJSONArray("changes")
        val matching = (0 until changes.length()).map { changes.getJSONObject(it) }
            .filter { it.getString("recordKey") == key }
        assertEquals("The durable action must name the changed schema identity", 1, matching.size)
        assertEquals(value, matching.single().getJSONObject("fields").get(field))
        return captured.keys
    }

    @Test fun categoryAndChoiceFieldActionsCommitDurableIntentsThroughRealAppRoutes() {
        val name = "live-schema-workflow-${UUID.randomUUID()}.db"
        shopSession.databaseName = name
        val categoryName = "Synthetic workflow category"
        val renamed = "Synthetic renamed workflow category"
        val fieldName = "Synthetic pad material"
        val optionName = "Synthetic ceramic"
        // Borrow the application's Shop handle; UI observes this same Room instance.
        val original = snapshot()
        var operations = intents(name).keys
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                await(text(R.string.dest_more))
                compose.onNodeWithText(text(R.string.dest_more)).assertIsEnabled().performClick()
                click(text(R.string.more_edit_categories))
                click(text(R.string.category_add))
                compose.onNodeWithText(text(R.string.category_name_label)).performTextReplacement(categoryName)
                compose.onNode(hasText(text(R.string.category_add)) and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntil(15_000) { snapshot().categories.any { it.name == categoryName } }
                val categoryId = snapshot().categories.single { it.name == categoryName }.id
                operations = assertCaptured(name, operations, "categories-$categoryId", "name", categoryName)

                compose.onNodeWithContentDescription(context.getString(R.string.rename, categoryName))
                    .performScrollTo().performClick()
                compose.onNodeWithText(text(R.string.category_name_label)).performTextReplacement(renamed)
                compose.onNodeWithText(context.getString(R.string.save, categoryName)).performClick()
                compose.waitUntil(15_000) { snapshot().categories.single { it.id == categoryId }.name == renamed }
                operations = assertCaptured(name, operations, "categories-$categoryId", "name", renamed)

                compose.onNode(hasText(renamed) and hasClickAction()).performScrollTo().performClick()
                click(text(R.string.catalog_add_category_field))
                compose.onNodeWithText(text(R.string.field_name_label)).performScrollTo().performTextReplacement(fieldName)
                click(text(R.string.single_choice))
                click(text(R.string.field_create))
                compose.waitUntil(15_000) { snapshot().attributes.any { it.name == fieldName } }
                val fieldId = snapshot().attributes.single { it.name == fieldName }.id
                operations = assertCaptured(name, operations, "attributes-$fieldId", "name", fieldName)

                compose.onNodeWithText(context.getString(R.string.new_option_for, fieldName))
                    .performScrollTo().performTextReplacement(optionName)
                click(text(R.string.add_option))
                compose.waitUntil(15_000) { snapshot().options.any { it.name == optionName } }
                val optionId = snapshot().options.single { it.name == optionName }.id
                operations = assertCaptured(name, operations, "options-$optionId", "name", optionName)

                click(text(R.string.field_make_required))
                compose.waitUntil(15_000) { snapshot().attributes.single { it.id == fieldId }.required }
                operations = assertCaptured(name, operations, "attributes-$fieldId", "required", true)

                compose.onNode(hasText(optionName) and hasClickAction()).performScrollTo().performClick()
                compose.onNode(hasText(text(R.string.category_confirm_inactive)) and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntil(15_000) { snapshot().options.single { it.id == optionId }.retired }
                operations = assertCaptured(name, operations, "options-$optionId", "retired", true)

                click(text(R.string.catalog_retire_field))
                compose.onNode(hasText(text(R.string.category_confirm_inactive)) and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntil(15_000) { snapshot().attributes.single { it.id == fieldId }.retired }
                operations = assertCaptured(name, operations, "attributes-$fieldId", "retired", true)
                compose.onNodeWithText(fieldName).assertExists()
                compose.onNodeWithText(optionName).assertExists()
                compose.onNodeWithText(text(R.string.add_option)).assertDoesNotExist()
                assertEquals(original.products, snapshot().products)
                assertEquals(original.carts, snapshot().carts)
            }
            val saved = snapshot()
            runBlocking { repository.close() }
            runBlocking {
                Shop.open(context, name).use { reopened ->
                    assertEquals(saved.categories, reopened.snapshot().categories)
                    assertEquals(saved.attributes, reopened.snapshot().attributes)
                    assertEquals(saved.options, reopened.snapshot().options)
                }
            }
            assertEquals("Schema intents must survive application repository closure and Room reopen", operations, intents(name).keys)
        } finally {
            runBlocking { repository.close() }
            context.deleteDatabase(name)
        }
    }
}
