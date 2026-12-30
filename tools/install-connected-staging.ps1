param([switch]$DryRun, [switch]$PrimaryCheckout)

$ErrorActionPreference = 'Stop'
$dir = "$HOME/.android/bikepart-staging"
$previousStore = $env:BIKEPART_STAGING_STORE
$previousPassword = $env:BIKEPART_STAGING_PASSWORD
Push-Location "$PSScriptRoot/.."
try {
    if (-not $previousStore -and -not $previousPassword) {
        $env:BIKEPART_STAGING_STORE = "$dir/staging.p12"
        $env:BIKEPART_STAGING_PASSWORD = [Net.NetworkCredential]::new('', (Import-Clixml "$dir/password.xml")).Password
    }
    if (-not $env:BIKEPART_STAGING_STORE -or -not $env:BIKEPART_STAGING_PASSWORD) {
        throw 'Set both Staging signing variables or leave both unset. See docs/sync/connected-staging.md.'
    }
    $options = @()
    if ($PrimaryCheckout) { $options += '-PprimaryCheckoutStaging=true' }
    if ($DryRun) { $options += '--dry-run' }
    .\gradlew.bat --no-configuration-cache -PconnectedStaging=true :app:installStaging @options
    if ($LASTEXITCODE) { exit $LASTEXITCODE }
} finally {
    $env:BIKEPART_STAGING_STORE = $previousStore
    $env:BIKEPART_STAGING_PASSWORD = $previousPassword
    Pop-Location
}
