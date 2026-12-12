# Catch unreadable update details before publishing

BikePart reads `update.json` to decide which releases to offer on a phone. The
publisher used to accept a file size such as `15.0` for a 15-byte file, but the
app only accepts an integer. It also accepted version labels that were too long
for the app or contained control characters such as a newline. A release with
those details could be published and then skipped by the app.

The publisher now rejects those values before it contacts GitHub. A file size
of `15` is still valid for a 15-byte file; `15.0` is rejected. Version labels
use the same length limit as the app: a maximum of 100 UTF-16 units (100
ordinary letters or 50 copies of an emoji such as 😀). The release file format,
APK, signing, and draft-first publication steps are unchanged. See the
[Android reader](../../app/src/main/java/com/nadim/bikepart/updates/AppUpdater.kt)
and [GitHub's draft release guidance](https://docs.github.com/en/repositories/releasing-projects-on-github/managing-releases-in-a-repository).

To try it safely, run `python3 tools/release/test_publish.py` from the repo
root. It uses tiny sample files and a stand-in for GitHub. Before the fix, all
six bad examples reached the fake draft-creation step. After the fix, all five
tests pass, including the existing checks for successful publication and a
corrupt upload staying a draft. No APK was built and no live release was
created or edited.
