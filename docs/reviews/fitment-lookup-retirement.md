# Safer Fitment and locations management

## Why this helps

Previously, touching the whole row could immediately retire an active make,
model or location. A model could still be labelled active even after its make
was retired. Searching could leave blank sections, and a shop with no active
makes had a disabled Add model button without an adjacent action.

## What changed

The approved visual design keeps the three sections and their existing actions.
Active names come first; retired or unavailable names are grouped below and
collapsed until opened or matched by search. Each active or individually
unretired entry has a named **Retire** button. A Material confirmation names
the item and explains the effect; Cancel does not write anything. If the item
is retired by a different update while the dialog is open, the stale dialog
closes without another write.

A model under a retired make is visibly unavailable but is not silently retired.
A person can still explicitly retire that individual model. Existing product
links, stock counts, permissions, and the database/sync/retirement contracts
are unchanged. No schema or Firestore changes were made.

Search shows a clear no-match message and a Clear search action. Add actions
stay available, and the Models section offers an adjacent Add make button
when no make is active. A rejected save keeps the typed name and query; a
successful save clears the search so the new entry is easy to find.

## Try it

1. Open More → Fitment and locations in the local Admin demo or a disposable
   authorized test workspace. Create sample makes, models and locations.
2. Tap **Retire** next to Honda. Cancel and confirm separately on sample data.
   Retired names stay readable on already-linked products; they cannot be
   newly assigned. The existing stock is not deleted.
3. Search for a missing name, clear it, and search for a retired make. Expand
   the unavailable model group. With no active makes, use its Add make
   shortcut, then create a model after saving the make.
4. Try a retired name again. The error remains visible and the input stays in
   the dialog, so it can be corrected.

The shared list, search and heading components preserve the BikePart theme;
the confirmation follows Android's [Material AlertDialog guidance](https://developer.android.com/develop/ui/compose/components/dialog)
and [accessibility touch target guidance](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility).
Actual native components use the existing theme, spacing and labels rather
than drawing the mockup as a new custom component.

## Verification

- RED: the new tests failed on the old UI for the missing Retire action,
  retired-only state and search label.
- GREEN on disposable API 37: eight tests passed (six focused Compose tests
  and two existing real Room retirement/rollback tests). This covers Cancel/
  confirm, unavailable models, no results, rejected save and retry, obsolete
  confirmation, 320dp/200% text and dark theme, and preserving existing stock
  and product associations.
- 199 JVM tests passed; Debug APK and Android test APK built. Lint completed with zero errors (316 warnings, one hint).
- Repeated the dark confirmation on the actual 320dp emulator at the system 200% font setting: 1/1 passed. The shared top bar truncates its long title at that size, but the full confirmation text and both actions remain reachable.
- [Actual light UI states](fitment-lookup-retirement/actual-states.png) and [dark, 320dp / 200% text](fitment-lookup-retirement/dark-320dp-200-percent.png), captured on the API 37 emulator from the implemented route using synthetic data. Compared with the approved mockup: the same four states and actions are present; native theme surfaces and the outlined Add make shortcut use the shared BikePart components rather than custom styling.
- Full physical-device TalkBack and connected Staging acceptance remain
  untested. No physical shop, production, Firebase deployment or data resets.

See [the UI guide](../ui-guidelines.md#lookup-management-and-retirement) and
[the focused UI tests](../../app/src/androidTest/java/com/nadim/bikepart/FindingLookupSettingsTest.kt).
