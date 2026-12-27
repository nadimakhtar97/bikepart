# BikePart skill routing

Start with the root [AGENTS.md](../../AGENTS.md) and the relevant source and tests.
BikePart does not require project-local skills. If your environment provides a
relevant skill, use it as a supplement; it does not expand the task or authorize
external actions.

| Work | Start with |
| --- | --- |
| Implement or verify an approved change | [Domain guidance](domain.md) and [build and verification rules](../../AGENTS.md#build-and-verify) |
| Break down or delegate a multi-step coding task | [Coding handoff](coding-handoff.md) |
| Review changes or prepare an authorized PR | [Code review rules](../../AGENTS.md#code-review-rules) and [Git and handoff](../../AGENTS.md#git-and-handoff) |
| Build Android or run device tests | [Build setup](../../SETUP.md) and [device tests](../../SETUP.md#device-tests) |
| Change Compose UI | [BikePart UI guidelines](../ui-guidelines.md) |
| Change Room, checkout, or Firebase sync | [Schema history](../../app/schemas/README.md), [domain guidance](domain.md), [backend runbook](../../functions/README.md), and [Firestore emulator checks](../../tools/firestore/README.md) |
| Manage issues or verify a release candidate | [Issue tracker guidance](issue-tracker.md) and [release procedure](../releases.md) |
