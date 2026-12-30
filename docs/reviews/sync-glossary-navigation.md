# Review: find and understand BikePart sync terms

**Before:** Several links at the top of the sync guide went nowhere, and the
conflict examples appeared as rows in the glossary.

**After:** The links land on the right sections, the conflict examples have their
own table, and a shop-notebook example separates dataset ID, epoch and revision.

**How to try it:** Open the [sync guide](../sync/live-sync-explainer.md#contents).
For the current strict primary model, follow **Glossary** and **Using Sync status
day to day**. The former example described the pre-cutover sync guide.

The [Android offline-first guide](https://developer.android.com/topic/architecture/data-layer/offline-first#model-data)
explains the local-data pattern. The diary terms describe BikePart's own sync
contract, not a requirement of Android or Firebase.

**Verification:** Checked the guide's section links, new relative links and
terminology against the checked-in contract. Documentation only; no app,
emulator or hosted test ran.
