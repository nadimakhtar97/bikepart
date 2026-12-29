# Inventory requests use the primary's automatic worker

Stock-only staff can submit and recover their own frozen pending inventory
requests even without checkout permission. Their worker never performs a
stock mutation. It fetches current authoritative balances separately from
the confirmed request evidence.

On the selected primary, the existing worker publishes the oldest signed
journal before processing anything new. It recovers durable local checkout
and stock claims, then interleaves new checkout and inventory requests so
one busy queue does not continuously starve the other. Each actual movement
uses the same journal sequence, bounded by twenty publications per pass.
Missing permission or an original executor change retains the claim and
reports a blocked reason rather than silently rebinding it.

The real local emulator test leaves a stock-only secondary's request pending,
then runs the primary worker without manual approval, and verifies the
secondary's confirmed result and current stock equal the primary's updated
quantity. Repeated passes never duplicate it. UI routing remains next; no
hosted activation or merge.

Verified 64 API37 tests including actual stock-only request submission,
automatic primary execution and current follower projection, 160 JVM,
229 Functions, debug/test APK build, lint, Room v1 and packaged schema.
No hosted activation or merge.
