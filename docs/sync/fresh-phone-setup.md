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

## If you are testing a setup fix

Use [Debug with local Firebase emulators](../../SETUP.md#clean-checkout-and-pull-request-checks) and synthetic data. Debug never uses the hosted shop. Offline Staging cannot download; Release omits these Timber diagnostics.

Choose the test serial from `adb devices`, start the filter, then reproduce once:

```sh
adb -s emulator-5554 logcat -T 1 -v brief | grep -F 'step=public_heads outcome=failed'
```
```powershell
adb -s emulator-5554 logcat -T 1 -v brief | Select-String -SimpleMatch 'step=public_heads outcome=failed'
```

| Reason | What to check |
| --- | --- |
| `read_denied` | Approved test member, exact project and rules. Never loosen access just to pass a test. |
| `read_transient` | Emulator processes, network and documented port forwards. |
| `read_invalid_wire` | A synthetic record failed the expected wire format; reproduce with a safe fixture. |

Other stages have different fixed reason codes. This filter alone is not proof of successful setup. Share only `step=`, `outcome=`, `reason=`; never the full log or account/shop data.
