# Hermes → Codex coding handoff

Hermes owns planning, research, and Kanban. Codex implements one approved coding
ticket. A `ready-for-agent` label, a plan, or an imported card is not authorization
to start work or close an issue.

## Before dispatch

- Check actual blockers and verify the repository and base commit. Use GitHub
  Issues for the ticket/spec. When a Hermes board tracks that work, link the
  GitHub issue and update execution status on the board; don't create a duplicate
  issue or treat an old plan or verification artifact as current state.
- Start in a dedicated worktree from the current `develop` commit on a
  `feature/` or `bugfix/` branch; keep existing user changes intact. If a test
  device or emulator is shared, run device checks serially with synthetic data.
- Pass the ticket link/title, expected behavior, acceptance criteria, non-goals,
  relevant ADRs, workspace path, base SHA, and exact verification commands.
  Allow only actions needed for the ticket. No production credentials, live
  data, release, deployment, issue closure, or merge access is needed.

## What Codex returns

- Branch/base SHA and changed files; what changed and why.
- Exact commands and results, including before/after regression evidence when
  available. Distinguish skipped, blocked, and not run from passed.
- Remaining risks, any device verification still needed, and a synthetic
  screenshot for meaningful UI changes when available.

Hermes records the result for review. Commit, push, or open a PR only if the
request authorizes that action, and target `develop`. Use a plain issue reference
in the PR since `develop` is not the default branch. The maintainer decides
whether to merge, close the tracker item, or authorize a release or deployment.
For multi-ticket work, dispatch one approved slice at a time unless the
maintainer explicitly approves a parallel plan and isolated resources.
