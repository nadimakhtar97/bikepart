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

Setup restores the verified shop’s catalog, stock balances, confirmed stock
movements (arrivals/corrections history), and receipts your account is allowed
to read. It does **not** restore unfinished carts, and it does not make this
phone the backup phone or give it offline-checkout stock — those remain
separate steps (see [restore preview](../restore-preview.md) and
[active phone replacement](../active-phone-replacement.md)). Live sync is not a
backup: keep automatic backups on, and use a verified Drive restore point if
setup cannot load complete data.

For a shop that was moved to live sync, setup loads both the original catalog
and the edits made since that move. For example, editing one of two existing
products does not remove the untouched product from a new phone. If the
catalog changes during the download, retry setup; no partial catalog opens.

## Staff accounts and “Ask your shop admin to finish setup”

Staff setup works when the account’s own readable records prove the shop:
the catalog and stock balances every active member may read, plus receipts
the account may read (for example with the *read sales* permission, or its
own checkout receipts). Setup checks that every stock balance is accounted
for by a record this account may read, and the normal restore validation
re-proves the full stock walk before anything opens.

Some history stays Admin-only by design (the full stock-operation list).
If your account cannot read every movement behind a balance — for example a
sale rung up by someone else, without *read sales* — setup stops at
**“Ask your shop admin to finish setup”**. Nothing was changed and no
partial shop was opened; this is not a completed setup. What is missing in
that case is specific: the unreadable stock movements (arrivals,
corrections, or another person’s sales) behind the current balances. The
admin finishes setup on this phone (or grants *read sales*), then you retry.
Unreadable history is never treated as empty, and stock is never invented.

## If setup keeps failing

1. Confirm you signed in with the shop’s Google account (the Admin can check
   membership under **More → Google account**).
2. Reconnect the phone and tap **Retry setup**. Retrying is safe: an
   interrupted download never opens a partial shop and never duplicates
   records.
3. If it still fails, ask the shop owner/admin. They can restore from the
   last verified Drive backup point instead — that path is separate from
   setup and is described in [restore preview](../restore-preview.md).
4. Never delete app data on a phone that shows “This phone has unsynced
   changes” until the owner has reviewed what is only on that phone.

## If you are testing a setup fix

Use [BikePart Debug and local Firebase emulators](../../SETUP.md#clean-checkout-and-pull-request-checks) with sample data. Debug does not sign in to the hosted shop. Offline Staging cannot run this download, and Release does not print these Timber diagnostics.

Run `adb devices` and use your test device's serial in place of `emulator-5554`. Start the filter, then reproduce the failure once. To find a catalog read failure, use this command on macOS or Linux:

```sh
adb -s emulator-5554 logcat -T 1 -v brief | grep -F 'step=public_heads outcome=failed'
```

In PowerShell, use:

```powershell
adb -s emulator-5554 logcat -T 1 -v brief | Select-String -SimpleMatch 'step=public_heads outcome=failed'
```

Read `reason=` on the matching line:

| Reason | What to check |
| --- | --- |
| `read_denied` | The read was denied. Check the test account and what it should be allowed to read. Do not loosen rules to make the test pass. |
| `read_transient` | The read could not complete at that moment. Check that the local emulators are running and the test device has the port forwards from the build guide. |
| `read_invalid_wire` | The app rejected a catalog record's format. Reproduce with a sample record; this code does not identify the bad field. |

If there is no match, setup may have stopped at another step. No output is not proof the download succeeded. The older `BikePartSetup:W` filter does not match current caller tags. Share only the relevant `step=`, `outcome=`, and `reason=` text, not the whole device log or any shop data.
