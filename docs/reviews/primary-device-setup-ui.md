# Set up the checkout phone without assigning quantities

The selected shop counter phone is the only offline checkout authority.
An owner can register their own phone under their normal account. A verified
phone code is shown only after server enrollment or verified selection.
The Admin can select that code; the owner then explicitly activates their
selected phone after the server and Room verify its starting state.

Open **More → Sync Status → Primary checkout phone**. A secondary phone
can register, copy its code and refresh status. Only Admin sees the initial
selection controls. A selected but not activated phone cannot sell. Offline
setup changes are unavailable, but a locally verified primary grant remains
visible. No SKU allocation UI appears in the new mode. Replacing an existing
primary is intentionally not offered here; safe recovery is a separate phase.

The runtime stays inactive until final cutover and all safety tests pass.

Verified 64 real API37 Android tests, including the new Sync Status role
and activation controls and actual separate owner/Admin Firebase logins.
The selected owner recovered a lost activation response without inventing
a second authority. 159 JVM and 222 pinned Functions tests passed; debug
and test APK builds, lint and Room v1 policy passed. No hosted activation.
