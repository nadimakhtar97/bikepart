---
name: implement-spec
description: "Sequence approved BikePart implementation tickets without merging or closing them automatically."
disable-model-invocation: true
---

Read the root AGENTS.md and docs/agents/coding-handoff.md. Read the spec and the
linked tickets, verify their blockers, and identify the smallest approved slice
with verifiable acceptance criteria. A dependency being closed does not
authorize dispatch of a downstream ticket.

- Use the `implement` skill for the approved slice. Default to serialized
  implementation; parallel work requires explicit approval and independent
  worktrees/resources.
- Report the branch, evidence, open dependencies, and the next proposed slice.
  A PR to `develop` is opened only when authorized. Link the ticket without
  promising automatic closure.
- Do not reset a shared checkout, merge branches, remove other worktrees, close
  issues, or touch production as part of this skill.
