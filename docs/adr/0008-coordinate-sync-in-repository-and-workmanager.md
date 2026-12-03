# Coordinate sync in data repository and WorkManager

Move shop lifecycle (`ShopReplaced` reopening), connectivity observation, checkout mode routing,
and sync orchestration out of `ShopViewModel` into a Hilt-injected repository and sync coordinator.
Keep `ShopViewModel` as a thin `@HiltViewModel` UI state holder, use the existing
`HiltWorkerFactory` configuration on `ShopApplication`, and replace manual application overrides
with Hilt test bindings.

Sample `NET_CAPABILITY_VALIDATED` when the repository starts the checkout attempt. A validated
connection selects online checkout and subsequent connection loss follows the existing online
recovery path. An unvalidated connection selects checkout against the **Offline stock allocation**
([ADR 0006](0006-allocate-stock-for-offline-checkout.md)). Keep the selected mode for the attempt.

Add an `@HiltWorker` (`OutboxSyncWorker`) constrained to `NetworkType.CONNECTED` to drain
`stock_sync_outbox` and `catalog_mutations` when the app is closed. Enqueue immediate work with
`ExistingWorkPolicy.KEEP` after committed outbox writes, at startup, after restore, and on sign-in.
Use periodic reconciliation to catch pending rows if a process stops before enqueue or if
`KEEP` drops a trigger while a worker is finishing. Keep the legacy selling-price queue on its
foreground path.

The foreground coordinator and worker share an in-process `Mutex` for outbound drains. Reuse
the same catalog dependency and conflict rules in both paths. A conflict blocks dependent rows
while independent work continues. Serialize catalog conflict resolution with uploads and enqueue
a drain when an Admin action makes a row eligible again.

Verify `FirebaseAuth` and server-confirmed shop membership before draining. Leave rows untouched
while signed out and process each row under its original actor and dataset. On confirmed
revocation, route eligible offline **Sales** from the designated phone to **Offline sale review**
and record conflicts for other revoked writes. Return `Result.retry()` with exponential backoff
when transient errors, including an unavailable membership check, leave retryable work. Return
`Result.success()` when the account must sign in or the remaining rows are blocked on recorded
conflicts. Surface those conflicts in-app through Room.

Keep online checkout submission and resumption in the interactive checkout flow. Its pending
attempts continue to block later work for affected products. Sync can apply an already-confirmed
receipt and continue draining unrelated work. Keep live Firestore listeners and interactive-auth
Google Drive photo sync in the foreground coordinator.

The foreground app and worker share one Room instance for the active storage generation. Before
activating a restore, pause new submissions and give any submitted Firestore write a bounded time
to settle. If its outcome remains unresolved, defer activation and allow the Admin to retry.
After activation, reopen Room and restart observations for the new storage generation, even when
the dataset ID matches.

Use OkHttp and Retrofit for `GoogleDriveTransport` and `UpdateHttp`. Keep the Cloud Firestore SDK
for shop sync and staged checkout under [ADR 0006](0006-allocate-stock-for-offline-checkout.md) and
[ADR 0007](0007-sync-shop-records-through-room.md). Drive permits only HTTPS requests to
`www.googleapis.com` with redirects disabled, leaving HTTP 308 available to the resumable-upload
protocol. The updater permits a bounded number of HTTPS redirects to explicitly allowed GitHub
release asset hosts. Use normal certificate validation, retain `org.json` parsing, and preserve
`beforeRequest` abort checks, bounded streaming where used, and the updater's `fd.sync()`.

Keep active **Catalog** products, on-hand balances, **Offline stock allocations**, unfinished
**Carts**, and lookups in `ShopSnapshot` for cross-table transactional consistency. Read **Sales**,
**Stock arrivals**, **Stock corrections**, and barcode assignment history through targeted Room
flows with SQL-filtered windows. Require `ReadSales` for sales and historical receipts. Preserve
access to the receipt just created in checkout. Keep arrival and correction history Admin-only
and allow authorized scanner users to see assignment history for the exact barcode scanned.

Preserve existing sales search and device-local date semantics. Compute each day's exact count and
whole-rupee total over all matching sales, irrespective of the loaded receipt window. Preserve the
visible scroll anchor when sync inserts a sale above it. Clear loaded history when the account,
shop, or relevant permission changes.

Keep full historical verification in `RestoreValidation` and `RestoreActivation` so safety-copy
and staged-restore checks still cover the complete history.
