# Sync shop records through Room

> **Partial policy supersession:** [ADR 0009](0009-automatic-live-sync.md)
> replaces the same-field/possible-duplicate Admin-choice policy below with
> recorded-edit-time field/group LWW and stable-ID validation, replaces phone-local
> draft-cart visibility with shared drafts plus origin-only checkout, and replaces
> the destructive pre-release catalog reset with non-destructive v2 preparation
> and explicit cutover. Equal product titles are not identity collisions and must
> not trigger automatic merging. Historical cutover instructions below are not
> the v2 procedure; use the [rollout guide](../sync/live-rollout.md). Room-first
> reads/writes, stable identities and permission isolation remain binding. This
> annotation changes design policy only: legacy behavior remains in use until
> separately authorized activation; it does not claim v2 is implemented or live.

Each shop has one catalog. Firestore holds confirmed shared records and every BikePart screen reads Room. Apply related remote records together in Room so Stock, scanning, search and product details agree. Retire the separate Shared catalog view when the regular screens use those records.

Save each permitted local edit and its queued operation in one Room transaction. Assign permanent identities locally and reuse the same operation identity on retry. Either Admin can create and edit products. Merge edits to different fields and route competing edits to the same field or possible duplicate products to Admin review.

For the pre-release cutover, preserve the shop and product identities before clearing the old Firestore catalog and its initial upload marker. Seed from the Room database selected by an Admin. Preserve both phones' local records through an additive migration and review unmatched products from the other phone. Existing QR labels and SKUs retain their meaning across phones.

Each phone uses one Room database. The signed-in account's permissions govern navigation, queries and actions. The last verified permissions allow offline browsing for that account. Firestore checks current permissions when the phone submits writes. Signing out must remove the previous account's route and display state.

First sync catalog records and their category, attribute, fitment, storage location and barcode dependencies. Display confirmed on-hand stock during this phase. Connect arrivals, corrections, checkout and sales history together under [ADR 0006](0006-allocate-stock-for-offline-checkout.md). Unfinished carts stay on the phone that created them.
