# Setting up a fresh phone (plain English)

BikePart has **one** shop. There is no shop picker, no “create new shop”, and no
“switch shop” anywhere in the app. This note explains what happens on a new or
reset phone, and what to do when setup cannot finish.

## What you see

After you sign in with an approved shop account (Admin, Owner, or Staff with a
granted membership), the app checks this phone before opening the shop:

- **“Downloading shop data…”** — on an untouched phone, setup starts automatically
  once the connected app verifies access. BikePart downloads the existing shop (products, stock counts, and
  receipts your account may read) into a separate staging copy, checks it, and
  only then opens the shop. Checkout and stock/product changes stay locked
  until this finishes.
- **The shop opens** after the verified copy is reopened.
  Unfinished carts from other phones are **not** copied by setup; that is by
  design (see below).
- **“This phone has unsynced changes”** — this phone holds a *different* copy
  of the shop records with local work that has not synced. Nothing is replaced,
  relabelled, replayed, or discarded. Ask the shop owner to review this phone
  before any recovery step. Recovery/reconciliation is a separate,
  owner-approved action — setup never does it silently.
- **“No shop access” / “Shop setup isn't ready” / “Couldn't load shop data”** —
  setup could not complete (access revoked, permissions changed, data missing
  or denied, or the connection dropped). Tap **Retry setup**, or sign out and
  sign back in with the correct shop account. If the phone is offline, setup
  says it needs a connection. **No fallback local shop is ever created.**

If verification is unavailable, that alone does not mean the records differ.
Reconnect and tap **Retry setup** once. Rotating the phone does not restart a
download. After a failed download, setup waits for a manual retry.

A previously set-up phone can reopen offline with cached approval and local
setup evidence. A verified matching copy opens without another download.
Normal sync sends supported queued changes for that dataset after authorization.
Offline Staging cannot connect or download shop data.

## What setup does and does not restore

A fresh follower gets a verified, paged catalog and stock projection plus the
history its account may read. It does not need access to another cashier's
private receipts merely to see current stock. It does not inherit the old
phone's unfinished carts, device authority or backup writer. A new primary is
separately enrolled/selected by Admin and must finish verified activation.
Interrupted setup resumes using durable stage/cursor evidence; no partial shop
opens. A 50,000-product local synthetic setup has been exercised; hosted transfer
performance is not inferred from it.

If setup cannot prove the correct dataset or current access, reconnect and retry
once. Ask Admin to review authorization or existing unsynced work. Never clear
a phone containing unsynced records before review. See the
[primary checkout guide](primary-checkout.md) and [restore preview](../restore-preview.md).

## Connected Staging: if Retry setup keeps failing

A successful Google sign-in, verified app identity and working Wi-Fi do **not**
prove the app can download the shop. Check these in order on the intended test
phone before considering any reset:

