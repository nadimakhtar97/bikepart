# Fixed Add items action on the draft editor

Move only the existing Add items row into an extended Material 3 FAB (plus
icon and the existing label). In the normal CartRoute Scaffold bottom bar,
right-align it directly above the existing checkout footer. Scaffold reserves
the full measured footer height, so the scrollable line list/customer fields
can reach their last content without going under either button. Retain the
existing keyboard-open fallback in which the footer becomes scroll content;
include the FAB with that footer so a small display or large font keeps
editing space and never places an action under the IME.

Remove the duplicate inline Add row, keep the original permission-aware
picker callback, and retain the existing !busy && !draft.dirty gate. If the
Material component cannot take enabled directly, explicitly guard onClick
and expose disabled semantics/colors. No checkout/stock/database/scan change.
The quantity/overflow work is tracked independently by the other branch.

Regression: long cart in normal and 200% text mode has a single displayed
Add items action even before scrolling and after scrolling to the customer;
its bounds stay above Checkout. Existing draft callback called once, not
when busy/dirty; checkout and fields remain accessible. Test with actual
Compose and disposable Debug flow, distinguish APKSim visual smoke.

## Review evidence

[Staff Demo visual smoke](../../reviews/cart-add-items-fab/staff-demo.png)
shows the fixed extended FAB above Checkout after tapping one sample product.
APKSim 1.1.17205650, default 1080×2400 phone profile, isolated instance,
signed-out synthetic Staff Demo only. The same draft returned with one item /
one piece. This visual supports, but does not replace, API 37 instrumentation.
