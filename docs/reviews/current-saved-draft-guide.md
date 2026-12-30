# Review the current saved-draft guide

**Problem:** The old guide tells a cashier to open a removed editor menu,
enter a quantity in the product picker, and return to a Carts screen. These
steps no longer match the app.

**Change:** [The updated guide](../quoted-carts.md#pause-and-reopen-a-sale)
explains one-tap item addition, automatic save on Back, whole-line removal,
confirmed deletion from the Drafts list, and the difference between local
persistence and a confirmed sale. It links the current daily labels and
primary checkout model. Odoo's [19.0 order workflow](https://www.odoo.com/documentation/19.0/applications/sales/point_of_sale/use.html)
is a useful comparison for resuming an ongoing order, not a claim that its
stock architecture is the same.

**Try it:** In a disposable sample shop, start a new sale, tap Add items,
select a part and increase the quantity. Back should save the draft. Reopen
it, remove a line, then delete the draft from the list after confirmation.
Stock should remain unchanged. Open an empty new draft and go Back; it
should not leave a saved draft.

**Checks:** Verified UI labels, current route and picker callbacks, draft
save and deletion regression tests, and relative links against develop.
Documentation only; no APK build, device test or hosted deployment ran.
