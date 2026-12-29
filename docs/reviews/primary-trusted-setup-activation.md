# Trusted fresh setup activation

A fresh follower has complete authoritative current stock but may not have permission to read every sale. It must not be forced through the portable backup validator (which requires complete history) or acquire authority merely by copying a database.

The isolated server-staged database is checked for the exact dataset, live epoch, checkout fence, selected installation, authority epoch, stock cursor, history audience and catalog checkpoints. No primary grant, enrollment, local workspace proof, requests, drafts, outgoing writes or legacy allocations may be present. A different actor's history cursor cannot be reused. Non-Admins cannot import private heads or photos.

The source remains locked while WAL is checkpointed and the database and verified photo files are copied. The prepared copy is reopened through Room; schema/integrity, foreign keys, the same proof and referenced private photo bytes must pass. The target must still be the untouched placeholder. Immediately before the existing atomic generation journal commits, the caller rechecks authoritative server evidence. If the recheck fails (including a changed selected installation), the old target stays active.

Only the trusted setup path keeps device-local stock/history cursors; the portable user backup/restore validator remains strict and unchanged. Setup provenance is not advertised as a backup restore. There is no primary signing grant after setup.

The runtime is still inactive; the downloader integration and explicit replacement/recovery remain separate changes.

## Existing portable recovery regression

Four portable restore activation tests failed both on the untouched #371 parent and before this fix. The safety-copy check compared the active phone's device-local numbering clock identity with a deliberately device-independent restored snapshot. The comparison now removes only `localOriginDeviceId` from the expected snapshot. All business rows, original cart/receipt numbering origins, stock, costs, photos, allocation state and complete histories still compare exactly. Original device authority is not restored. Regression assertions explicitly require an empty local numbering identity after restore.

The repository generation regression also verifies that the old object is rejected, the restored foreign draft cannot take payment or deduct stock, and a new local draft can complete against the restored balance. A portable archive must not recreate another installation’s checkout identity.
