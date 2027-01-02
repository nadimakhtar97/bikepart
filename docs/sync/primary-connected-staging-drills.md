# Primary checkout connected Staging acceptance
Use only after the exact reviewed code and matching Staging Functions/rules are separately approved and deployed. Use synthetic shop accounts, synthetic items and two designated test phones. Never run these with Production stock. Local API37 and Firebase emulator evidence verifies protocol; a physical Samsung idle/wake run is a separate acceptance gate.

## 1. Primary online/offline, secondary online, last piece
1. Admin designates the Owner phone, Owner activates a verified full baseline. Add one synthetic product with 1 unit.
2. Put both test phones on Wi-Fi. Lock the primary phone and leave it idle; do not force it to be considered offline merely because the screen is off.
3. Secondary submits a checkout for the last unit. If primary is not processing yet, show waiting, **no receipt**, and no secondary stock mutation.
4. Wake/reopen primary; same request finishes automatically, exactly one receipt and one stock deduction; another request for the same unit fails. Repeat with reconnect and response loss.
5. Confirm Stock, Cart, Receipt, Sync Status show correct state. Android Doze may defer network or jobs while locked; test the actual Samsung behavior, not just emulator screen state. Official reference: https://developer.android.com/training/monitoring-device-state/doze-standby

## 2. Normal replacement while old phone reachable
1. Owner completes a stock change or sale on the selected phone but delays its sync. A different Admin account requests Replace primary phone.
2. Server stops new secondary requests; old owner still must sync original signed work. If the old phone is logged in as different actor, show original actor required, never re-sign as Admin. Return to that authorized owner account.
3. Keep old phone connected: verify completion, exact stock sequence, permanent Room freeze/seal. Switch it offline/restart; no new sale or stock change.
4. Select a different registered phone. It must download the complete verified stock/catalog/history snapshot and activate at same sequence. No per-product allocation. New sale/stock operation increments global sequence once. First old phone and any missed secondary receipt recover original terminal status without another deduction.
5. Disconnect the old phone BEFORE it receives drain and confirm Admin does not see falsely completed retirement; no new primary selection until verified closure or explicit lost-phone recovery.

## 3. Lost primary (never remotely seal an unreachable device)
1. Start with 3 physical units. Sync one primary sale (server 2); disconnect primary; complete another local offline sale (actual 1, cloud still 2). Leave old phone disconnected throughout recovery.
2. Admin explicitly acknowledges both physical retirement (old phone cannot operate at shop) and possibility of missing unsynced sales. Mark unknown old requests for manual review, not a receipt or automatic re-sale.
3. Physically count every product. For this item enter 1; verify an audited PhysicalCount adjustment 2→1, complete all count coverage. Without all counts, new primary selection must remain blocked.
4. Register/select new primary, verify and activate exact counted baseline. Cloud and replacement show 1. No invented receipt for the lost unsynced sale.
5. Reconnect old phone. Its late signed ledger cannot change replacement stock or create a server sale. Verified revocation durably blocks old local authority. Any missing receipt that never left the old phone remains local and needs manual accounting review.

## 4. Permission, process death and scale
- Staff/Owner with Checkout can use the selected primary without Admin logged in; only Admin can change assignment/recover. Revoked membership or replaced installation cannot execute stale operations.
- Crash/restart during pending request, count save, seal, or activation: exact durable retry or safe recovery, no double write. A wiped Room store retaining a signing key is not a lost-response recovery; do not recreate active authority.
- Test full catalog setup and existing follower rebind at 50k synthetic products. Separate local Room measurements from actual network/photo throughput. Keep all results with exact app/Functions/rules commit and device/Android version.


## 5. IAM and Approval Hub (only after separately approved Staging cutover)
Follow the [IAM Rules-first rollout](../reviews/iam-final-cutover.md); do not use these drills to authorize deployment or reset. Use the exact signed app and server/rules commit, current Admin and verified synthetic Owner/Staff on two phones.

- Before enabling, verify the old client cannot create/update/delete another membership; the pending signup, membership reads and self device registrations still work. Review and prepare valid existing revisionless Owner/Staff, prove protected Admin and pending records unchanged, and stop on malformed records.
- Request shop access as a verified pending applicant. Open More → Notifications → To review on the verified Admin phone, approve exact role/grants, and verify the user enters only after verified membership refresh. Repeat with rejection/cancel/expiry. Start with notifications disabled; inbox remains authoritative. Follow the [separate push acceptance steps](../reviews/staging-approval-notification-checklist.md) before keeping hosted delivery enabled.
- Request a missing known permission as an active Staff/Owner, approve only the specified delta, verify no other grant or role changes. Approve or save conflicting edits concurrently; exactly one revision wins, stale intent must refresh. Owner's inherited Checkout remains effective.
- In Google account → Manage access on the verified Admin phone, change a grant and revoke access. Lost response/restart must recover the same operation, not duplicate; account/access loss removes protected UI. Admin cannot edit own/Admin membership. Revoked active member cannot begin restricted new connected work.
- While primary is genuinely offline, verify only previously authorized local work under the strict primary protocol; no new grant is created offline. Reconnect, reverify role and current authority, reconcile accepted queued receipts without duplicate stock deduction and block newly denied work. Disconnect primary with pending requests and verify secondary cannot bypass stock ownership.
- Request primary-device selection/replacement through Approval Hub. The approval alone never activates stock authority. Confirm the existing drain/seal/recovery gates and no second stock writer. Notification miss or stale tap opens only authoritative verified request detail; do not trust notification payload to grant access.

Record exact revision, operation/event evidence, UI screenshots and device/Android versions. If any drill fails, keep production off and don't reopen the obsolete writer.
