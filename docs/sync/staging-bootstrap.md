# First admin for an empty Connected Staging shop

## Review note

The operator selects one existing, enabled, verified Google account. The tool
looks up its UID in the selected Auth project. It never creates an account or
accepts a UID. A single create-only Firestore transaction publishes all three
documents under `shops/bikepart-shop` together.

- The shop root contains a versioned receipt, a fresh random dataset UUID and
  a dataset-bound hash of the designated UID for replay checks.
- `members/{uid}` has `active: true`, role `admin` and an empty permissions
  list. Android grants admins access by role.
- `sync/live` activates protocol 2 with minimum client protocol 2, the dataset,
  its migration-derived epoch and activation ID, six zero counts and SHA-256
  evidence for an empty revision-zero seed and matching inventory.

After the shop root exists, new self-requested member profiles require a verified
email identity and remain inactive pending Admin approval. A self-request cannot
create an orphaned shop or bootstrap the first Admin.

No generation records, checkout fence or revision counters are needed.
The first edit starts from zero. Android interprets absent public and private
heads as revision zero and rejects explicit zero counters. The public baseline
requires activation evidence. The migration planner remains read-only.

An interruption before commit leaves nothing published. After an uncertain
commit, repeat the dry run with the same identity. Only an intact, unchanged
bootstrap returns `unchanged`. An existing signup, stray descendant, changed
membership, edited marker or subsequent shop activity means stop. Never delete
records, repair a partial shop or manually create a marker to make this pass.

## Local checks

Use Node from `functions/.node-version`, the repository JDK and Firebase CLI.
Start with the emulator ports free and credential variables unset. Run from
the repository root in a clean checkout. The test uses synthetic accounts and
modifies only its disposable local fixture.

```powershell
npm --prefix functions ci --ignore-scripts
firebase emulators:exec --only auth,firestore --project demo-bikepart-bootstrap "node --test tools/firestore/bootstrap-staging.test.mjs"
```

Also run the [rules checks](../../tools/firestore/README.md) and
`PhoneSetupEmulatorTest#emptyActivatedGeneration` with the Android emulator
arguments in that guide. The Android test uses an independent empty fixture.

## Hosted operator procedure after separate approval

1. Confirm approval for the one designated test Google account and the exact
   target `bikepart-staging-97`, Standard Native `(default)` in `asia-south2`.
   Confirm the account has signed in there and the checked-in rules and indexes
   are deployed. Stop on any mismatch. No Functions deployment is part of this.
2. Keep clients, signups, Auth changes and all other writers stopped until
   finished. Firestore collection discovery and Auth lookup occur outside
   the transaction. The membership query and all three document checks run
   inside it. Do not proceed unless exclusive access is assured.
3. Use an isolated PowerShell 7 session without tracing, emulator variables,
   project overrides or Firebase config. Install dependencies as above.
   Use an existing authorized Staging service account with Auth user lookup
   and Firestore read, list and transaction/create access. Keep its protected
   JSON key outside the checkout. Stop if credentials or permissions are missing.
   Never paste credentials, identity values or raw output into tickets.

In Windows File Explorer use **Copy as path**, then paste the path at the prompt, not the file contents. A colon means the shell is asking for input. The check confirms a file exists, not that its credentials are valid or authorized. Do not substitute Android JSON, a signing key, or Production credentials.

```powershell
$env:GOOGLE_APPLICATION_CREDENTIALS = (Read-Host 'Protected Staging key file path').Trim().Trim('"')
if (-not $env:GOOGLE_APPLICATION_CREDENTIALS -or -not (Test-Path -LiteralPath $env:GOOGLE_APPLICATION_CREDENTIALS -PathType Leaf)) {
    throw 'Staging key file not found. Stop and correct the path.'
}
$env:BIKEPART_TEST_ADMIN = Read-Host 'Approved Staging Google email' -MaskInput
node tools/firestore/bootstrap-staging.mjs --project bikepart-staging-97 --database '(default)'
```

Only continue for exit zero and `step=bootstrap outcome=dry_run`. For
`unchanged`, skip apply. For `refused`, stop and review the reported phase.
After confirming the same account, approval and exclusive access, run once
in the same shell.

```powershell
node tools/firestore/bootstrap-staging.mjs --project bikepart-staging-97 --database '(default)' --apply
```

Expect `created` or `unchanged`. Close the private shell. Record only the
project, database, revision and outcome. Under separate device approval,
check **Refresh shop access** and fresh-phone setup. Record sign-in, access
and [two-phone checks](https://github.com/nadimakhtar97/bikepart/issues/231)
separately. Staff approval and backend deployment are separate operations.
