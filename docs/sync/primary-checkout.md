# Checkout: one shop, one stock authority

**Current design:** strict primary phone. Manual per-product allocation is retired. The source must be reviewed and tested as one ordered stack before Connected Staging is enabled. This document is not authorization to publish Functions, rules, or an app.

## How a sale works

Think of the primary device as the shop's cash counter and stock notebook. If there are ten brake pads, it knows all ten. There is no duplicate set of ten reserved for another phone.

| Phone | Connection | What can happen |
|---|---|---|
| Designated primary, authorized cashier | Verified online | Commit locally, publish the exact same sale to Firebase. |
| Designated primary, authorized cashier | Actually offline with a verified local grant | Commit locally against the full verified stock and queue the same sale. |
| Secondary, authorized cashier | Online, primary reachable | Send a signed checkout request; primary validates and commits; secondary receives the original confirmed receipt. |
| Secondary | Offline or primary unreachable | Keep the draft/request. Never fabricate a receipt or deduct stock. |
| Any phone | Access check pending, revoked, or uncertain | Do not treat that state as offline permission. |

An Admin selects the installation. The shop Owner can sign in there with their own Google account and Checkout permission. No manual popup approval is required for each secondary sale. A cashier's role and device authority are separate checks. See [Using Sync status day to day](live-sync-explainer.md#using-sync-status-day-to-day) for the exact setup and request labels.

```mermaid
flowchart TD
  S[Secondary online] -->|same request ID| Q[Firebase signed queue]
  Q --> P[Primary verifies permissions and stock]
  A[Primary own checkout] --> P
  P --> R[(Room: receipt + deduction + ordered journal)]
  R -->|when reachable| F[Firebase signed publication]
  F -->|verified result| S
  F --> H[Bounded stock and history projection to followers]
```

Two cashiers requesting the last item cannot each consume it: the primary Room transaction permits only one. Firebase verifies installation key, authority epoch and ordered sequence; retries with the same ID return the same receipt instead of another deduction. An ambiguous response requires recovery, not a new sale. A secondary cashier remains the original receipt owner.

## Inventory and metadata

All stock changes, product opening, archive/delete/restore, and sales use the same authority. An offline secondary can still browse or draft when its permissions allow, but it cannot reduce stock; an online secondary sends an authorized request. Ordinary descriptive edits and new lookup/attribute metadata may still sync, without any stock mutation. A metadata edit cannot create or restore a stock-bearing product.

Firebase client rules deny direct stock and sale reads/writes even before a primary is selected. The callable service exposes permission-scoped signed evidence, stock snapshots and history. Admin-only buying prices and private customer details are not exposed to other cashiers.

No per-SKU quotas or 450-product reservation limit. The primary ledger and followers use paged evidence, stable product IDs and durable cursors. The 50,000-item local emulator materialization and restart tests demonstrate bounded setup; actual hosted network transfer speed is a separate measurement.

## Phone replacement and loss

**Normal replacement:** Admin requests drain. The old phone stops new work, settles admitted activity, proves the last confirmed sequence and seals its local grant. A newly enrolled device prepares verified stock/history, activates under a new authority epoch, and continues the global sequence. The old installation cannot sell again by replaying old credentials.

**Lost or wiped phone:** Admin explicitly retires the lost installation, acknowledges unsynced receipts may be missing, resolves outstanding requests and physically counts stock. Auditable corrections reconcile actual quantities; no invented receipts. Replacement only activates from verified evidence. A receipt that never left the lost phone cannot be recreated automatically. No zero-data-loss promise. Cloud/D2D backup excludes the local database authority material and portable backup cannot clone authority.

### Choose the right recovery path

| Situation | Safe next step |
| --- | --- |
| Primary is locked, asleep, or briefly disconnected | Wake it and reconnect. Keep original waiting work; don't replace a device merely because a request is slow. |
| Old primary is available and can still sync | Use the planned replacement path below. |
| Old phone is permanently lost, wiped, or cannot be safely closed | Use lost-primary recovery only after ensuring the old installation will never be used for shop sales again. |

Do not clear app data, uninstall BikePart, or restore another backup to
fix a waiting request. A local sale that has not synced may exist only
on the old phone. A disconnected phone cannot learn that its authority
was revoked. If you cannot prevent its further use for sales, stop and
resolve that risk before replacing it.

### Planned replacement (Admin)

1. Open **More → Sync status → Primary checkout phone**. On the Admin
   phone, choose **Replace primary phone** and read the warning. Confirm
   **Start closing old phone** only when ready to stop new requests.
