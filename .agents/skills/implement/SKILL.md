---
name: implement
description: "Implement one approved BikePart ticket in an isolated worktree."
disable-model-invocation: true
---

Read the root AGENTS.md and docs/agents/coding-handoff.md. Resolve the ticket,
confirm its acceptance criteria and blockers, and check the worktree and base
against the handoff. If the ticket or scope is ambiguous, ask before editing.

Read nearby implementation and tests. Add targeted regression coverage where
practical, implement the smallest change, and run the relevant BikePart checks
from AGENTS.md. Review the diff and report exact commands, results, and gaps.

Don't commit, push, open a PR, or alter issue state just because this skill was
invoked. Follow the user’s authorization and the repository’s branch rules.
