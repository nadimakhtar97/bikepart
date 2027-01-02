# Printer and label profiles · delivery gates

**Original delivery plan.** Initial source changes for phases 1–4 were merged
in #465–#468 after design approval. The matrix below preserves the intended
evidence requirements, not a claim that every check passed. The 100-copy
ceiling, device-local setup and two-roll scope are implemented; the physical
pilot remains pending. Use the [current counter guide](usb-label-printing.md)
for shop steps and the [specification](print-profiles.md),
[mockup](reviews/print-profiles.md) and [ADR](adr/0013-print-profiles.md)
for design context. Future combinations require separate review.

## Phased test and acceptance matrix

Each row is a separately reviewable change or evidence gate. Stop at any
failed gate. Use synthetic products and isolated test installations.

| Phase | Change under review | Required evidence to advance |
| --- | --- | --- |
| 1 · Preserve output | Capture existing fixtures, resolve the two fixed profile pairs and share raster geometry. Keep existing UI. | JVM and Android comparisons for both sizes. Decode QR and compare final review pixels with unpacked TSPL bits, exact headers, polarity, row sizes, orientation and one-copy commands. Cover long multilingual titles, missing brand, retired references, price edit and same-product lookup. |
| 2 · Save and validate | Local printer selection, explicit legacy default mapping, version handling. No schema change expected. | Clean install, offline reopen, interrupted save, same-value save, revision overflow, workspace switch, backup/restore on another phone, unsupported revision and rollback. Assert no hardware binding or journal transfers. Reject 0, fractions, overflow, 101, unknown model, 300 DPI, wrong roll, clipped QR and excessive allocation. Test 1 and 100 with fakes. |
| 3 · Connect the UI | More, product edit, review and inline inspection using the existing access boundary. | Instrumentation against fake USB. Compare screenshots with the approved mockup in light/dark at 100% and 200%, narrow and wide. Exercise TalkBack, IME, rotation, predictive Back cancellation/commit, reduced motion, denied access, revocation during review/send and stale callbacks. Verify no hidden Print action or duplicate owner. |
| 4 · Prove recovery | Exercise the whole flow before a pilot. | Fake absent/ambiguous endpoints, grant/deny, detach, short writes, timeout, cancel before and during transfer, double tap, process death before/after final write, journal read/write/clear failure and profile switch with pending inspection. No unintended bytes. Five requested, three usable → manually select two. Compare complete shop snapshots across printing, cancellation and reprint. |
| 5 · Physical pilot | Only with separate authorization, use the intended phone and TE244 offline. | Complete the physical record below for **each** roll. Require reviewer sign-off before enabling shop use. Emulator success cannot close this gate. |
| 6 · Extend one combination | Propose another size, model, DPI, transport or adjustable parameter only with a real need. | Review adapter commands, permissions, limits, persistence and compatibility first. Repeat phases 1–5 for affected pairs and regress existing pairs. Unverified combinations remain unavailable. |

## Regression anchors

Extend [content](../app/src/test/java/com/nadim/bikepart/LabelContentTest.kt),
[QR](../app/src/test/java/com/nadim/bikepart/LabelQrTest.kt),
[transport](../app/src/test/java/com/nadim/bikepart/LabelPrintingTest.kt),
[preview and persistence](../app/src/androidTest/java/com/nadim/bikepart/LabelPreviewTest.kt)
and [end-to-end workflow](../app/src/androidTest/java/com/nadim/bikepart/LabelWorkflowTest.kt)
tests. Run [repository checks](../AGENTS.md#build-and-verify) per change.
Report unit, lint/build, device-test compilation, emulator, actual phone and
physical output separately. Use only fixed diagnostic fields such as
`step=label_validation outcome=blocked reason=unsupported_media`.
No payloads, device identifiers, raw exceptions or product data in logs.

## Physical record · all pending

Record tester, date, build SHA, profile revisions, phone/Android, OTG cable,
printer model, firmware, resolution and sanitized descriptor/endpoint findings.
Attach synthetic samples and measured results for each cell. Record actual
printable margins and minimum readable module size before approving limits.

| Evidence | Package 50 × 30 mm | Shared bin 70 × 40 mm |
| --- | --- | --- |
| Calibrated material, ribbon, sensor, gap, feed, orientation, offsets and no drift over five copies | Pending | Pending |
| Compare sample with review, check legibility, quiet zone, no clipping or visible SKU/price/stock | Pending | Pending |
| Scan first and last offline, resolve same product after price change and roll change | Pending | Pending |
| Deny/grant, unplug during header/bitmap/print, cancel, power-cycle, restart and inspect without replay | Pending | Pending |
| Count actual output, confirm only missing copies, verify unchanged inventory and sales | Pending | Pending |

For a replacement unit, repeat setup and scan an old label alongside the new
one. Keep replacement support unverified until tested. On any uncertain
output stop the pilot, preserve the journal and inspect before retrying.
Withdraw a failing pair from selection. Revert only to compatible reviewed
definitions after inspection and fresh setup. If stored data is unreadable,
block printing and repair forward. Never clear app data to bypass recovery.
