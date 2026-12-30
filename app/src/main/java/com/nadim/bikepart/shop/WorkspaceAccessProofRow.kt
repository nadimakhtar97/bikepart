package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.VerifiedShop

/** This Room generation's last server-verified grant, never portable or synced.
 * Negative verification retains the old identity; a changed epoch cannot be
 * silently accepted by restarting or signing in as another member. */
@Entity(tableName = "workspace_access_proof")
internal data class WorkspaceAccessProofRow(
    @PrimaryKey val id: Int = 1,
    val memberUid: String,
    val role: String,
    val permissionKey: String,
    val datasetId: String,
    val liveEpoch: String,
    val usable: Boolean,
    val identityChanged: Boolean,
) {
    fun identity() = VerifiedShop(datasetId, liveEpoch)
    fun matches(member: ShopMembership) = memberUid == member.uid && role == member.role.wireName &&
        permissionKey == workspacePermissionKey(member)

    companion object {
        fun verified(member: ShopMembership, shop: VerifiedShop) = WorkspaceAccessProofRow(
            memberUid = member.uid, role = member.role.wireName, permissionKey = workspacePermissionKey(member),
            datasetId = shop.datasetId, liveEpoch = shop.epoch, usable = true, identityChanged = false,
        )
    }
}

private fun workspacePermissionKey(member: ShopMembership) = member.permissions.map { it.wireName }.sorted().joinToString(",")
