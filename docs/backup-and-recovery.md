# Which backup or recovery workflow should I use?

BikePart has three different jobs that can sound like the same thing:

- **Live sync:** Firebase sends verified business changes between phones.
- **Backup:** a saved copy of business records and required photos at a
  particular time. A later sale is not automatically part of an older backup.
- **Primary phone recovery:** the Admin safely transfers the single stock
  authority. A backup or an Android phone transfer is not permission to sell.

Use the following guide before choosing a restore operation.

## Find the right screen

An Admin opens **More → Shop backups**. The available controls depend on the
build and the shop's photo-storage mode. The connected managed-photo shop uses
the **Portable backup** screen when managed photo sync is enabled. Otherwise
the app shows **Shop backups** with **Local backup**; the classic **Google
Drive backup** section is hidden in Staging builds. Do not enable a hosted
feature or change the shop's storage mode merely to expose a backup button.

| Goal | Use | What success means |
| --- | --- | --- |
| Keep a separate file | Local backup → Capture local backup → Save a copy… (where available) | A ZIP at the captured revision, not proof of a verified Drive backup. |
| Make a classic Drive backup | Google Drive backup → Connect or repair Drive → Back up now (where available) | Verified capture in the selected account/folder. |
| Keep a managed portable backup | Portable backup → Create portable backup | All required business and photo objects verified in a separate approved backup account. |
| Inspect a managed backup | Validate a backup restore → List completed backups → Download and validate | Isolated preview, current shop unchanged. |
| Set up another phone on the living shop | [Fresh-phone setup](sync/fresh-phone-setup.md) | Verified current server data allowed for that account; no copied unfinished drafts or checkout authority. |
| Replace a primary checkout phone | [Primary checkout replacement/recovery](sync/primary-checkout.md#phone-replacement-and-loss) | Verified authority handoff or loss recovery, not simply a restored file. |

## Managed portable backup: create and validate

This workflow is available for a verified Admin with a ready managed-photo
workspace and the required backend/account configuration. It is distinct from
the account that hosts ordinary product photos.

1. In **Portable backup**, choose an enabled **Backup storage account**.
   If needed, use **Connect separate backup account** and grant access only
   to the intended account. **Refresh storage accounts** reloads the available
   accounts. Confirm that this is a private backup account, not a public folder.
2. Save all pending editor changes and allow the managed photo edits and
   metadata to sync. Tap **Create portable backup**, review the confirmation
   and proceed. The capture includes private business records; keep it private.
3. Wait for **Portable backup complete. All required objects verified.**
   A progress count, incomplete capture or a paused transfer is not a completed
   backup. If a photo is missing, wait for photo sync. **Pause transfer** and
   **Resume backup** preserve a saved incomplete capture; cancelling an incomplete
   capture requires confirmation and is not deletion of completed backups.
4. Under **Validate a backup restore**, tap **List completed backups**. Select
   the expected capture date with **Download and validate**. Use **Next batch**
   if needed. A successful preview reports product count and revision and says
   the current shop is unchanged. **Dismiss preview** leaves it unchanged.

There is **no live shop replacement button in this managed preview**. A
separate approved recovery is required. Do not treat the preview's verified
message as a completed recovery or a new primary activation. A backup captured
before a later unsynced sale cannot recreate that sale.

## Classic local/Drive recovery: separate from primary authority

The classic screen has a different [Drive restore preview](restore-preview.md)
and a separately confirmed local [replacement workflow](safe-restore.md).
Those documents describe local replacement and its safety copy, not the
strict-primary handoff. Do not use the legacy replacement controls to recover
the live shared shop in place of the primary recovery workflow. The
[active backup-writer phone](active-phone-replacement.md) controls classic
Drive publication only, not who can sell.

For a lost/wiped primary, the Admin must follow the primary recovery process,
review missing receipts or unresolved requests, and reconcile the physical
stock before activating a replacement. Preserve original backups and don't
clear a functioning old primary until its retirement has been verified.
Copying the phone's Android data is not a safe substitute: the app excludes
raw databases from Android cloud backup and device transfer. Device-specific
authority evidence is not part of the portable business backup.

## Know what was verified

Current portable archives use **format 3** and the exact matching Room schema
identity (pre-release Room version 1); older test archives can be incompatible
even if their Room version is also 1. See [local archive format](local-backup.md)
and [schema policy](../app/schemas/README.md).

Before any real recovery, rehearse with sample data on an isolated test
installation and the matching backend. Check saved stock, receipts, drafts
and photos against the captured revision. A completed backup or a valid
preview does not prove that a lost primary can be safely replaced. Physical
phone/hosted recovery tests and activation are separate acceptance steps.
