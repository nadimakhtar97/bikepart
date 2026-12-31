# How BikePart sync works

The [primary checkout guide](primary-checkout.md) explains the current design in
simple terms. Room is the only database the screens read. Firebase carries
validated changes between phones; it is not a second local database.

## Contents

- [What sync changes](#what-sync-changes)
- [Using Sync status day to day](#using-sync-status-day-to-day)
- [Glossary](#glossary)
- [If this phone cannot confirm live sync](#if-this-phone-cannot-confirm-live-sync)

## What sync changes

**Descriptive edits:** a permitted edit to a product name, category, attribute,
fitment or location saves its immutable operation ID and edit stamp in Room.
A Cloud Function checks access, dependencies and edit order. The accepted
numbered commit travels to other phones, which apply it and the cursor in one
Room transaction. Independent fields can merge, but clocks are not proof of
real-world order. Pending work remains visible; retry does not restamp it.

**Stock and cash:** there is one designated primary phone. It holds full verified
stock and is the sole stock writer. It can sell while actually offline. Other
authorized phones can send an online request to it; they wait for the verified
receipt. No secondary offline checkout or independent stock correction.
The old manual allocation system and direct checkout path are retired.

**Private data:** account permission controls private cost, customer contact
and receipt history. The managed photo system is independent; images travel
through authorized managed provider access, not public catalog commits.

**Fresh setup and recovery:** a verified complete, bounded and resumable copy
opens only after identity and evidence checks. The primary authority must be
enrolled and activated separately. A backup copy never grants checkout authority.
See [fresh phone setup](fresh-phone-setup.md) and [replacement](primary-checkout.md#phone-replacement-and-loss).

## Using Sync status day to day

Open **More → Sync status** when you need to understand why work has not
finished. Normal sync runs automatically without a manual start or publish
button. In the enabled primary runtime, an Admin or a member permitted to sell,
edit products, receive or correct stock can open this screen. Some cards and
setup actions are restricted to Admin. If the build shows **Primary checkout
not activated**, shared stock changes and checkout remain locked. See the
[rollout gates](live-rollout.md); do not try to bypass them.

### Read the connection and product edits

| What you see | What it means | What to do |
| --- | --- | --- |
| **Live sync: Active** or **Product edit uploads: Set up** | Connection/enrollment is confirmed, not delivery of a particular edit. | Check the specific change on the other phone. |
| **Saved here, not sent** | The edit is held locally. | Leave it saved; wait for verification and the required conditions. |
| **Queued to send** | Work is waiting to be sent. | Reconnect and let automatic sync run. |
| **Awaiting server result** | The server has not yet confirmed the outcome here. | Wait; do not submit the same edit again. |
| **Rejected by server** | The shared shop has not accepted the edit. | Ask an Admin to compare the saved change and shared shop before editing again. |
| **Rechecking access** | A previously verified workspace is being rechecked. | Previously permitted local work may continue only for the same verified access; new online checkout and remote changes wait. This is not an offline checkout grant. |

The **Product edits** counts are displayed for Admin and members with Edit
products permission. **Photo sync** is a separate Admin card; a photo delay or
storage warning is not evidence that a stock change failed.

### Read checkout and inventory requests

In **Checkout & inventory requests**, **Your requests** shows this member's
requests on this installation. On the currently verified, unblocked primary,
**Received on this primary phone** also shows the relevant incoming status.
Counts cover the matching local requests; the recent lists are bounded.

| Request status | What it means | What to do |
| --- | --- | --- |
| **Waiting** | Saved but not sent, an earlier submission is being checked, or the primary has not claimed it. | Keep the original request/draft; reconnect or wake the primary when possible. |
| **Processing** | The primary claimed it or its local result is syncing; a confirmed secondary checkout may still be retrieving its receipt. | Wait for verified confirmation. Do not take a waiting status as a receipt or create another sale. |
| **Confirmed** | The request result is confirmed (for a secondary checkout, the verified receipt has also been applied locally). | Check the original receipt or stock history. |
| **Needs review** | It was rejected or the outcome requires review, for example after primary loss. | Follow the specific status; review payment and physical goods with the Admin. Do not assume it is safe to re-sell. |
| **Cancelled** | The original request was cancelled. | Review the cart or product before making a new request. |

**Cancel request** is available only for an eligible outgoing request that is
unsent or known pending. Remote cancellation needs verified access and a
confirmation; it is not available after the primary has claimed the request or
while the outcome is uncertain. The primary automatically processes authorized
requests; the Owner does not manually approve every sale.

For example: there are 10 brake pads. A secondary sends a request to sell two
while the primary is unreachable. It must show waiting without a completed
receipt or local stock deduction. Reconnect the primary; after the original
request is confirmed, the stock becomes eight and the secondary can recover the
same receipt. Do not ring up a second sale just because the first is waiting.

### Primary phone setup and recovery are separate actions

**Primary checkout phone** describes device authority, not just connectivity.
Follow the [checkout guide](primary-checkout.md) and the separate
[Staging acceptance drills](primary-connected-staging-drills.md) in an approved
test shop. These controls are not normal sync controls:

1. On the intended online phone, an eligible member uses **Register this phone**
   and **Copy phone code**. Registration does not grant checkout authority.
2. Admin enters the registered code in **Selected phone code** (or chooses
   **Use this phone** for the eligible current installation), selects **Select
   primary phone** and confirms. Selection is only possible if no primary is
   configured or the previous one is confirmed retired.
3. The selected phone's authorized cashier uses **Activate this phone** when
   available after required verified stock/setup checks. **Primary phone ready**
   indicates local authority. **Secondary phone** cannot sell independently
   offline. **Refresh primary status** checks the status; it does not start
   syncing a new copy or promote a phone by itself.
4. Admin uses **Replace primary phone** only for a planned handoff, keeps the
   old phone online and waits for **Old primary phone closed**. If the phone is
   lost, follow the [step-by-step lost-phone recovery](primary-checkout.md#permanent-loss-or-wipe-admin).
   A disconnected device cannot be disabled remotely: physically retire it and
   reconcile all stock before selecting a new primary. Never clear app data,
   invent receipts or restore a backup to skip these checks.

## Glossary

- **Dataset:** the shop's record identity.
- **Live epoch:** the current catalog generation.
- **Authority epoch:** the active primary device generation.
- **Operation ID:** stable retry identity.
- **Sequence:** primary stock journal order.
- **Cursor:** last verified applied page.

These are distinct. Android's [offline-first architecture guidance](https://developer.android.com/topic/architecture/data-layer/offline-first)
also separates local persistence from asynchronous delivery. BikePart adds its
own stricter, single-primary rule for stock and checkout; an ordinary offline
queue is not permission to sell the same stock independently.

Read [wire contract](live-protocol.md), [table coverage](table-coverage.md) and
[rollout](live-rollout.md). Hosted Staging/Production is not activated by this guide.

## If this phone cannot confirm live sync

An active shop in Firestore is not proof that this phone has the same records.
1. Open **More → Google account**, confirm the approved account, tap **Refresh shop access**, and retry setup if necessary. Verify the intended Firebase project and shop.
2. Admin may privately compare the `datasetId` in the phone's existing [local backup ZIP](../local-backup.md) `manifest.json` with the read-only marker `shops/{shopId}/sync/live`. A matching dataset is necessary, not sufficient: the current live epoch, verified access and separate primary authority also matter. Never upload the backup for this check.
3. If the IDs differ, stop. Don't edit either ID, clear pending work, or restore blindly. Follow [fresh-phone setup](fresh-phone-setup.md) and the separate [primary recovery guide](primary-checkout.md#phone-replacement-and-loss). A photo warning is a separate issue.
