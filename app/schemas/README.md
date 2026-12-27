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

For future schema changes after the baseline, increment Room's version and
export the new schema. Add explicit tested migrations, retain supported schemas
and document portable backup compatibility. Test stock, carts, receipts,
history, photos, backup/restore and authorization using isolated synthetic data.