1. **Correct app:** for strict checkout acceptance, install with **Install
   Primary Connected Staging**, not the ordinary Connected Staging shortcut.
   The shortcut enables both connected Staging and primary checkout. The older
   shortcut can sign in but has no primary setup downloader. See the
   [installer guide](connected-staging.md#windows-shortcuts). An update is not
   a reset; preserve the current phone data.
2. **Matching server:** a signed-in Admin may still be blocked if the Staging
   rules, ordinary Functions or separate primary checkout package are missing
   or mismatched. With authorized Staging credentials, use this read-only list:

   ```powershell
   firebase functions:list --project bikepart-staging-97
   ```

   The expected primary package includes `primaryCheckoutAuthorityStatus`,
   `primaryCheckoutStockSnapshotPage`, `primaryCheckoutProjectionPage` and
   `primaryCheckoutHistoryPage` (among others). Compare the full list with
   [the package exports](../../functions/src/primary-checkout-staging-entry.mjs)
   and the exact reviewed source. The list does not prove that the Functions
   are enabled, callable, correctly permissioned, or that matching rules are
   deployed. See the [rollout gates](live-rollout.md) before requesting any
   separate deployment approval. Never deploy as part of troubleshooting.
3. **Compatible data:** when no primary has yet been selected (or the first
   primary is preparing), setup requires an empty, verified baseline. Existing
   products, stock or sales from the retired allocation architecture are not
   silently imported as a new primary baseline. Stop if this is confirmed.
   Only an explicitly authorized, disposable Staging test shop may be reset
   and [bootstrapped](staging-bootstrap.md) again, after checking that no
   needed unsynced records exist. Clearing the phone alone cannot repair an
   incompatible server baseline. Never reset Production, delete member
   records, or clear an active primary as a shortcut.
4. **Retry and confirm:** after the actual blocker is resolved, tap **Retry
   setup** once. A successful download reopens the verified shop. The primary
   phone must still be separately designated by Admin and activated before
   checkout is allowed. Proceed to the [two-phone acceptance drills](primary-connected-staging-drills.md)
   rather than inferring checkout acceptance from the home screen.

## If you are testing a setup fix

Use the [primary-runtime Debug build and local Firebase emulators](live-rollout.md#local-debug) with synthetic data. The ordinary Debug build does not enable primary setup; the local opt-in and all three loopback services are required for a strict setup test. Debug never uses the hosted shop. Offline Staging cannot download; Release omits these Timber diagnostics.

For a separately authorized Connected Staging test phone, use the same safe
filter. Choose its test serial from `adb devices`, start the filter, then tap
**Retry setup** once. Substitute the actual serial for `TEST_SERIAL`, and press
Ctrl+C to stop after the attempt. These commands output the fixed diagnostic
fields only, not whole log lines.

```sh
adb -s TEST_SERIAL logcat -T 1 -v brief | grep -oE 'step=(staging_firebase|access|download|unknown|verification|baseline|private_revision|public_heads|private_heads|public_commits|private_commits|stock_balances|sales|operations|staging|public_apply|private_apply|history|staged_validation|recheck|activation|reopen) outcome=(verified|ready|failed|blocked|started|retry)( reason=(not_ready|offline|identity_changed|dataset_mismatch|read_(denied|transient|session_changed|invalid_key|invalid_wire|wrong_audience|unverified|missing|malformed|unknown)|denied|transient|session_changed|invalid_key|invalid_wire|wrong_audience|unverified|missing|malformed|unknown))?'
```
```powershell
$pattern = 'step=(staging_firebase|access|download|unknown|verification|baseline|private_revision|public_heads|private_heads|public_commits|private_commits|stock_balances|sales|operations|staging|public_apply|private_apply|history|staged_validation|recheck|activation|reopen) outcome=(verified|ready|failed|blocked|started|retry)( reason=(not_ready|offline|identity_changed|dataset_mismatch|read_(denied|transient|session_changed|invalid_key|invalid_wire|wrong_audience|unverified|missing|malformed|unknown)|denied|transient|session_changed|invalid_key|invalid_wire|wrong_audience|unverified|missing|malformed|unknown))?'
adb -s TEST_SERIAL logcat -T 1 -v brief | Select-String -Pattern $pattern | ForEach-Object { $_.Matches.Value }
```

| Sanitized result | What to check next |
| --- | --- |
| `step=staging_firebase outcome=verified` | The app identity guard passed. This is not proof of server access, download or checkout. |
| `step=access outcome=failed` / `outcome=blocked reason=denied` or `unverified` | Network and approved membership in the exact test project. |
| `step=access outcome=blocked reason=offline` | Fresh download needs a connection; reconnect before retry. `outcome=ready reason=offline` means a previously verified copy can open, not that fresh setup succeeded. |
| `step=access outcome=blocked reason=identity_changed` or `dataset_mismatch` | Stop and preserve the local copy; Admin must review the different identity or unsynced work. |
| `step=download outcome=failed reason=not_ready` | In Connected Staging, verify the primary-runtime build shortcut first. The setup downloader was not available. |
| `step=private_revision outcome=failed reason=read_denied` | The Admin's private catalog revision read was denied. Check membership and matching reviewed rules; never loosen them to pass a test. |
| `step=private_revision outcome=failed reason=read_unknown` | The read failed for an unclassified reason. Check the backend/configuration and access separately; the log is not a diagnosis. |
| `step=public_heads` or `step=private_heads` with `reason=read_denied` / `read_transient` / `read_invalid_wire` | Check approved membership and rules, the test connection (and emulator ports in Debug), or reproduce the invalid record with a synthetic fixture. |
| `step=stock_balances outcome=failed` | Catalog staging reached verified stock/history projection. Check primary package, authority status and baseline compatibility. This stage alone does not establish a nonempty baseline. |
| `step=staged_validation`, `step=recheck` or `step=activation` with `outcome=failed` | Setup could not fully prove or activate the staged copy. Preserve the phone's data and review the failed stage; never bypass validation. |
| `step=reopen outcome=ready` | The verified local copy reopened; confirm shop screens. Primary selection and checkout remain separate checks. |

The fixed codes are defined in [SetupStage.kt](../../app/src/main/java/com/nadim/bikepart/sync/SetupStage.kt);
access and download-start outcomes are in [PhoneSetup.kt](../../app/src/main/java/com/nadim/bikepart/sync/PhoneSetup.kt);
missing downloader and successful reopen are logged by
[ShopViewModel.kt](../../app/src/main/java/com/nadim/bikepart/ShopViewModel.kt).
The [primary setup projection](../../app/src/main/java/com/nadim/bikepart/sync/PrimaryFreshSetupProjection.kt)
checks empty initial baselines and verified stock/history for existing authority.
For other failures, share only the sanitized `step=`, `outcome=`, `reason=` result,
never the raw Logcat output or account/shop data.
