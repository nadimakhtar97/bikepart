# Shop navigation motion and continuity review

This is the original motion review. The later [app-wide predictive Back change](app-wide-predictive-back.md) extends gesture previews to nested workflows that retain immediate ordinary push/pop transitions.

## What was found

- `ShopNavigationDisplay` previously selected `EnterTransition.None` and `ExitTransition.None` for all forward, pop, and predictive navigation. The theme was already Expressive, but destination motion was not using its motion scheme.
- `ShopApp` has one shared selected product/cart/form context. Simply animating two live screens can duplicate or change route effects (especially camera, checkout and form callbacks). A previous-screen screenshot or stale secure UI is not a safe workaround.
- The primary Stock tab used the explicit `openStock(null)` shortcut on every tap, including when already selected, clearing search/filter and starting a new list session. Programmatic search/filter shortcuts are still allowed to reset intentionally.
- Source-confirmed access recheck path: `ShopViewModel.updateAccess` and `refreshPhoneSetup` set `phoneSetup` to null while proof is refreshed; `ShopApp` used an account setup route under the default system appearance, even when a previously ready same workspace had a different explicit theme. This can cause a visual interruption and theme flip. The new neutral checking surface is still a full security gate; it never composes old authorized content. This source audit is not proof of every physical flicker or cause of OS low-memory recreation.

## Approach

Use the existing Navigation 3 host and Material3 Expressive theme, not a new animation library or one wrapper per screen. The pinned Compose BOM resolves Material3 1.5.0; the pinned Navigation3 1.2.1 provides `transitionSpec`, `popTransitionSpec` and `predictivePopTransitionSpec`. `MotionScheme.fastSpatialSpec`/`fastEffectsSpec` are supported by the actual Material3 AAR. Newer named navigation-transition helpers are not present in the pinned artifact. The shared policy distinguishes hierarchy directional 12dp motion, quiet same-level tabs, and immediate sensitive workflow boundaries. A decorator outside the existing saveable-state decorator gates to exactly one active live route. The Debug Demo uses the same boundary, so lighter visual smoke checks exercise it, not a second bespoke transition.

The system's predictive event drives the current allowed surface; cancellation returns to the same route, commitment delegates to existing Back and honors busy state. Because selected entity state is not per-entry, the preview intentionally does not compose an arbitrary previous live route. Sensitive route pairs remain immediate; dialogs, keyboard, scanner/camera permission and external system flows retain their own behavior. No business write, permission rule, server access cadence, Room schema or sync protocol changes.

## Primary references

- [Android Navigation 3: animate destinations](https://developer.android.com/guide/navigation/navigation-3/animate-destinations)
- [Android Navigation 3 animation recipe](https://developer.android.com/guide/navigation/navigation-3/recipes/animations)
- [Compose Material3 MotionScheme](https://developer.android.com/reference/kotlin/androidx/compose/material3/MotionScheme)
- [Android mobile predictive Back design](https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back)

## How to review

1. Open Admin or Staff **Demo Shop** in a Debug build. Tap Home, Stock, Sales, and More. The tabs change quietly; open Product details and return using toolbar Back or system Back. Check that the search query survives, including tapping the selected Stock tab again.
2. Open ordinary nested screens and try Back, then repeat with system animation duration set to zero. The final destination and its input state should be identical. Sensitive workflows such as scanning, checkout, receipt and camera intentionally switch immediately rather than displaying an old live screen.
3. In a local verified synthetic test workspace only, put a product in a draft, use scanner quantity confirmation, and return. Repeated or delayed camera frames must not create another line or change stock; a completed sale must still save one receipt and decrement stock once.
4. During a same-workspace phone proof recheck, expect a neutral themed checking screen without shop actions. On successful verification, the original route/query returns. Actual access loss removes the protected screen instead of animating or delaying its removal.

## Verification

- Offline Gradle: 152 JVM tests (zero failures, errors or skips), Debug APK and Android test APK build, and `lintDebug` passed.
- API 37 local Android/Firebase emulator, normal animator scale: 9 focused tests passed (active route only, same-route state updates, saveable state restoration, synthetic predictive progress/cancel/commit, authorized same-workspace checking/revocation, scanner repeated/late frames after exit, older historical receipt Back after two checkouts, search and camera workspace recovery). Separate Demo Shop normal-scale search/detail/Back regression passed as well.
- API 37 with animator duration scale zero: 5 Demo Shop tests passed, including tab/search restoration and receipt Back. The old scanner test used an unverified fixture and stopped at initial phone setup; the new scanner regression uses a verified local synthetic fixture and exercised the target behavior successfully.
- APKSim Debug Demo smoke: Home → Stock → Product details → Stock settled screens rendered; not a frame-time or hardware verification.
- No real shop data, hosted Firebase, camera hardware or account changes. No claim that the intermittent physical flicker is fully fixed: validate the exact Staging build on a phone, including actual gesture cancellation, rapid navigation and frame timing. If the symptom recurs, capture a short synthetic screen recording and incident time; only a timestamp-matched process-exit record can support a restart diagnosis.
