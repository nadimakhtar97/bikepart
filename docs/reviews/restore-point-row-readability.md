# Make backup choices easier to read

In **More → Shop backups → Restore preview**, each backup used to show its date
twice. The stock and sales summary could also cut off when text was large,
making it harder to choose the right backup.

Each row now shows the date once, with the revision and a summary that can wrap
onto additional lines. The summary still includes products, sales, unfinished
carts, and photos. The TalkBack action says what tapping does: select this restore
point. Tapping a row still only selects it; it does not replace the shop.

## Try it with sample data

On a test phone, find a sample restore point. Set Android font size to 200% and
check the row in light and dark mode. Look for the date and all four counts.
With TalkBack on, focus the row and check the action hint, then select it. The
validation button should become available, and the shop should not change.
The device test uses a fake Drive transport; it does not need a real account.

## What was checked

The resource XML and patch whitespace were checked locally. The existing device
test now checks the row's click label, single date, and selected state in both
themes and at normal and 200% text. The device test and TalkBack check were not
run locally; the workspace has no Android SDK or emulator. The normal PR
workflow covers the debug build, lint, and JVM tests, not device tests.

Reference: [Android Compose accessibility defaults](https://developer.android.com/develop/ui/compose/accessibility/api-defaults).
