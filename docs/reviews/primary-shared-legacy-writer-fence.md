# A shared secondary cannot bypass the primary stock router

The new shared mode is attached to the opened shop session, even when the
phone has no local primary grant. Direct calls to the old sale, arrival,
correction, opening, lifecycle and allocation writers are refused. Old
stock/receipt/history projection paths also refuse to change a shared
primary-mode database. The Debug demo is explicitly a separate local shop;
pre-release legacy tests still work while the runtime remains disabled.

A verified catalog opening on a follower may create product metadata and
immutable opening history, but does not make those historical units current
sellable stock. A zero placeholder is replaced only by the verified current
primary snapshot or ordered feed. A delayed opening cannot resurrect sold
units. Drafts and metadata remain usable.

The regression opens a shared follower without a grant, receives accepted
metadata, verifies the old stock writers are refused, applies a new primary
projection, and verifies duplicate old metadata cannot change current stock.
Fresh phone setup and complete legacy code removal follow; no hosted change.

Verification: 67 API37 instrumentation tests with local Firebase, 160 JVM tests, 229 Functions tests, APK and test APK builds, lint, and exact packaged Room v1 schema all passed.
