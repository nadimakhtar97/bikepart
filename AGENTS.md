# BikePart agent guide

BikePart is an Android inventory and cash POS app for a motorcycle-parts shop. The Kotlin app uses Compose Material 3, Navigation 3, Hilt, Room, and WorkManager. Room backs the normal shop screens. Firebase supports sign-in and shared-shop sync; Google Drive backup and restore are separate from live sync.

## Start here

- Read this file and any applicable, more specific `AGENTS.md` before editing. Read the nearest implementation and tests before proposing changes. Verify commands and architecture against source, not against another project's example.
- For domain work, use [the glossary](GLOSSARY.md), [domain guidance](docs/agents/domain.md), and relevant [ADRs](docs/adr/). For UI, start with the current [Material 3 guidelines](docs/ui-guidelines.md); older Fluent UI decisions are historical, not the current design reference.
- Before implementing an intentional UI redesign, get user approval of a visual mockup. Compare actual app screenshots with it before requesting merge. Keep nonvisual fixes focused. See [redesign approval](docs/ui-guidelines.md#redesign-approval).
- For UI motion, follow the [shared navigation motion rules](docs/ui-guidelines.md#motion-and-screen-continuity): use the central Navigation 3/Material 3 Expressive motion boundary, preserve one active route/effect owner and saveable state, honor system animation scale, and keep sensitive/system/access gates immediate. Do not animate same-route state refreshes. Keep a previously server-verified workspace usable during an exact same-grant, same-generation background recheck; new remote work waits for verified proof. Immediately gate unknown, changed or revoked access and never retain stale unauthorized UI.
- Predictive Back is mandatory for every nested shop route, including form, scanner, draft, checkout, receipt and settings routes. Use the shared Navigation 3/NavigationEvent owner in ShopNavigationDisplay; never add a competing Activity BackHandler for a destination. Use rememberShopLocalBackPreview for in-screen selection and ShopPredictiveDialog for fullscreen dialogs; Material sheets/dialogs and system/IME flows own their own Back. Only commit may run the existing Back action, once; cancellation keeps all state, busy/permission changes cancel or block stale gestures, root exits stay platform-owned, and reduced motion remains respected.
- Keep the diff focused. Preserve existing work and local changes. For multi-step work that affects stored data, sync, permissions, or release behavior, identify the affected contract, failure cases, and verification plan before editing.
- For GitHub issues, use [issue tracker guidance](docs/agents/issue-tracker.md) and [triage labels](docs/agents/triage-labels.md) when the task calls for them. For Hermes work, follow the [coding handoff](docs/agents/coding-handoff.md).
- Start with the [skill routing table](docs/agents/skills.md) for the relevant BikePart guides. Use any skills available in your environment only as supplemental guidance.

## Repository map

| Area | Entry points |
| --- | --- |
| Build and dependencies | [settings.gradle.kts](settings.gradle.kts), [app/build.gradle.kts](app/build.gradle.kts), [version catalog](gradle/libs.versions.toml) |
| UI, state, and navigation | [ShopViewModel](app/src/main/java/com/nadim/bikepart/ShopViewModel.kt), [Compose UI](app/src/main/java/com/nadim/bikepart/ui/) |
| Business logic and persistence | [Shop](app/src/main/java/com/nadim/bikepart/shop/Shop.kt), [ShopDatabase](app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt), [Room schema history](app/schemas/README.md) |
| Sync and access | [sync code](app/src/main/java/com/nadim/bikepart/sync/), [Firestore rules](firestore.rules), [emulator checks](tools/firestore/README.md) |
| Firebase Functions | [Backend runbook](functions/README.md), [Node test scripts](functions/package.json) |
| Tests and releases | [JVM tests](app/src/test/), [device tests](app/src/androidTest/), [release workflow](.github/workflows/release.yml), [release procedure](docs/releases.md) |

- When you add a function, check whether its name, signature, and body make its purpose and guarantees clear. If its contract or rationale is not obvious, add a short KDoc directly above it in the same PR. Explain why it exists and the relevant constraint: for example, who may call it, what must commit together, or what happens on failure or retry. This applies to work by people and AI agents. Skip comments that only restate obvious code.

## Core workflow maps

Start with the relevant map before changing a shop workflow: [Stock changes](docs/agents/flows/stock-changes.md), [Cash checkout](docs/agents/flows/cash-checkout.md), or [Fresh-phone setup](docs/agents/flows/fresh-phone-setup.md).

For behavior changes, name the invariant in the PR, add or point to the regression check, and update the map if the flow changes. Report build/unit checks, device-test APK compilation, and actual device/emulator runs separately.

## Diagnostic logging

- Check logging coverage whenever adding or changing a function. Add or update safe diagnostics at the owning workflow boundary when it makes a decision, failure, retry, or state transition a maintainer needs to trace. Use existing coverage rather than logging every call; no entry/exit noise, repeated loop or recomposition logs, or errors for expected cancellations.
- In Android Kotlin use `Timber.d` for diagnostic progress and `Timber.w` for useful warnings. Let the `DebugTree` installed by [ShopApplication](app/src/main/java/com/nadim/bikepart/ShopApplication.kt) supply the tag; do not add explicit feature tags or per-log build checks for these diagnostics. Firebase Functions use their existing server logging APIs.
- The Logcat tag is `BP - (File.kt:line)#method`, generated from the caller. It can change when the code moves, so filter by stable message fields, not the tag or source line. For example, `adb logcat -T 1 -v brief | grep -F 'step=public_heads outcome=failed'` on a shell with `grep` shows catalog-read failures. The old `BikePartSetup:W` tag filter does not match these logs.
- Use `step=<fixed_step> outcome=<fixed_outcome> reason=<fixed_reason>` in the message. Use short allowlisted values and omit `reason` when it adds no information. Do not duplicate the file and function in the message; use the Timber caller tag to locate the logger. Example: `step=public_heads outcome=failed reason=read_invalid_wire`.
- Never log customer information, account/shop/device/dataset/document or operation IDs, credentials, raw exceptions or payloads, database rows, or private URLs. The application plants its tree only when `BuildConfig.DEBUG` is true: Debug and Offline Staging can emit diagnostics; Release does not plant the tree. Do not add telemetry or change logging trees, permissions, retries or persistence to satisfy this rule.
- For workflow changes, note the expected `step` and outcome in the PR and verify one useful trace with synthetic data where possible. Report what ran. See [the phased logging audit](https://github.com/nadimakhtar97/bikepart/issues/208).

## Build and verify

Read [SETUP.md](SETUP.md) first. The current setup uses JDK 25, Android SDK API 37.1,
Build Tools 37.0.0, and Firebase configuration. Debug requires the
[synthetic debug fixture](SETUP.md#clean-checkout-and-pull-request-checks) for Debug builds,
JVM tests and isolated emulator checks; it is not a live Firebase project. Use the checked-in Gradle
wrapper from the repo root. There is one Gradle module, `:app`, with `debug`,
`release`, and `staging` build types and no product flavors.

- **BikePart Debug** uses `com.nadim.bikepart.debug` and loopback Firebase
  emulators only. Release keeps `com.nadim.bikepart`.
- **Offline Staging** uses `com.nadim.bikepart.staging` and the visible
  **BikePart Staging** name. Use the [offline Staging build steps](SETUP.md#offline-staging-apk)
  and its own checked-in synthetic fixture. Use synthetic data on an authorized
  test device or emulator. This APK does not have network permission and is
  not suitable for testing Google sign-in, Firestore, or Drive.
- **Connected Staging** uses the same Staging package and a dedicated test key.
  Follow the [runbook](docs/sync/connected-staging.md) for the explicit opt-in.
  Its only allowed Firebase project is `bikepart-staging-97`. Never switch the
  repository default or enable billing or deploy without separate approval.
- To test sync without a live shop, use the [isolated Firebase emulators](tools/firestore/README.md).
  Do not turn on networking in Offline Staging or point it at a live shop as a
  shortcut for connected testing.

Use the Android CLI (`android`) for supported operations when available. Follow
[build setup](SETUP.md) for the Gradle and ADB entry points. On Ubuntu, prefer
[APKSim](docs/agents/apksim-smoke-test.md) for lightweight APK launch and synthetic
Demo Shop visual/UI smoke checks when supported; use only trusted BikePart Debug
APKs. Report APKSim smoke results separately from Android emulator instrumentation
and physical-device tests. APKSim is experimental and does not replace required
instrumentation, device/system, or connected Firebase checks. Fall back to an
authorized emulator or sample-data test device when a flow is unsupported.

Run `adb devices` before ADB device checks. Never install over a live shop device
or test against live shop data without explicit approval.

Use the Firebase CLI (`firebase`) from the repository root for Firebase development
tasks that it supports. For local Auth and Firestore testing, follow the
[emulator guide](tools/firestore/README.md) and use its isolated test project.

| Change                                          | Relevant checks                                                                                                                                                             |
|-------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Documentation only                              | Run `python3 tools/ci/check_core_docs.py` for core guides. Check other links and commands against the target branch, inspect the diff and run `git diff --check` before committing. No APK build needed.                            |
| Kotlin logic                                    | Run `./gradlew :app:testDebugUnitTest`; focus with `--tests '*ThemeContrastTest'` (or the relevant test class). Add a regression test for a bug fix where practical.        |
| App code, dependencies, or resources            | Run `./gradlew :app:assembleDebug :app:lintDebug` in addition to relevant tests.                                                                                            |
| Compose, navigation, Room, restore, or checkout | Run the relevant tests via `./gradlew :app:connectedDebugAndroidTest`. For UI changes, also exercise the affected flow, light/dark themes, and accessibility as applicable. |
| Firestore rules or sync                         | Follow the [emulator guide](tools/firestore/README.md) with its isolated test project and any required instrumentation arguments. A skipped emulator test is not a pass.    |
| Firebase Functions                              | Use the [pinned Node patch](functions/.node-version) and run `bash tools/ci/test-functions.sh` for unit and Unicode parity tests. Also run the [isolated backend emulator checks](functions/README.md) for rules, replication, or trigger behavior; never deploy as verification. |
| Printing or other hardware behavior             | Use the intended hardware with sample data. State exactly what was tested; an emulator does not verify USB printing.                                                        |

If setup, an emulator, credentials, or hardware are missing, report the exact blocker
and the checks that did run. Do not invent results, weaken tests, or change production
configuration just to make local validation pass.

## Keep BikePart's data safe

- Keep business rules out of composables; follow neighboring state and dependency patterns. Use Android string resources and shared Material 3 components for user-facing UI.
- Preserve stable product, cart, sale, dataset, and operation identities. Keep the receipt, stock deduction, and cart completion consistent across retries, offline use, and process restart. Do not use a catalog refresh to overwrite confirmed live stock or pending local stock changes.
- Until the first real public Production release from `main`, keep Room at version 1. Edit the current schema and regenerate only `1.json`; do not add migrations or historical exports. Explicitly clear data/reinstall **test** installations whenever the schema changes; do not silently erase app data. Format 1 archives from the retired pre-release schema are unsupported. Backup export format and Firestore wire protocol have their own versions; do not reset or bump them just because Room changes.
- The committed [Room lifecycle policy](app/schemas/room-policy.json), CI guard and [release procedure](docs/releases.md#freeze-room-v1-after-the-first-production-release) govern the transition. Immediately after first real Production publication, open a dedicated reviewed PR freezing the exact v1 export and first release ID/tag/commit/hash. Once released, immutable exports cannot be replaced, policy cannot revert to pre-release, and schema changes require a new Room version plus explicit registered migration(s), tested on supported installed schemas and portable backups. Never use destructive fallback. Check stock, carts, receipts, history and attachments.
- The [strict primary checkout authority](docs/adr/0012-primary-checkout-authority.md) is the sole shared stock writer. Secondary devices send signed requests; pending access recheck is not offline authority. No per-SKU allocation or legacy direct checkout migration. Never reintroduce an independent stock writer, and never deploy/activate hosted Staging or Production without explicit approval.
- For shared-shop changes, test reconnects, duplicate delivery, out-of-order catalog/stock/sale updates, and relevant permission changes. Keep role checks in place and use isolated fixtures, not production accounts.
- Do not commit local Firebase configs, signing credentials, tokens, customer records, or shop data. Use synthetic data in logs, screenshots, fixtures, and PRs. Do not deploy rules, publish releases, or change production data without explicit authorization.

## Git and handoff

- Make changes in a dedicated worktree from `develop`, not in a dirty or shared shop checkout. Generic skills may not authorize dispatch, commits, pushes, issue closure, merges, or deploys beyond the user’s request.
- Branch from `develop` for normal work using `feature/<short-description>` or `bugfix/<short-description>`; open a PR back to `develop`. Keep branch names lowercase and hyphenated. Do not push directly to `main` or merge feature/fix branches into it.
- Follow the [parallel work and PR dependencies](docs/agents/coding-handoff.md#parallel-work-and-pr-dependencies) rules for approved parallel tasks or stacked PRs. Record exact base and head SHAs. Before any authorized merge to `develop`, verify the final diff and fresh green CI against the current target.
- Cut `release/<version>` from `develop` for release fixes and metadata only; cut `hotfix/<short-description>` from `main` for urgent production fixes. Merge release and hotfix work to both branches and tag the resulting `main` release commit only when authorized. Follow the [release procedure](docs/releases.md).
- In the handoff or PR, say what changed and why, list the checks and results, and identify anything not verified. Include a synthetic screenshot for a meaningful visual change when available. Do not merge or publish as part of an ordinary implementation request.

## Code Review Rules

- Lead with actionable defects introduced by the change. Give severity, a file and line range, the scenario that triggers it, and the user impact. Skip formatting preferences and speculative findings.
- Prioritize data loss, broken upgrade or restore, incorrect stock and duplicate or missing receipts, permission regressions, and blocked builds. For these areas, look for a regression test that exercises the real entry point.
- Distinguish what source review establishes from what you reproduced on a device or emulator. State when you did not run the tests.
