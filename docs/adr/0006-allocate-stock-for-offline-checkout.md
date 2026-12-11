# Allocate stock to one phone for offline checkout

> **Partial policy supersession:** [ADR 0009](0009-automatic-live-sync.md)
> replaces the phone-local draft-cart visibility, Spark-only infrastructure,
> legacy catalog activation prerequisite and ordinary editable-field Admin
> conflict choice below for the planned v2 protocol. Shared drafts retain
> origin-installation checkout authority; v2 readiness replaces legacy publication
> readiness, not stock validation. This is not a production activation claim.
> Until authorized cutover, legacy behavior remains applicable. Transactional
> stock, staged checkout, allocation/proof, immutable receipt, revoked-sale review
> and reconciliation safeguards are not superseded. References to Admin review
> remain valid for financial, permission and integrity recovery, not ordinary LWW
> field overlaps. See the [rollout gates](../sync/live-rollout.md).

BikePart needs two phones to edit the same shop and one of them to complete cash sales during an outage. Hold an explicit quantity of each stocked product for the designated offline checkout phone so the other phone cannot sell those same pieces online.

## Stock and phone replacement

The Admin sets each allocation, which defaults to zero. Completing an offline sale consumes the phone's local allocation. When the sale is confirmed by Firestore, its receipt and its deductions from shared on-hand stock and the shared allocation take effect together at the checkout commit. Online checkout can sell only stock outside the outstanding allocation. Unfinished carts stay on their original phone and reserve no stock under [ADR 0005](0005-cap-unfinished-carts-at-on-hand-stock.md).

Offline stock arrivals and corrections leave the checkout allowance unchanged until they sync and any revised allocation is confirmed. If the designated phone is lost, hold its outstanding allocation until the Admin reconciles physical stock and available sales records. Retire the old designation before allocating stock to the replacement.

## Sync and reconciliation

Use Room to save each offline change and its queued operation in one local transaction. Cloud Firestore on Spark holds the shared records. Give each operation a stable ID so retries cannot apply it twice. Process each phone's queue in order, holding dependent changes when an operation conflicts while allowing unrelated changes to continue.

Seed a shared balance document for every stocked product while activating the confirmed catalog. Each synced arrival or correction updates its shared balance and writes an immutable operation receipt in one Firestore transaction. Apply confirmed remote quantities through Room stock confirmations so the app's existing screens keep reading one local balance.

### Staged checkout

Firestore Security Rules limit document lookups in a transaction. Stage checkout in bounded transactions so the server can verify every product deduction while preserving the current cart size on Spark. Each stage validates one declared product and records one hold for that attempt and product. A hold makes the affected units unavailable to competing checkout and stock changes. The on-hand quantity and shared allocation change at the commit.

One final Firestore transaction verifies that every declared product has a hold, revalidates the current membership and any offline checkout designation, and publishes the immutable receipt with the commit marker. All deductions take effect at that marker. Stock readers and writers must use the committed balances immediately, including during cleanup of the holds. Keep the marker and stock status separate from customer and tender details so catalog readers retain their approved access.

Store a random 256-bit installation secret in Android's no-backup files and use its SHA-256 fingerprint as the public designation. Allocation updates publish that designation with the stock balances. A designated offline checkout writes a proof with its new attempt; Firestore rules verify the secret against the active designation, and clients cannot read proofs.

If checkout access is revoked before an offline sale syncs, the still-designated installation can publish an immutable review proposal using that proof. The proposal does not change stock. An Admin reviews it and records the receipt through the same staged checkout transaction, which commits the receipt, stock deductions, allocation consumption and review state together. Keep the allocation held until every pending review is resolved; then retire the designation before assigning a replacement. Retirement clears the active pointer but keeps the stock hold until the Admin confirms the physical count and new allocation.

Keep the sale ID stable across retries and restarts. Give each checkout attempt its own identity so a changed cart can retry after the earlier attempt is canceled. Recover a committed receipt by sale ID after a lost response. A canceled or expired attempt releases only its own holds. Cleanup may be retried and must preserve the deductions of a committed sale. A completed offline cash sale whose upload is canceled or denied stays in Room for Admin reconciliation, and the shared allocation remains held until it is consumed or reconciled.

The Admin resolves business conflicts in BikePart and can inspect them in the Firebase console. Show pending changes, conflicts, the last successful sync, and the offline allowance remaining on the designated phone. Changes from a user whose access was revoked require Admin review. Preserve completed cash sales locally for reconciliation even when access is revoked before sync. Correct stock discrepancies through a stock correction that preserves sale history.

## Shop access and photos

Use Firebase Authentication with Google sign-in. Each membership has one role. Admin has full access and can manage explicit permissions. Owner can complete sales and receive additional permissions. Staff starts with read access to the catalog, selling prices, storage locations, and on-hand stock. The Admin can use the same account on both phones. Firestore Security Rules enforce permissions when queued changes sync.

Store the product photos in a private Google Drive folder and store their file IDs in Firestore. The Admin's two phones sync photos initially. Staff photo access is deferred.
