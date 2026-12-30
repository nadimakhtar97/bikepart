# Read the complete reason in stock correction history

**Problem:** A correction can include an explanation across several lines. The
history row used a two-line text limit, so the explanation could disappear behind
an ellipsis. It was especially difficult to read on a small phone or with large
text. The saved reason itself was not lost.

**Change:** Enable the existing shared Material 3 row's wrapping option for
correction history only. The row grows to fit the full reason. No change to stock,
receipt, permission, sync, navigation or saved data behavior.

**Try it:** On a disposable sample shop, record two damaged brake pads out of ten
with a long reason. Open the part's three-dot menu and tap **Stock correction
history**. Scroll to read the entire reason, `10 → 8 pieces`, and `Removed 2
pieces`. Try 200% text and Dark appearance. This follows the official
[Android font scaling guidance](https://developer.android.com/about/versions/14/features#non-linear-font-scaling).

[Actual Android emulator correction row at 320dp and 200% text](stock-correction-reason/actual-dark-200-percent.png).

**Verification:** The new native regression failed on unchanged develop because
the reason visually overflowed at 320dp and regular text. After the one-line
change it passed for Light/Dark at 100% and 200% Compose font scale. Debug and test
APK build, lint, and 165 JVM tests passed. With isolated local Auth/Firestore,
8 of 10 Android tests passed, including the new regression, all four correction
and two history tests, and the staff overflow workflow. Two old
`ProductDetailOverflowWorkflowTest` assertions failed at lines 57 and 98 both on
this change and on the exact unchanged develop tree: the first expects the menu
to be absent on an archived product and the second expects inline correction
history which has moved to the overflow menu. These are separate obsolete
expectations, not failures of correction reason wrapping. The first attempt
without local Auth also failed three account-based fixtures; the local emulator
rerun resolved that setup problem. No hosted Firebase or physical device tested.
