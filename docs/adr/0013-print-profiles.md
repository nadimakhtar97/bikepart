# Separate printer capabilities from product label layouts

**Status — Accepted; initial fixed profiles implemented.** The
[specification](../print-profiles.md) and [screen flow](../reviews/print-profiles.md)
were implemented in PRs #465–#468. Physical acceptance on the intended phone
and TE244 is still pending. Future profile combinations require separate review.

## Context

The renderer and TSPL writer both compute dots from millimetres. A new size
can fit in a preview yet overflow a print head or break row packing.
A roll can move between printers. A printer can serve several rolls.
Neither change should affect a stocked product’s identity.

## Decision

Ship a small, reviewed list of immutable Printer Profiles and Label Profiles.
Resolve the pair once against adapter capabilities into checked geometry and
settings. Render once, quantize once and use the same bits for review and
output. Keep screen density and font scaling out of the physical raster.
Test against today's encoded bits because today's preview bitmap is thresholded
during encoding. A mismatch stops rollout.

Keep model recognition and permission handling at the connection boundary,
print language at the encoder and single-flight recovery at the
[print coordinator](../../app/src/main/java/com/nadim/bikepart/printing/LabelPrinter.kt).
Start with the existing Android USB host and TSPL path. Use MSB-first rows,
white bits set, overwrite mode and one PRINT 1,1 per stream. Product strings
enter artwork only. No plugin loader, transport framework, new permission
or SDK until a second real device justifies it.

## Ownership and evolution

| State | Persistence and lifecycle |
| --- | --- |
| Profile definitions and compatibility | Bundled and available offline. Separate stable IDs from display names. Increment definition revision for geometry, capability or layout changes. Record which revisions passed together. |
| Printer choice and future tuning | Atomic device-local, no-backup preference per installation and workspace. Keep a separate preference format version. No shop revision or sync. Never persist a USB grant, port address as identity, or a claim that a roll is still calibrated. |
| Roll and copies | Preserve the explicit [Shop save](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt) and [Room state](../../app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt). Changed values advance revision once. Same values, previews and sends leave it alone. Keep existing portable backup and [restore validation](../../app/src/main/java/com/nadim/bikepart/shop/RestoreValidation.kt). No new live shop sync. |
| Output inspection | One atomic no-backup journal across profiles on this installation. Preserve existing pending descriptions. New descriptions may include safe profile names, revisions and requested copies. Never persist raster, commands or automatic retry instructions. |

Map existing Package and SharedBin enum values to the initial immutable
definitions. Keep only the current single saved media/count pair. No new Room
columns for phase one. Before adding a third persistable size or adjustable
template, design explicit ID/revision storage, legacy mapping, archive
round-trip and old-reader behavior. Never store a new ID in an old enum field.

On a clean install suggest TE244 and Package × 1. Restored media/count can
seed a draft only. On restore or workspace replacement invalidate live review
and hardware selection, require local setup again and retain pending inspection.
Distinguish missing first-run settings from corrupt or newer formats.
Read known versions explicitly, write atomically, retain the previous selection
on failure. A changed or unsupported revision requires reselection, a new
sample and confirmation. Block output on downgrade with unknown data.
Do not silently reinterpret defaults, clear a journal or erase shop data.

No shared printer binding, automatic replication or remote fallback. A future
shop-wide label policy needs an explicit permission, conflict, offline,
backup and wire contract. Local capability checks would still take precedence.
Preserve [Room-first reads](0007-sync-shop-records-through-room.md) and
[primary checkout authority](0012-primary-checkout-authority.md).

Follow the [schema policy](../../app/schemas/README.md). While pre-release,
keep Room v1, regenerate only 1.json for a schema change, add no migrations
or historical exports and explicitly reset only disposable test installations.
After first Production publication freeze v1 and require a new version and
tested registered migrations for schema changes. No destructive fallback.
Archive and Firestore versions evolve independently.

## Alternatives and costs

- One preset per printer and roll simplifies selection but duplicates layouts
  and calibration rules. Separate definitions cost a compatibility matrix.
- Free-form DPI, sizes and raw TSPL increase flexibility but cannot establish
  safe bounds or physical readability. Reviewed choices delay new media.
- Syncing all defaults simplifies onboarding but could target the wrong
  printer. Local setup costs one check per phone and cannot coordinate
  duplicate jobs across phones.
- A universal print service could broaden discovery but introduces scaling,
  permission and queue behavior outside the current inspection contract.
  Reconsider only with evidence of exact raster output and bounded cancellation.
