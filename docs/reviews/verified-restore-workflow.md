# Restore: keep the new shop usable after replacement

The restore journal safely selects a new Room generation before an old
handle is closed. During that short interval a background sync listener can
try to read the old generation and receive the expected `ShopReplaced`
exception. Previously that exception could end the **whole foreground sync
observer**, rather than just the old generation. The observer now retires
that generation and remains subscribed to the new verified one. No write,
checkout, stock, recovery or verification rule is relaxed. Drive status also
avoids reading a retired handle in its completion cleanup, always clearing
the busy flag.

The restore-point row uses the shared list row's separate click-action
label, preserving its date, revision and product/sale/draft/photo counts
as readable text. Accessibility no longer places the action label on an
unrelated outer container. The current app's real setup gate requires
verified Auth, matching shop and generation; the old workflow test used a
fake logged-in user. Its fixture now signs into the local Firebase emulator
and verifies the actual shop. After a replacement it waits for the
new generation and verified access before issuing the next write or
checking the recovery UI. Selection is exercised through the row's
announced accessibility action and the exact selected point is asserted.
The test waits for the configured Drive target before checking whether
Find restore points is enabled, instead of racing the periodic status read.

## How to review

- In an isolated local app, validate and cancel a restore choice, then
  explicitly confirm it; inspect the recovery copy and reopen it.
- Simulate a lost journal commit response. The new generation must reopen
  and A) show the expected stock snapshot B) allow the next authorized
  local write after setup re-verifies.
- Preview without replacement; select an exact point, validate it, recreate the Activity, and remove the remote manifest. The stale validation must
  disappear. Test light/dark and 100%/200% font sizes.
- The restore row's accessibility action label must not replace the
  visible timestamp/counts. The UI regression uses the semantic click;
  physical touch and hosted recovery remain separate rollout checks.

Earlier actual runs reproduced the stale-generation exception and
three workflow failures. With the observer guard and verified fixture,
lost-response recovery passed; then all four workflow cases passed after
synchronizing the real UI's status and selection. Final exact local Firebase Android workflow: 4/4 passed (89.418s).
The restore activation/local backup/validation suite passed 23/23
(31.158s); the final row-label refinement did not affect storage. All
165 JVM tests passed; APK and test APK compiled. Lint result is recorded
in the PR. The previous inconsistent
pointer-injection test is not presented as a verified physical gesture.
No real Firebase, Drive data, database reset, or production release.
