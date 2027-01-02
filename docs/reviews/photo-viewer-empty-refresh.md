# Review the photo viewer refresh fix

## The problem

Open a product photo full-screen. If the catalog updates and removes all its
photos, the viewer disappears. Previously a later photo arriving for that same
product could reopen the full-screen viewer by itself. The old viewing request
was still remembered even though the gallery had become empty.

## What changed

The remembered viewing request now resets when the gallery becomes empty or
returns from empty. Photos arriving later stay on Product details until the
operator taps a photo. Normal viewing, swiping, closing and permission checks
are unchanged. No photos, inventory data or sync records are changed.

This follows Android's [Compose state guidance](https://developer.android.com/develop/ui/compose/state):
saved UI state can be reset by a changed input.

## How to review

On a disposable Debug sample shop, open a product photo and simulate the
catalog removing all of its photos. The viewer closes and the no-photo
placeholder appears. Supply a new photo for the same product. It must not
open the viewer until the operator taps it. The new instrumentation regression
test exercises those transitions through the real Product Details route.

The original implementation reproduced the unintended reopening on an API 37
Android emulator. The fix preserves the existing appearance and does not
change photo storage, authorization or network protocols.

## Verification

On the disposable API 37 emulator, the new test failed on unchanged develop
because the photo pager appeared after the new image arrived. After the fix,
all four Product Details presentation tests passed, including the new
regression, gallery navigation, compact/large-text variants, permissions and
history routes. Debug and instrumentation APKs built; 199 JVM tests passed;
lint reported 0 errors (316 warnings, 1 hint). No physical phone, live Firebase
or production verification was performed.
