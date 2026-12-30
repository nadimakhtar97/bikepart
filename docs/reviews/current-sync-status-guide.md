# Understand Sync status after the primary checkout cutover

Before: two links to the old day-to-day guide were broken, the UI guidelines
called Sync status informational only even though the current screen includes
role-gated setup, recovery and cancellation, and the correction guide still
suggested an inline history section. A historical allocation review could also
be mistaken for current instructions.

After: the main sync guide describes connection versus individual edit results,
waiting/processing/confirmed/review/cancelled requests, Admin versus eligible
member controls, primary selection and activation as distinct steps, and the
existing lost-phone safety boundary. The correction guide points to **Correct
stock**, its dedicated overflow history screen, and the original request rather
than a second correction. Historical review notes are clearly marked.

To review, open the [day-to-day guide](../sync/live-sync-explainer.md#using-sync-status-day-to-day)
and [correction guide](../stock-corrections-validation.md). Compare the ten-piece
test example with the actual dashboard labels on a disposable, already approved
local test shop. Do not activate hosted Staging or use real inventory to verify
a document.

Source review: `SyncStatusRoute`, `PrimaryDeviceControls`, `PrimaryLostRecoveryControls`,
`PrimaryRequestsCard`, `PrimaryRequestDashboard`, `Screen`, `ProductDetails`,
and their current Android string resources on develop `122761d`. Existing
Android offline-first guidance is used for the principle of an asynchronous
queue; BikePart's one-primary rule is separate. Verified 36 local links and 35 exact Android labels, not
an app/emulator run. No Kotlin, permissions, database, hosted activation,
checkout or recovery behavior changed.
