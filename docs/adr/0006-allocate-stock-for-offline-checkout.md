# Allocate stock to one phone for offline checkout

BikePart needs two phones to edit the same shop and one of them to complete cash sales during an outage. Hold an explicit quantity of each stocked product for the designated offline checkout phone so the other phone cannot sell those same pieces online.

## Stock and phone replacement

The Admin sets each allocation, which defaults to zero. Completing an offline sale consumes the phone's local allocation. When the sale syncs, record the sale and deduct its quantity from both on-hand stock and the shared allocation in one transaction. Online checkout on the other phone can sell only stock outside the outstanding allocation. Unfinished carts stay on their original phone and continue to reserve no stock under [ADR 0005](0005-cap-unfinished-carts-at-on-hand-stock.md).

Offline stock arrivals and corrections leave the checkout allowance unchanged until they sync and any revised allocation is confirmed. If the designated phone is lost, hold its outstanding allocation until the Admin reconciles physical stock and available sales records. Retire the old designation before allocating stock to the replacement.

## Sync and reconciliation

Use Room to save each offline change and its queued operation in one local transaction. Cloud Firestore on Spark holds the shared records. Give each operation a stable ID so retries cannot apply it twice. Process each phone's queue in order, holding dependent changes when an operation conflicts while allowing unrelated changes to continue.

Seed a shared balance document for every stocked product while activating the confirmed catalog. Each synced arrival, correction or sale updates its shared balance with an immutable operation receipt in one Firestore transaction. A multi-product sale updates all affected balances atomically. Apply confirmed remote quantities through Room stock confirmations so the app's existing screens keep reading one local balance.

The Admin resolves business conflicts in BikePart and can inspect them in the Firebase console. Show pending changes, conflicts, the last successful sync, and the offline allowance remaining on the designated phone. Changes from a user whose access was revoked require Admin review. Preserve completed cash sales locally for reconciliation even when access is revoked before sync. Correct stock discrepancies through a stock correction that preserves sale history.

## Shop access and photos

Use Firebase Authentication with Google sign-in. Each membership has one role. Admin has full access and can manage explicit permissions. Owner can complete sales and receive additional permissions. Staff starts with read access to the catalog, selling prices, storage locations, and on-hand stock. The Admin can use the same account on both phones. Firestore Security Rules enforce permissions when queued changes sync.

Store the product photos in a private Google Drive folder and store their file IDs in Firestore. The Admin's two phones sync photos initially. Staff photo access is deferred.
