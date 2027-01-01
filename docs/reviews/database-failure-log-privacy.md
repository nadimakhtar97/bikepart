# Keep shop database errors out of diagnostic logs

## Problem

Two database error paths in the shop ViewModel passed the underlying exception to Timber. Debug and Connected Staging plant a Timber DebugTree; exceptions can contain local paths or database values, even when the app shows a generic recovery message. This is a potential privacy leak, not evidence that any real customer data was exposed.

## Change

Emit a fixed warning for a failed database open or observation, without an exception, stack trace, or dynamic payload. The two warnings are searchable by stage:

- `step=shop_database_open outcome=failed reason=unknown`
- `step=shop_database_observe outcome=failed reason=unknown`

The app still clears or reopens its shop state and shows the same recovery error as before. No change to checkout, access, storage, or recovery rules. The reviewer can run the focused JVM test to see precisely what a Timber listener receives, including the absence of any throwable.

## Verification

- Base: `56de966cb284314777e9b495c7d860b0ccea2b5d`. New JVM test initially could not compile without the fixed-code reporter; after the change, its exact two warning texts and absent throwable/tag pass.
- 199/199 Debug JVM tests, Debug APK and lint passed. Debug instrumentation APK built.
- Fresh disposable API 37 Debug emulator with local Auth, Firestore and Functions: ShopPersistenceTest and RestoreWorkflowTest first ran 9/10 (one restore confirmation display assertion), then 10/10 with the same APKs in 58.127 seconds. The intermittent UI assertion was not hidden or changed; no app crash was recorded.
- No signed Release or physical/hosted acceptance; no real records accessed.
