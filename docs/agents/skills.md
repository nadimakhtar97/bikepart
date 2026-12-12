# BikePart skill routing

Use the root [AGENTS.md](../../AGENTS.md) and relevant source/tests first. A skill
is a recipe, not permission to expand scope or perform an external action.

| Work | Start with |
| --- | --- |
| Implement one approved ticket | [implement](../../.agents/skills/implement/SKILL.md); [tdd](../../.agents/skills/tdd/SKILL.md) for a regression |
| Break down a multi-ticket spec | [implement-spec](../../.agents/skills/implement-spec/SKILL.md) and the [Hermes handoff](coding-handoff.md) |
| Review or prepare a PR | [code-review](../../.agents/skills/code-review/SKILL.md), then [pr](../../.agents/skills/pr/SKILL.md) for an authorized PR |
| Android build, logs, or device checks | [android-cli](../../.agents/skills/android-cli/SKILL.md), [SETUP.md](../../SETUP.md) |
| Compose UI | [BikePart UI guidelines](../ui-guidelines.md) first; [material-design-3](../../.agents/skills/material-design-3/SKILL.md) only for platform reference |
| Room, checkout, or Firebase sync | [Schema history](../../app/schemas/README.md), [backend runbook](../../functions/README.md), and [Firestore emulator tests](../../tools/firestore/README.md) |

Specialized platform recipes not used in the current phone app are kept under
[optional references](../../tools/agent-skills/optional/), outside the automatic
skill directory. Open them explicitly only when the ticket needs them. Keep
app-specific and shared policy here rather than duplicating it in tool-specific
copies of a skill. When refreshing vendored references, preserve credits and
record the upstream source URL and exact commit or release in the update PR;
don't guess the provenance of older snapshots.
