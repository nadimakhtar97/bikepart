# Exercises installer entry points with a fake Gradle wrapper, never a device.
$ErrorActionPreference = 'Stop'
$repo = Resolve-Path "$PSScriptRoot/../.."
$fixture = Join-Path ([IO.Path]::GetTempPath()) ("bikepart-install-test-" + [guid]::NewGuid())
$fixtureTools = Join-Path $fixture 'tools'
$previousStore = $env:BIKEPART_STAGING_STORE
$previousPassword = $env:BIKEPART_STAGING_PASSWORD
try {
    New-Item -ItemType Directory -Path $fixtureTools -Force | Out-Null
    Copy-Item "$repo/tools/install-connected-staging.ps1" $fixtureTools
    $primary = "$repo/tools/install-primary-connected-staging.ps1"
    if (Test-Path $primary) { Copy-Item $primary $fixtureTools }
    Set-Content -LiteralPath "$fixture/gradlew.bat" -Value '@echo off', 'echo %*', 'exit /b 0' -Encoding ascii
    $env:BIKEPART_STAGING_STORE = 'synthetic-test-store'
    $env:BIKEPART_STAGING_PASSWORD = 'synthetic-test-password'
    function Assert-Arguments($script, $expected, $dryRun) {
        $arguments = @('-NoProfile', '-NonInteractive', '-File', "$fixtureTools/$script")
        if ($dryRun) { $arguments += '-DryRun' }
        $actual = & powershell.exe @arguments 2>&1
        if ($LASTEXITCODE -ne 0 -or ($actual -join ' ').Trim() -ne $expected) {
            throw "Unexpected installer arguments for ${script}: $actual"
        }
    }
    $base = '--no-configuration-cache -PconnectedStaging=true :app:installStaging'
    Assert-Arguments 'install-connected-staging.ps1' $base $false
    Assert-Arguments 'install-connected-staging.ps1' "$base --dry-run" $true
    if (!(Test-Path $primary)) { throw 'Primary Connected Staging installer is missing' }
    Assert-Arguments 'install-primary-connected-staging.ps1' "$base -PprimaryCheckoutStaging=true" $false
    Assert-Arguments 'install-primary-connected-staging.ps1' "$base -PprimaryCheckoutStaging=true --dry-run" $true
    foreach ($name in @('Install Connected Staging', 'Install Primary Connected Staging')) {
        [xml]$config = Get-Content -LiteralPath "$repo/.run/$name.run.xml" -Raw
        $scriptPath = $config.component.configuration.option | Where-Object name -eq 'SCRIPT_PATH'
        $expectedScript = if ($name -eq 'Install Primary Connected Staging') {
            '$PROJECT_DIR$/tools/install-primary-connected-staging.ps1'
        } else { '$PROJECT_DIR$/tools/install-connected-staging.ps1' }
        if ($scriptPath.value -ne $expectedScript) { throw "Wrong run configuration path for $name" }
    }
    Set-Content -LiteralPath "$fixture/gradlew.bat" -Value '@echo off', 'exit /b 17' -Encoding ascii
    foreach ($script in @('install-connected-staging.ps1', 'install-primary-connected-staging.ps1')) {
        & powershell.exe -NoProfile -NonInteractive -File "$fixtureTools/$script"
        if ($LASTEXITCODE -ne 17) { throw "Gradle failure was not preserved by $script" }
    }
    Write-Host 'PASS: both run configurations, four argument sets and two failure exits.'
} finally {
    $env:BIKEPART_STAGING_STORE = $previousStore
    $env:BIKEPART_STAGING_PASSWORD = $previousPassword
    foreach ($file in @("$fixtureTools/install-connected-staging.ps1", "$fixtureTools/install-primary-connected-staging.ps1", "$fixture/gradlew.bat")) {
        if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file }
    }
    if (Test-Path -LiteralPath $fixtureTools) { Remove-Item -LiteralPath $fixtureTools }
    if (Test-Path -LiteralPath $fixture) { Remove-Item -LiteralPath $fixture }
}
