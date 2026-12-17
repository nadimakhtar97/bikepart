# Run the Functions unit check on Windows

The setup guide previously showed PowerShell commands for the Android build but
did not say where to run the Bash check for Functions. On Windows, open Git Bash
in a clean BikePart checkout and use the pinned Node version. WSL is an
alternative, but it needs its own Linux checkout and Node installation.

To review, follow [the Windows Functions check](../../SETUP.md#functions-unit-checks-on-windows).
The test reports how many tests passed and failed. This is a local check only:
it does not need a Firebase key, run the emulators, or deploy to Staging.

The command and Node version are checked against the repository's CI workflow
and helper. The documentation does not claim a fresh Windows, device or cloud
run. See [Microsoft's WSL file guidance](https://learn.microsoft.com/en-us/windows/wsl/filesystems)
for why separate checkouts are suggested.
