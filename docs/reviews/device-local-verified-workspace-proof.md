# Cold offline startup requires this phone's last verified grant

A cached member and portable catalog are not enough for the strict primary
checkout mode. A server-confirmed matching dataset and live epoch record a
single device-local proof of the exact account, role and permission set in the
current Room generation. An offline restart may use that proof; a different
account, changed permissions or a new/restore generation must verify online.

A definitive negative response closes the workspace gate and durably marks
its proof unusable. A changed dataset or epoch retains a blocked old identity
across restart; no cached grant or retry silently changes stock authority. Safe
new-generation setup/recovery is a separate explicit operation. The table is
excluded from portable backup and all replication, and the pre-release Room
schema remains version 1. No hosted data or activation changed.

Verification: before the fix, both real API37 Room tests failed (cold exact grant denied, changed epoch allowed). Both now pass, including different grants, portable backup exclusion, and durable negative/epoch blocking. The focused suite is 73 Android tests plus 2 real MainActivity/Firebase access regressions, 160 JVM, 229 Functions, APK/test APK and lint. Exact Room v1 has 53 tables (30 local-only); portable business contract retains 27 tables and matches the generated schema.
