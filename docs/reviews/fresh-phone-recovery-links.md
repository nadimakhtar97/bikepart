# Fresh-phone recovery links

**Before:** The fresh-phone setup guide sent readers to two pages in the wrong folder. Someone trying to recover from a failed setup could hit a dead end.

**After:** Both links to restore preview open the backup-validation steps. The active phone replacement link opens the separate instructions for designating a backup phone. Nothing changes in the app or on the shop's phones.

**How to check:** Open [the setup guide](../sync/fresh-phone-setup.md) on this branch and follow both recovery links. You do not need to sign in, restore a backup, or use real shop data. All three link occurrences were checked against files on the base commit. No app or device tests were run for this Markdown-only change.

[Android's offline-first guidance](https://developer.android.com/topic/architecture/data-layer/offline-first) explains the role of local data and later sync. BikePart's verified Drive backup and phone replacement are separate recovery steps, not substitutes for live sync.
