# Shop schema — clean pre-release baseline

Room schema **1** is the current pre-release baseline, not the old v28
layout. It includes the current primary checkout ledger and device authority,
managed photos, customer contacts, stock, receipts and daily draft numbers.
The previous schema versions, migration chain and manual offline stock
allocation tables are retired. The checked-in
[1.json](com.nadim.bikepart.shop.ShopDatabase/1.json) is the source of truth
for the exact layout and identity hash (a fingerprint of the schema).

This is a **fresh-install baseline**, not an upgrade or downgrade migration.
An older test installation can have Room version 1 but a different identity
hash. Before installing a build with a changed schema, explicitly retire/reset
or reinstall **disposable test clients**. Do not install over an incompatible
old database, and never silently erase a user database. Room intentionally has
no destructive fallback.

Portable backups use **export format 3**, independently of Room. Format 1 and 2
archives are unsupported. Even an older format 3 archive is not necessarily
compatible: restore checks both Room version 1 and the current bundled schema
identity, plus the archive's data and dependencies. Create a fresh capture on
the build being tested. See [local backup](../../docs/local-backup.md) and
[safe restore](../../docs/safe-restore.md). Device authority is never portable;
restoring a backup does not make that phone the primary checkout device. Follow
[primary replacement and loss recovery](../../docs/sync/primary-checkout.md#phone-replacement-and-loss)
separately.

Firestore wire protocol has its own version; changing the Room layout does not
automatically change that version. Resetting Firebase and Drive test data is a
separate, explicitly authorized operator action, never an application migration.

## Lifecycle policy

Until the first actual published Production release from main, keep Room at
version 1. Edit the current entities and regenerate only 1.json, keeping no
migrations or earlier exports. Explicitly reset data/reinstall **test** clients
after a changed schema. Never let Room silently delete data. Backup format and
Firestore wire protocol are independently versioned.

The committed [policy file](room-policy.json) and CI validator enforce this
lifecycle. After first public Production release, follow the dedicated reviewed
[freeze procedure](../../docs/releases.md#freeze-room-v1-after-the-first-production-release).
Once released, preserve every exported historical schema exactly, consistent
with the [Android Room migration guide](https://developer.android.com/training/data-storage/room/migrating-db-versions). Increment
Room's version and export its new JSON when the schema changes; introduce
explicit tested, named migrations in the form
`val MIGRATION_1_2 = object : Migration(1, 2) { ... }` and register each in the
Room builder with `.addMigrations(MIGRATION_1_2)`. Future upgrades must support
the full adjacent chain; add fixture tests and document portable backup
compatibility. Test stock, carts, receipts, history, photos, backup/restore and
authorization with isolated synthetic data.

Run `python3 -m unittest discover -s tools/ci -p test_room_schema.py -v` and
`python3 tools/ci/check_room_schema.py --base origin/develop` while preparing a
PR. CI repeats the guard after Room KSP to detect uncommitted generated exports.
