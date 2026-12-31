# Troubleshoot Connected Staging setup without resetting data

A phone can pass Google sign-in and still show **Shop setup isn't ready**.
The setup may be blocked by the wrong build, a missing or mismatched backend,
or an incompatible old test-shop baseline. Retrying repeatedly cannot resolve
these prerequisites.

The [fresh-phone guide](../sync/fresh-phone-setup.md#connected-staging-if-retry-setup-keeps-failing)
now checks those possibilities in that order. It also explains what the safe
Logcat fields mean and what they do **not** establish. The Connected Staging
installer guide links to this checklist. The Debug test path now links to the
explicit primary emulator opt-in rather than the ordinary Debug build.

For comparison, [Android's Logcat command guide](https://developer.android.com/tools/logcat)
explains the command-line capture format, and the
[Firebase CLI reference](https://firebase.google.com/docs/cli)
explains how explicit project targeting avoids operating on the wrong project.
The app-specific table follows the repository's closed diagnostic vocabulary.

## Try it

On a separately authorized synthetic test setup, check the chosen installer
and reproduce a failed setup once while running the safe filtered Logcat
command. The output contains only fixed step, outcome and reason codes. Find
that step in the guide; check the prerequisite instead of deleting data.
The documented `functions:list` command is read-only; it cannot activate checkout.

## Verification

- Source checked: setup downloader runtime guard, setup stage vocabulary,
  empty first-primary baseline, primary callable exports and separate Staging
  rollout/installer paths.
- Relative Markdown links, internal section anchors, Linux filter against
  synthetic log samples, and Firebase CLI `functions:list --help` checked.
- PowerShell form reviewed against the equivalent filter; no PowerShell
  runtime, app/device test, hosted listing, reset or deployment was run.
  Documentation only; the app and server are unchanged.
