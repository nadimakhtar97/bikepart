# Sync shop records through Room

Each shop has one catalog. Firestore holds confirmed shared records and every BikePart screen reads Room. Apply related remote records together in Room so Stock, scanning, search and product details agree. Retire the separate Shared catalog view when the regular screens use those records.

Save each permitted local edit and its queued operation in one Room transaction. Assign permanent identities locally and reuse the same operation identity on retry. Either Admin can create and edit products. Merge edits to different fields and route competing edits to the same field or possible duplicate products to Admin review.

For the pre-release cutover, preserve the shop and product identities before clearing the old Firestore catalog and its initial upload marker. Seed from the Room database selected by an Admin. Preserve both phones' local records through an additive migration and review unmatched products from the other phone. Existing QR labels and SKUs retain their meaning across phones.

Each phone uses one Room database. The signed-in account's permissions govern navigation, queries and actions. The last verified permissions allow offline browsing for that account. Firestore checks current permissions when the phone submits writes. Signing out must remove the previous account's route and display state.

First sync catalog records and their category, attribute, fitment, storage location and barcode dependencies. Display confirmed on-hand stock during this phase. Connect arrivals, corrections, checkout and sales history together under [ADR 0006](0006-allocate-stock-for-offline-checkout.md). Unfinished carts stay on the phone that created them.
