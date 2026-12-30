package com.nadim.bikepart.sync

/** Replication policy, not a declaration that every adapter has been implemented. */
internal enum class LiveTablePolicy {
    PublicEditable,
    SplitPublicPrivate,
    PrivateManifest,
    TransactionalStock,
    ImmutableHistory,
    SharedCart,
    CheckoutPrivate,
    LocalOnly,
    AcceptedVersionEvidence,
}

internal val liveTablePolicies = mapOf(
    "customer_contacts" to LiveTablePolicy.CheckoutPrivate,
    "customer_contact_outbox" to LiveTablePolicy.LocalOnly,
    "categories" to LiveTablePolicy.PublicEditable,
    "products" to LiveTablePolicy.SplitPublicPrivate,
    "balances" to LiveTablePolicy.TransactionalStock,
    "opening_stock" to LiveTablePolicy.ImmutableHistory,
    "shop_state" to LiveTablePolicy.LocalOnly,
    "category_attributes" to LiveTablePolicy.PublicEditable,
    "attribute_options" to LiveTablePolicy.PublicEditable,
    "attribute_values" to LiveTablePolicy.PublicEditable,
    "motorcycle_makes" to LiveTablePolicy.PublicEditable,
    "motorcycle_models" to LiveTablePolicy.PublicEditable,
    "storage_locations" to LiveTablePolicy.PublicEditable,
    "product_fitments" to LiveTablePolicy.PublicEditable,
    "product_locations" to LiveTablePolicy.PublicEditable,
    "product_photos" to LiveTablePolicy.PrivateManifest,
    "product_templates" to LiveTablePolicy.SplitPublicPrivate,
    "stock_corrections" to LiveTablePolicy.ImmutableHistory,
    "carts" to LiveTablePolicy.SharedCart,
    "cart_lines" to LiveTablePolicy.SharedCart,
    "cart_sequence" to LiveTablePolicy.LocalOnly,
    "draft_numbers" to LiveTablePolicy.ImmutableHistory,
    "member_profiles" to LiveTablePolicy.LocalOnly,
    "sales" to LiveTablePolicy.ImmutableHistory,
    "sale_lines" to LiveTablePolicy.ImmutableHistory,
    "stock_arrivals" to LiveTablePolicy.ImmutableHistory,
    "barcode_aliases" to LiveTablePolicy.PublicEditable,
    "barcode_assignments" to LiveTablePolicy.ImmutableHistory,
    "product_photo_sync" to LiveTablePolicy.LocalOnly,
    "managed_photo_state" to LiveTablePolicy.LocalOnly,
    "managed_photo_pending" to LiveTablePolicy.LocalOnly,
    "managed_photo_accepted" to LiveTablePolicy.LocalOnly,
    "live_sync_outbox" to LiveTablePolicy.LocalOnly,
    "live_record_versions" to LiveTablePolicy.AcceptedVersionEvidence,
    "live_sync_inbox" to LiveTablePolicy.LocalOnly,
    "live_sync_checkpoints" to LiveTablePolicy.LocalOnly,
    "live_sync_clock" to LiveTablePolicy.LocalOnly,
    "live_sync_errors" to LiveTablePolicy.LocalOnly,
    "live_sync_enrollments" to LiveTablePolicy.LocalOnly,
    "primary_activation_pending" to LiveTablePolicy.LocalOnly,
    "primary_history_cursor" to LiveTablePolicy.LocalOnly,
    "primary_local_authority" to LiveTablePolicy.LocalOnly,
    "primary_stock_ledger" to LiveTablePolicy.LocalOnly,
    "primary_stock_projection" to LiveTablePolicy.LocalOnly,
    "primary_stock_projection_cursor" to LiveTablePolicy.LocalOnly,
    "primary_stock_snapshot_progress" to LiveTablePolicy.LocalOnly,
    "secondary_checkout_requests" to LiveTablePolicy.LocalOnly,
    "secondary_stock_requests" to LiveTablePolicy.LocalOnly,
    "workspace_access_proof" to LiveTablePolicy.LocalOnly,
)

internal fun requireLiveTableCoverage(tables: Set<String>) {
    require(tables == liveTablePolicies.keys) {
        "Update live sync policy: unclassified=${tables - liveTablePolicies.keys}, stale=${liveTablePolicies.keys - tables}"
    }
}
