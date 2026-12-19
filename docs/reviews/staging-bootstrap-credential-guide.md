# Review: Check the Staging bootstrap key before the dry run

The bootstrap stopped with `reason=credential` when PowerShell could not
find the key file. The prompt ended in a colon, which looked like another
error instead of a request for the file path.

The [operator guide](../sync/staging-bootstrap.md#hosted-operator-procedure-after-separate-approval)
now shows what to paste and how to check that PowerShell sees the file
before running Node. A file that exists is not necessarily an authorized
key. The guide keeps the dry-run and apply steps separate.

To try the path check, use a disposable local file with spaces in its name,
paste its quoted path, and expect `True`. A blank input or an absent file
should give `False`. Stop there: do not use the dummy file in the dry run.

The bootstrap command and cloud settings are unchanged. The check is based on
[PowerShell Test-Path](https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.management/test-path?view=powershell-7.5).

Checked the quoted and unquoted file, missing file, blank input and directory
cases with PowerShell 7.5.4 on Linux. The Windows dialog and hosted bootstrap
were not run.
