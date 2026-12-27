# Shop schema — clean pre-release baseline

Room schema **1** contains the full former v28 layout (39 entities, including
daily draft numbers and their unique origin/day/ordinal index). The previous
pre-release schemas and migration chain are retired. Room's identity hash and
all business, checkout, receipt, stock and sync entities and indexes are retained.

This is a **fresh-install baseline**, not an upgrade or downgrade migration.
Existing app installations with any former database must be retired/reset
explicitly before installing this build. Room intentionally has no destructive
fallback. Never install this version over an unreleased v28 database and never
silently erase a user database.

Portable backups use **export format 2**, independently of Room. Format 1
archives (including the former schema 1 archives) are not restorable. New
captures verify the current trusted Room schema identity and retain all portable
relations, labels and receipt history; device authority is never portable.

Backend live sync remains protocol 2. This change neither enables unfinished
cart delivery nor changes any Firestore paths, authorization or stock/receipt
operations. Resetting Firebase and Drive test data is a separate, explicitly
authorized operator action, never an application migration.

## Lifecycle policy

Until the first actual published Production release from main, keep Room at
version 1. Edit the current entities and regenerate only 1.json, keeping no
migrations or earlier exports. Explicitly reset data/reinstall **test** clients
after a changed schema. Never let Room silently delete data. Backup format and
Firestore wire protocol are independently versioned.

The committed [policy file](room-policy.json) and CI validator enforce this
lifecycle. After first public Production release, follow the dedicated reviewed
[freeze procedure](../../docs/releases.md#freeze-room-v1-after-the-first-production-release).
Once released, preserve every exported historical schema exactly. Increment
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
