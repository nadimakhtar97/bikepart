# Check that the release contains the fix you expect

A release PR can pass all its checks while a required fix is still only in
`develop`. The [release guide](../releases.md#check-the-exact-candidate-before-tagging)
now shows how to check the fix against `main` and tie the signed test build
to the commit that will be tagged.

Try the read-only commands against a known fix. For example, the app-update
retry change in #119 reached develop after #120 updated main. The commands
should distinguish those two commits. A squash or cherry-pick may change
the SHA, so check the actual change on main if needed.

Checked the branch comparison, Git ancestry check, links, whitespace and
release workflow conditions. No signed build, device test, tag or publication
was performed for this documentation change.
