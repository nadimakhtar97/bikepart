# App-wide predictive Back

## Why

Android's edge swipe should give the user a preview of going back, not abruptly
jump to another screen. BikePart already used Navigation 3 for ordinary routes,
but scanner, product forms, draft, checkout, receipt and several settings
screens had no gesture animation. The app also had two separate Back owners
for the shop and Debug Demo.

## What changed

- All nested shop routes use the same system gesture owner and Material motion,
  including routes that still use immediate ordinary push/pop transitions.
- Slowly swipe from either edge: the active surface shrinks toward 90% and
  shifts slightly. Reverse or cancel: the existing screen and its fields stay
  where they were. Release to finish: the existing Back action runs once.
- If a stock operation is busy or access is no longer valid, Back cannot commit
  through that blocked route. A different route arriving during a swipe cancels
  the old gesture.
- Draft-list selection, fullscreen photo preview and sales/report date dialogs
  have their own local Back behavior. Back never applies dates, deletes a photo,
  confirms a sale, or bypasses a permission gate. Standard Material modals,
  system keyboard/camera and root app exit retain their platform handling.
- No stock, receipt, permissions, database or Firebase contract changed.

The app shares some product and draft selection state between routes. We do not
show a duplicate live previous screen or retain its protected pixels just for an
animation. The active surface previews over the themed background; the actual
previous route is rendered after commitment.

## How to try it

In a disposable Debug demo or verified synthetic local emulator shop, open
Stock > Product details, New product, Edit product, Draft > Checkout, and More >
Settings. Start a slow swipe at the left or right system edge and cancel it.
The current screen, search or form input must remain intact. Commit a new swipe
and check that one Back action occurs. Test keyboard dismissal, stock/draft
selection and date/photo dialogs separately. With animation duration disabled,
Back still works but has no animated preview.

The Android manifest already opts in to predictive Back. The shared guidelines
in [UI guidelines](../ui-guidelines.md#predictive-back) and [AGENTS.md](../../AGENTS.md)
now make the behavior mandatory for new routes. Android's
[predictive Back design](https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back)
and [Navigation 3 motion guidance](https://developer.android.com/guide/navigation/navigation-3/animate-destinations)
are the references.

## Verification

The new screen-motion regression test first failed on unchanged develop at
Scanner: its surface width stayed 411.43dp at 70% Back progress. The fixed
shared handler is tested with both gesture edges, cancellation, one commit,
state restoration, late/stale events, busy state and fullscreen dialog ownership.
The existing scanner regression also failed on the exact merged develop tree
when trying to scroll to the fixed Add items FAB. Only its test click helper
was changed to scroll when the control is not yet displayed.

Physical Samsung/CameraX performance and hardware-specific jank require a real
phone check; the local tests use synthetic data and a real API 37 Android
emulator, not production or APKSim.

Final verification on the exact branch:

- 165 JVM tests, zero failures; Debug APK, Android test APK and lint succeeded
  (zero lint errors).
- 22/22 API 37 Android tests passed, including progress/cancel across 32 nested
  route examples, both real system swipe edges in gesture-navigation mode,
  zero-duration motion, draft selection, full-screen dialog isolation, actual
  product gallery in both themes and at 200% text, and the three verified
  local-Firebase access/scanner tests. The scanner test now passes without
  changing scanner or stock behavior.
