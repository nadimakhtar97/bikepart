# Read the full update reminder before deciding

## Problem

On small phones with large system text, the **Update available** reminder
could cut off its release summary. The title and action buttons were visible,
but the last part of the message could not be reached by scrolling. Users
should be able to read the available information before choosing Update or
Later.

The new test uses a synthetic release summary of at most 320 characters,
within the existing discovery parser's limit. The actual compact API37
emulator at 200% system font reproduced the clipped text.

## Change

Use Compose's standard vertical scrolling in the existing Material 3
AlertDialog text area. The version, size and summary scroll; the dialog
title and Update/Later actions stay in their original slots. Short summaries
still fit without needing to scroll. No release discovery, summary parser,
download, signature, reminder timing, Back behavior or installation rules
change.

Actual synthetic screenshots from the same compact 320 × 540dp emulator
at Android system font 200%:

- [Before: clipped release summary](update-summary-scroll/before-light-large.png)
- [After: beginning of the summary](update-summary-scroll/after-light-large-start.png)
- [After: scroll to final sentence, with both actions still visible](update-summary-scroll/after-dark-large-end.png)

The last screenshot uses dark appearance; the test checks both appearances.

## Try it

On a disposable test build, show an available update with a longer summary.
At large system text, scroll the reminder to the last sentence; both **Later**
and **Update** must remain reachable. At ordinary text size, verify the
shorter content still reads normally. Choose Later to dismiss, then reopen
and choose Update only in a synthetic test with a stubbed updater.

[Material 3 dialog accessibility](https://m3.material.io/components/dialogs/accessibility)
calls for access to overflow content, and Android's
[scroll modifier guidance](https://developer.android.com/develop/ui/compose/touch-input/scroll/scroll-modifiers)
describes standard scrolling when content exceeds its bounds. The existing
two-button Material dialog remains appropriate.

## Verification

- RED: exact new test on unchanged develop failed at real 200% Android
  system font on the compact emulator: release summary truncated.
- GREEN: the same test passed at real 100% and 200% system font, in both
  light and dark appearances, checking the full text layout, scroll to the
  end when needed, visible actions, and exactly one callback per decision.
- The existing UpdateProgressAccessibilityTest passed at both settings.
  Total: four passing focused Android test executions. Debug APK, test
  APK, 165 JVM tests, lint and diff checks passed.
- Additional existing activity test
  `UpdateWorkflowTest.reminderWaitsForStockFilterAndPreservesItsInput`
  timed out waiting for Stock at line 191 **before a reminder opens**,
  both on the final build and on a separately built unchanged develop APK.
  It is not a newly introduced failure; that workflow remains unverified
  and the legacy test was not changed.
- No real update downloads/installs, physical device testing or hosted
  deployment performed.
