# IAM Phase 4C — inactive grant operation namespaces

Based on #458. Source-only, no Firebase callable export or Approval Hub effect imports this helper. Existing Rules/client writers remain in place; one-writer cutover is **not** active.

- The inactive direct adapter passes mandatory trusted provenance `{source:'DIRECT'}`, never from the exact caller command or caller-selected configuration.
- The future verified approval-admission adapter will pass `{source:'APPROVAL',requestId,decisionRevision}`. Request ID must equal the raw mutation UUID, and decision revision must be a safe integer ≥2. Only ADMIT_PENDING currently accepts this source; DIRECT_EDIT requires DIRECT provenance. Permission-change grant intent and policy remain future coordinated work.
- The same raw UUID in direct and approval sources has physically distinct immutable event/receipt document keys: `direct-<uuid>` or `approval-<uuid>`. The command digest domain-separates version and binds canonical provenance, actor, subject, revision, intent. Stored audit and receipt provenance must both match exactly to replay. No raw UUID lookup/fallback; the previous inactive helper has no hosted receipts. Do not enable prior versions side by side.
- The shared writer still uses one transaction, current active Admin, self/Admin-target denial, exact role/grant intent, monotonic revision and explicit revisionless transition. No changes to primary or stock, no approval decision attempted. Future effect must pass server-derived current verified source, never construct provenance from untrusted request fields.

Verification for this source slice: RED prior helper failed the provenance/namespace assertions; focused synthetic transaction tests pass after hardening. Existing local emulator test source is adapted and extended to exercise same raw UUID in both sources; real Auth/Firestore execution is pending exclusive shared compute. No claim of actual runtime transport, hosted cutover, or merged behavior.
