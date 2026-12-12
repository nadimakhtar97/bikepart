# Review the clearer Sync status messages

Sync status now explains that BikePart saves on this phone first. When product
edits cannot be sent yet, the count tells you they are saved locally and waiting
for setup. The screen no longer assumes the shop's live sync is off just because
this phone has not confirmed it. Sync behavior, stock and sales are unchanged.

In a sample shop on a test device, open **More → Sync status** with a local
product edit waiting for setup. Check the inactive status and the singular or
plural count. Confirm the stock and offline-sale counters are still separate.
Use the test fixture, not the live shop, to produce a held edit.

The [Android offline-first guide](https://developer.android.com/topic/architecture/data-layer/offline-first)
distinguishes a local save from a queued network write. BikePart's
[sync explanation](../sync/live-sync-explainer.md) covers its shop setup.
Checked string mappings, plural placeholders, links and whitespace, and added
assertions to the existing accessibility test. The device test was not run here.
