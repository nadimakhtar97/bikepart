# Review: automatic setup vs. Drive restore

**Before:** The restore guide named a separate “Set up this phone” step, even though setup now starts by itself on an eligible phone after shop access is verified.

**After:** The guide says when setup starts, where to find retry steps, and when to use Restore preview instead. An unfinished cart can be present in a selected backup, but does not come across from live setup. Previewing a backup does not replace the current shop.

**How to check:** Open the [restore guide](../restore-preview.md) and follow its link to the [fresh-phone setup guide](../sync/fresh-phone-setup.md). For example, imagine a sample shop with one product and one unfinished cart. Confirm that the guides distinguish downloading the live shop from reviewing a saved backup that contains the cart.

**Verification:** Checked the wording against the current setup guide and the automatic setup flow added in #204. This changes Markdown only. No emulator or real shop test was run.

[Android’s offline-first guide](https://developer.android.com/topic/architecture/data-layer/offline-first) explains how local and network data work together. BikePart’s separate Drive backup recovery path is specific to this app.
