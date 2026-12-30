# Pending checkout on the secondary phone

An online secondary request is not a completed cash sale. Checkout now
shows a clear waiting, sending, processing or receipt recovery state,
rather than navigating to a fake receipt. A durable request is read only
for its original cashier and cart, so reopening from the draft list brings
back the correct status. Returning to the list does not cancel a request.

Cancel is available only while the request is unsent or known pending.
Once claimed, it cannot be cancelled. A terminal rejection or cancellation
can return to the editable cash form; a verified already-sold terminal does
not display another cashier's receipt. The normal receipt navigation and
optional immediate sharing run only on a genuinely confirmed sale. Async
receipt recovery does not send WhatsApp automatically.

The shared runtime remains inactive until remaining setup, stock and
device recovery work is complete. No hosted deployment or merge.

## Verification

- 63 Android API37 tests passed, including real isolated Firebase callable
  processing, original cashier access, queue retry, and the new pending UI.
- 159 JVM tests, 222 pinned Functions tests, debug/test APK build, lint,
  exact packaged Room v1 schema and portable backup contract verified.
- Four additional legacy `CheckoutWorkflowTest` cases were run with fresh
  synthetic data and proper DebugFirebaseInitializer emulator ports. One
  passed; three failed with exactly the same assertions on the unchanged
  #343 parent: stock-reduction banner, Edit draft action, and large-text
  change amount. These are pre-existing, not introduced by this PR; update
  those workflows to the final primary-only UI during cutover verification.
