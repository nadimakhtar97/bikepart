package com.nadim.bikepart

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.MemberProfileRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.toShopMember
import com.nadim.bikepart.sync.ShopRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Schema25MemberProfileMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val name = "schema25-member-profile-test.db"

    @Test fun migrationFrom24AddsMemberProfilesAndKeepsStock() = runBlocking {
        context.deleteDatabase(name)
        val marker = Shop.open(context, name).use { shop ->
            val categoryId = shop.snapshot().categories.first().id
            val productId = shop.createProduct("Synthetic nut", categoryId, "", "3", "5")
            shop.snapshot().products.single { it.id == productId }.id
        }
        HistoricalSchemaFixture.reconstruct(context, name, version = 24)
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            assertEquals("fixture must really be schema 24", 24, raw.version)
        }

        val db = Shop.openDatabase(context, name)
        try {
            val dao = db.dao()
            assertTrue("marker product must survive migration", dao.products().any { it.id == marker })
            val row = MemberProfileRow(
                uid = "member-1",
                displayName = "Synthetic Member",
                phone = "9000000000",
                email = "member@example.test",
                role = "pendingApproval",
                active = false,
                permissions = "",
                updatedAtMillis = 42,
            )
            dao.putMemberProfile(row)
            assertEquals("DAO round-trip", row, dao.memberProfile(row.uid))
            assertEquals("observeMemberProfile emits stored row", row, dao.observeMemberProfile(row.uid).first())
            assertEquals("allMemberProfiles lists stored row", listOf(row), dao.allMemberProfiles())
            val member = row.toShopMember()
            assertEquals(ShopRole.PendingApproval, member.role)
            assertEquals("Synthetic Member", member.displayName)
            assertEquals("9000000000", member.phone)
            assertEquals("member@example.test", member.email)
            assertTrue("pending profile carries no grants", member.permissions.isEmpty())
        } finally {
            db.close()
        }

        val tables = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            assertEquals("migrated database version", 25, raw.version)
            raw.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
        }
        assertTrue("member_profiles table must exist", "member_profiles" in tables)
    }
}
