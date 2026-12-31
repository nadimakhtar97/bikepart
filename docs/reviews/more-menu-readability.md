# Read the full More menu guidance

## Problem and fix

More is where a cashier finds sales history, reports, inactive products and
phone recovery. On a narrow screen the two-line limit cut off the sentence
explaining that only an administrator can restore a deleted product, even at
normal text size. Larger fonts can also hide the descriptions that distinguish
Sync status from Shop backups.

The existing Material 3 list rows now grow to fit both the title and its
supporting message. The menu keeps its current icons, groups, order, visibility
by role, click actions and navigation. Longer descriptions require more
vertical scrolling. No access or restore operation is changed.

Android's [200% font guidance](https://developer.android.com/about/versions/14/features#non-linear-font-scaling)
and [mobile accessibility guide](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility)
recommend testing the user's larger text settings rather than shrinking text.

## Try it

Open More with an authorized Admin in the synthetic demo. At large text,
scroll to Inactive products: the entire restore warning should be visible.
Sync status should still explain that normal sync is automatic, while Shop
backups describes Drive, local copies and recovery. Tap each row and verify
the same destination opens. An ordinary Staff member must still not get
Admin-only backup or category tools.

[Actual API 37 emulator screenshot](more-menu-readability/more-menu-dark-large.png):
the production More component at 320dp width, Dark and 200% font in a synthetic
test viewport, scrolled to the Shop section.

## Verification

- Regression failed against unchanged develop on the inactive-product warning
  at 320dp and normal text. It passed after the fix for eight labels at 100%
  and 200%, in Light and Dark.
- Existing role visibility and three navigation callbacks checked in the
  same test. Three existing primary setup/recovery UI tests passed.
- Debug and Android test APK builds, 165 JVM tests, Android lint.
- No actual restore, primary replacement, physical phone, or hosted
  Firebase test was performed.
