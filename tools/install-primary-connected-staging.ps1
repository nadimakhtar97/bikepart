param([switch]$DryRun)

# Explicit opt-in; keep the ordinary Connected Staging shortcut unchanged.
& "$PSScriptRoot/install-connected-staging.ps1" -PrimaryCheckout -DryRun:$DryRun
exit $LASTEXITCODE
