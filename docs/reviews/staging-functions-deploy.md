# Review: tell a Staging deploy failure from image cleanup

**Before:** A first deploy could finish setting up old-image cleanup while
several Functions failed. The setup guide did not explain those separate
messages or when retrying was appropriate.

**After:** The [troubleshooting guide](../sync/staging-functions-deploy.md)
explains the one-time retry for Eventarc's first-use permission error, when to
stop, and how to check what actually deployed.

**How to try it:** Read the guide against sample output that says both
`Configured cleanup policy` and `Failed to create function`. The expected
result is not “deployed.” Check the error before deciding whether to retry.

**Verification:** Checked the guide links, codebase, region, and
Staging-only commands against the repository and the linked vendor docs.
No deploy, IAM change, backend test, or device test was performed.
