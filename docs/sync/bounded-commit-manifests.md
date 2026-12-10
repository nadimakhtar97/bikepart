# Bounded complete commit manifests (C14)

This strengthens the existing inactive schema-2 inline protocol. It does not enable
production enrollment, add external chunk paths or implement large-aggregate staging.
Android still accepts exactly one inline chunk with ID `0`. Operations that cannot
fit this supported format receive explicit errors, not a partial publication.

## Publication contract

`functions/src/commit.mjs` checks a positive safe revision, 1–16 distinct records,
complete accepted business fields and a matching stamp for every field (including
required deletion evidence). The aggregate dependency manifest is a sorted union,
limited to 16 distinct keys just like the Android decoder; per-record limits alone
were insufficient. The canonical UTF-8 document, **including the digest**, must fit
400 KiB. Explicit errors include `commit-change-budget`, `duplicate-record`,
`incomplete-commit`, `commit-dependency-budget` and `commit-byte-budget`.

The existing processor builds every audience commit before any business writes.
Its single transaction then publishes inline data/manifests, accepted heads,
console mirrors/claims, opening evidence where applicable, head revisions and the
immutable operation result. Failure writes only the rejected result. No staged
chunk can become visible before a manifest: there are no external chunks in this
bounded format. A failed multi-record operation is not split into independently
accepted operations. Increasing size/support later requires a coordinated backend,
rules and Android protocol change, not relaxing these checks.

The supported request cap also bounds transaction writes. A conservative
source-derived upper bound is 88: five per changed record for head, mirror/token
(or delete receipt), claim acquisition and release; four for two audience
manifest/head pairs; one result; one checkout fence; two opening-stock documents.
These maxima need not occur together. This is below the plan's 100-write target,
not a measured rule-expression/billing count or a general large-cart bound.

## Regression evidence

Meaningful Node REDs were observed before their guards: missing accepted stamps,
a 17-key aggregate manifest, the first byte above 400 KiB including the digest,
and an empty change list all initially failed with `Missing expected exception`.
Each corresponding case then passed. Duplicate/max-record assertions, exported
trigger tests and the Android regression are additional verification, not a claim
that all of them first failed against production code.

`LiveSyncApplyTest.incompleteCommitIsNotVisible` exercises the real Room entrypoint.
Seven independently rehashed invalid payloads (incomplete flag, missing/duplicate
chunk, wrong chunk ID, empty/missing changes, missing dependency manifest) leave
business rows, inbox count and checkpoint unchanged. After reopen, revision 3
cannot bypass missing revision 2; supplying the complete revision 2 applies both
in order and advances to 3. The existing single-chunk guard already supplied this
behavior; no Android production change was needed.

Real exported request triggers additionally verify terminal rejection for incomplete
accepted stamps, aggregate dependency overflow and a small request whose 16 full
accepted product records exceed the commit byte budget. Heads/cursors/commit counts
remain unchanged; retries return the same result; a later bounded operation
publishes full untruncated Unicode text successfully.

## Actual final checks

| Check | Result |
| --- | --- |
| Node unit package | 19 passed; zero failures/skips |
| Full backend emulator package | 69 passed; zero failures/skips; real request/console triggers |
| Existing permissions | 15 passed; zero failures/skips |
| Live rules suite | 20 passed; zero failures/skips |
| Debug and instrumentation APK assembly | BUILD SUCCESSFUL |
| JVM/lint Gradle gate | BUILD SUCCESSFUL (existing JVM task up-to-date) |
| Full `LiveSyncApplyTest` on synthetic `emulator-5554` | 10 passed, including `incompleteCommitIsNotVisible` |
| Loaded emulator rules | exact repository-byte match via ruleCoverage readback |

Final verification used isolated demo Auth 9320 / Firestore 8320 / Functions 5320,
not production. Raw logs are in profile scratch as `c14-{unit,backend,rules,android,gradle}.log`;
`c14-verify.mjs` checks declared counts against actual success records and rule bytes.
The existing permission run preceded all final unique-shop fixtures and passed.

Retain the failed attempts: the older 9310/8310/5310 services answered sockets but
exported-trigger cases timed out, so that interrupted run is not a pass. Those
services were left untouched and verification used a fresh isolated instance.
The first fresh backend run passed 67 of 68 cases but exposed a seed category with
an unstamped name; the shared synthetic seed now has actual complete stamp evidence.
The subsequent full run passed all 69 cases (including the added evidence regression).
An older unit fixture was likewise changed from a partial product with empty stamps
to a complete stamped category; no production guard was weakened for these fixtures.

The tracked emulator launcher was stopped after verification, but Windows left its
owned child services listening: CLI PID 38392 and Firestore PID 37432. Force-tree
cleanup was approval-blocked; no alternate termination mechanism was attempted.
Ports 4420/4520/5320/8320/9220/9320/9420/9499 remained open at handoff. These are
synthetic demo services, not production; operator-approved cleanup is still needed.
Older emulator instances were not terminated or reset.

No commit, push, deployment, production activation, physical shop-phone operation,
financial protocol change or editable-history merge-policy change was performed.
