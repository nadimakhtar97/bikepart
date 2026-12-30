# Check the Staging bootstrap key path before dry run

The [operator guide](../sync/staging-bootstrap.md#hosted-operator-procedure-after-separate-approval) now validates quoted and unquoted file paths and stops on missing file/directory/blank input before the Node dry run. Existence is not credential authorization. Original PR tested synthetic path cases; no hosted operation was performed.
