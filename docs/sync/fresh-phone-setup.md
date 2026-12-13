# Setting up a fresh phone (plain English)

BikePart has **one** shop. There is no shop picker, no “create new shop”, and no
“switch shop” anywhere in the app. This note explains what happens on a new or
reset phone, and what to do when setup cannot finish.

## What you see

After you sign in with an approved shop account (Admin, Owner, or Staff with a
granted membership), the app checks this phone before opening the shop:

- **“Set up this phone”** — a fresh install, or a phone whose app data was
  cleared. BikePart downloads the existing shop (products, stock counts, and
  receipts your account may read) into a separate staging copy, checks it, and
  only then opens the shop. Checkout and stock/product changes stay locked
  until this finishes.
- **“Shop ready. Unfinished carts were not restored.”** — setup finished.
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

An already-set-up phone that matches the shop opens normally, including
offline, and resumes sync on reconnect — exactly as before.

## What setup does and does not restore

Setup restores the verified shop’s catalog, stock balances, confirmed stock
movements (arrivals/corrections history), and receipts your account is allowed
to read. It does **not** restore unfinished carts, and it does not make this
phone the backup phone or give it offline-checkout stock — those remain
separate steps (see [restore preview](restore-preview.md) and
[active phone replacement](active-phone-replacement.md)). Live sync is not a
backup: keep automatic backups on, and use a verified Drive restore point if
setup cannot load complete data.

## If setup keeps failing

1. Confirm you signed in with the shop’s Google account (the Admin can check
   membership under **More → Google account**).
2. Reconnect the phone and tap **Retry setup**. Retrying is safe: an
   interrupted download never opens a partial shop and never duplicates
   records.
3. If it still fails, ask the shop owner/admin. They can restore from the
   last verified Drive backup point instead — that path is separate from
   setup and is described in [restore preview](restore-preview.md).
4. Never delete app data on a phone that shows “This phone has unsynced
   changes” until the owner has reviewed what is only on that phone.
