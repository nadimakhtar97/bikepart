# Approval Hub: approved notification and request screens

Nadim approved the visual mockup on 31 December. These reusable Compose
screens implement the Inbox / Review request / My request layout in the
existing BikePart Material 3 Expressive theme. The inbox supports **To review**
and **My requests**, Pending and History, dated request cards, refresh, and
bounded pagination. An authorized reviewer can review the request details and
choose Approve or Reject (optional reason). A requester can see the result
and, for a selected primary device, the separate activation step.

Pending is amber, approved is green, and irreversible action/error is
distinguishable by text and icons as well as color. Shared status colors
retain strong contrast in light and dark themes (at least 6.4:1 for the four
tested foreground/container pairs). The normal-font review buttons are fixed
at the bottom like the mockup; narrow/large-font layouts put readable,
stacked actions in the scroll area. Existing primary-action blue and shared
spacing, buttons, route top bar and icon resources remain unchanged.

**Approval is not a stock grant.** The reusable presentation receives
explicit already-authorized action flags from its future route owner. A
blocked approved request cannot show activation, and reviewing never
automatically submits a decision. Errors hide the list; the future route owner must clear records at account or scope changes. The mockup's second approval type is not
introduced in this PR: only primary-phone selection currently exists.
This is presentation implementation with synthetic data, not yet a
navigable connected feature. The next PR wires current verified membership,
request revisions and the guarded local callable, the shared navigation
and predictive Back, and separate activation. Notifications/registration
are also still pending. No hosted activation or permission change.

## Actual emulator screenshots

- [Inbox (light)](approval-hub-center-ui/inbox-light.png)
- [Admin review (light)](approval-hub-center-ui/review-light.png)
- [Owner result (light)](approval-hub-center-ui/result-light.png)
- [Owner result (dark, 320dp, 200% font)](approval-hub-center-ui/result-dark-large-text.png)

The screenshots are renders of the actual Compose implementation on API 37,
with synthetic request data. They are not generated mockups. The one card
currently reflects the only supported primary-device policy.

## Verification

The new instrumentation tests first failed to compile because the screens
did not exist. Then all four passed: tab/filter/card interactions, explicit
reject reason and busy action, approved result, and blocked-result/activation
at 320dp/200% font in dark mode. Android app and test APKs compile. All 165 JVM tests, app/test APK builds and Android lint pass. The pinned lint analyzer initially crashed on a resource annotation on the display-model constructor; removing that annotation resolved the crash without disabling checks. The normal navigation
and real Firebase approval flow are intentionally not yet connected to
these screens; earlier #430 tested the signed client without UI. No physical
phone or hosted FCM is claimed.
