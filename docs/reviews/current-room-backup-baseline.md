# Review the current Room and backup baseline

**Problem:** Setup and the schema README still refer to old backup formats and
former schema layouts; the automatic backup guide mentions Room 14. A tester
may assume that a ZIP with the right version number is automatically restorable.

**Change:** The [schema baseline](../../app/schemas/README.md), [build setup](../../SETUP.md)
and [automatic backup guide](../automatic-backup.md) now distinguish Room 1,
archive format 3, the exact schema identity, and the separate primary phone
authority. They retain the approved pre-release reset policy and the requirement
for explicit migrations after Production release. The reviewed schema contains
49 entities; the README links to the actual JSON instead of hardcoding that count.
Android's [Room migration guide](https://developer.android.com/training/data-storage/room/migrating-db-versions)
explains why schema exports and tested migrations matter once released.

**Try it:** On a disposable test installation, capture a new backup with the
current build. An older ZIP with an incompatible format or schema identity
should be rejected before replacing the shop. The new phone needs separate
primary authority activation even after a validated restore. Do not reset a
live phone to test this guide.

**Checks:** Current exported JSON, Kotlin format/version guards, restore
validation, Room policy tests, links and whitespace checked. Docs-only change;
no database, hosted data, Android build or device restore changed or tested.
