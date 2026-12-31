# Approval Hub: normal primary replacement

Approved visual concept: normal primary replacement only, initiated by the newly enrolled Owner phone from Sync status; an Admin reviews the immutable current primary identity/epoch and proposed drain. The approval atomically opens the normal drain, without designating the proposed device, sealing the old device, transferring stock, activating the new device, or enabling lost-phone recovery. All existing separate retirement, reconciliation and activation checks remain mandatory.

The server and direct Admin drain share a transaction preflight; no effect failure may be swallowed after writes. Request/decision retries preserve the same immutable receipt. Stale authority, conflicting old-primary requests and scope mismatch fail closed. Android does not treat a drain approval as primary access; server refresh is required.

## Local verification

- Policy RED: missing normal replacement policy caused 2 expected failures; GREEN 16/16. Full Node 22 unit suite 290/290.
- Actual disposable Auth+Firestore transaction suite 36/36, including normal drain atomicity, idempotency, stale/competing request lock, and prior primary authority flows.
- Android Debug + test APK, 169 JVM tests, lint all passed. Existing selection/mixed typed decoder + replacement presentation API37 tests 7/7.
- Actual Android + local Firebase route Owner Sync status → enrolled phone → normal replacement request → Admin callable approval, 1/1; old authority installation and epoch remain unchanged, state draining, no activation.
- Existing full Owner initial selection route (request, Admin decision, separate activation) 1/1 upon rerun after clearing only the disposable debug emulator app. Initial run hit authority-denied after Auth/Firestore restart, before registration; fresh fixture verified all existing actions.

No hosted Firebase deployment, production activation, or production data. Final Admin-specific replacement visual capture and both flows' integrated permission/cutover verification remain separate follow-up work.
