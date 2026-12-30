# Keep offline checkout setup out of the way

> **Retired architecture (historical PR record only).** The allocation UI and
> actions described below no longer exist. Use the
> [current primary checkout guide](../sync/primary-checkout.md) and
> [Sync status guide](../sync/live-sync-explainer.md#using-sync-status-day-to-day).
> Do not follow the old steps.

**Sync status** is mostly for checking progress and spotting problems. It used
to show the phone code and every allocation field right away. It now keeps
the current phone status, retirement action and conflict review visible.
Open **Edit offline checkout allocation** for the full form. **Hide allocation
settings** closes it without saving. The existing fields and confirmation
steps have not changed.

On sample data, open **More → Sync status** and confirm the allocation fields
are hidden. Open the form, confirm **Copy phone code**, **Assign this phone**,
and the save action are available, then hide it without saving. Repeat at
200% text in light and dark themes. Do not allocate live stock to test this.

Added open/close checks to the existing large-text and theme test. Verified
the strings and kept the allocation logic intact in source. PR checks will
build the app; no phone, emulator, or TalkBack test ran for this change.
The disclosure uses BikePart's existing Material 3 secondary button, following
[Android's button guidance](https://developer.android.com/develop/ui/compose/components/button).
