# Coordinate sync in data repository and WorkManager

Move shop lifecycle (`ShopReplaced` reopening), connectivity observation, checkout mode routing,
and sync orchestration out of `ShopViewModel` into a Hilt-injected repository and sync coordinator.
Keep `ShopViewModel` as a thin `@HiltViewModel` UI state holder, use the existing
`HiltWorkerFactory` configuration on `ShopApplication`, and replace manual application overrides
with Hilt test bindings.

Follow [ADR 0012](0012-primary-checkout-authority.md). Connectivity and verified access
select the allowed route; pending access verification is not offline. Only an active
primary installation with a verified local grant may commit offline. Secondary online
requests keep the same ID until the primary produces a verified terminal outcome.

OutboxSyncWorker and the foreground coordinator share the drain mutex. WorkManager
uses connected-network work and periodic recovery; request wake signals trigger
bounded catch-up. Primary stock/receipt/sequence and pending publication commit in
one Room transaction. Restore, logout, membership or authority epoch change fences
work. Do not adopt another actor's request. Transient transport failures keep the
original operation pending; authorization and uncertain outcomes do not become a
new local sale. Doze and force-stop may delay background work.

The foreground app and worker share one Room instance for the active storage generation. Before
activating a restore, pause new submissions and give any submitted Firestore write a bounded time
to settle. If its outcome remains unresolved, defer activation and allow the Admin to retry.
After activation, reopen Room and restart observations for the new storage generation, even when
the dataset ID matches.

Use OkHttp and Retrofit for `GoogleDriveTransport` and `UpdateHttp`. Keep the Cloud Firestore SDK
for shop metadata sync and signed primary checkout under [ADR 0012](0012-primary-checkout-authority.md) and
[ADR 0007](0007-sync-shop-records-through-room.md). Drive permits only HTTPS requests to
`www.googleapis.com` with redirects disabled, leaving HTTP 308 available to the resumable-upload
protocol. The updater permits a bounded number of HTTPS redirects to explicitly allowed GitHub
release asset hosts. Use normal certificate validation, retain `org.json` parsing, and preserve
`beforeRequest` abort checks, bounded streaming where used, and the updater's `fd.sync()`.

Keep active **Catalog** products, on-hand balances, unfinished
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