2. Keep the old phone connected and signed in. **Closing the old primary
   phone** means retirement is not yet confirmed. If asked to sign in
   as the original user who created pending stock work, do that on the
   old phone; signing in as Admin does not replace that user's original
   signed work.
3. Wait for **Old primary phone closed**. Then register a different
   connected phone, copy its phone code, select it as primary and
   activate it using an account with Checkout permission. Check that it
   shows **Primary phone ready**. See the
   [exact selection steps](live-sync-explainer.md#primary-phone-setup-and-recovery-are-separate-actions).

### Permanent loss or wipe (Admin)

Only use these controls where the primary runtime is enabled, on an online
Admin phone with verified access. They are not normal sync controls.

1. Under **More → Sync status → Lost primary phone recovery**, tap
   **Recover lost phone**. Confirm both that the old phone is permanently
   retired from all shop sales and that unsynced sales may be lost. Tap
   **Confirm recovery** only if both statements are true. If the app was
   interrupted and offers **Resume verified recovery**, use that rather than
   declaring the same lost phone again.
2. When **Physical counts required** appears, use **Mark old requests
   for review** and confirm. If the button remains, repeat until the
   queued review work is done. This does not create receipts or give
   permission to resell goods whose earlier sale is uncertain.
3. Count the actual pieces on the shelves. The **Last server quantity** is
   a reference, not the answer. Enter an explicit **Physical count** for
   every product, including zero. Archived products must be zero; a deleted
   product may still have physical units retained for Restore.
4. Tap **Save entered counts**. Check the **Physical count saved** values
   before choosing **Next products**. Use **Previous products** to revisit
   earlier entries. A reply that is not confirmed may already have saved;
   use **Retry exact counts** or **Refresh primary status** to resolve it
   before making another count change.
5. Once all products have been counted and the old requests marked for
   review, tap **Verify all physical counts**. Verification checks all
   stock and catalog pages. If it reports missing counts, return to
   counting. If a verification reply is interrupted, reconnect and use
   **Continue verification** when offered. Wait for **Physical stock
   verified**; don't select a replacement during counting or verification.
6. Select a different registered phone. It must verify the counted stock
   and activate before checkout resumes. The old signing authority is no
   longer accepted by the server. If the lost phone turns up, do not use it
   for shop sales or attempt to upload its old offline work as new sales.

Example: the last synced receipt left 2 brake pads. An unsynced offline
sale might have left only 1 on the shelf. Enter 1, not 2. The recovery
records an auditable Physical count adjustment; it does not invent a sales
receipt for the missing sale, and a genuinely lost receipt stays missing.

### Review a checkout whose outcome is unknown

If a previously submitted checkout shows **Review lost-phone outcome**, it
is locked because the old phone might already have sold those goods. Compare
the payment, available receipts and physical goods with the Admin. If that
specific checkout shows **Close reviewed cart**, use it only after completing
this review, then confirm **Close without receipt**. A reviewed-and-closed
cart cannot be sold again; closing it neither creates a receipt nor deducts
stock. Keep any necessary accounting record separately. Do not close a
known-confirmed sale or make up a receipt to balance the inventory.

This distinction between pending and confirmed records is also common in
POS systems: [Square's offline payment guide](https://squareup.com/help/us/en/article/8551-view-offline-payments)
warns that unuploaded offline payments can be lost, and
[Shopify's stock count guide](https://help.shopify.com/en/manual/inventory-and-locations/inventory-counts)
separates counted physical quantities from recorded on-hand stock. BikePart
uses its own stricter cash-sale and primary-authority protocol; these sources
are operational inspiration, not evidence that those products share BikePart's
architecture.

## What to verify before Staging activation

- Last unit contention with two secondary requests; offline primary checkout, reconnect and same-ID retries.
- Background request wake, locked/idle physical Samsung, weak connection, response loss, process restart, permission recheck and revocation.
- 50k items: fresh primary/follower, interruption and exact resume, ordered incremental changes.
- Normal drain/seal and lost device with unsynced sale, real count reconciliation; old phone late upload denied.
- Admin selection and Owner checkout, private cost audiences and no manual allocation controls.
- Matching reviewed Functions source, rules, Android build, dedicated Staging account, and explicit approval. Production remains untouched. No hosted data is erased automatically.

See [ADR 0012](../adr/0012-primary-checkout-authority.md), the [interactive explainer](../superpowers/plans/BikePart-Checkout-Architecture.html), and the [implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md).
