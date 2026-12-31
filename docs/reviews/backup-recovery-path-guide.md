# Review: choose the right backup and recovery path

## Problem

The existing restore guide called the current archive format 2 and the
README implied a single Drive replacement flow. A managed-photo workspace
shows a different backup screen, and the current primary checkout model
requires a separate verified handoff or recovery. Following the old guide
could lead someone to expect a missing button or think a restored file
makes a new phone eligible to sell.

## What changed

[The new backup and recovery guide](../backup-and-recovery.md) describes the
actual controls by build/mode, distinguishes incomplete and verified backups,
explains managed restore preview without activation, and points primary
replacement to its own guide. The classic pages now clearly describe their
own scope, and the preview guide uses archive format 3. No runtime behavior,
data, permission, restore contract or backend configuration changes.

## How to review

Read the table, then compare the names against **More → Shop backups** on
an isolated sample installation. With managed photo sync enabled in a
properly configured synthetic workspace, check that **Download and validate**
leaves the shop unchanged. Do not try a restore or clear a functioning shop
to test these docs. A live primary replacement requires separate approval
and a verified recovery procedure.

Source review checked the actual backup route selection, Admin gate, Staging
visibility, string labels, managed capture/restore handlers, portable format
constant, schema policy, and Android data-extraction rules. Relative links
and Markdown whitespace were checked. No app code changed; no APK build,
Google account enrollment, Drive backup, physical phone replacement, live
restore or hosted deployment was attempted.

Reference: [Android Auto Backup exclusions](https://developer.android.com/identity/data/autobackup#include-exclude)
explains excluding device-specific state from system backup. BikePart's own
portable business backup and authority recovery are separate from Android
cloud backup and device transfer.
