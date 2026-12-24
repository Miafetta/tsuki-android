#Requires -Version 7.0
<#
.SYNOPSIS
Runs the Tsuki instrumentation suite on one dedicated test device and writes a checked summary.

.DESCRIPTION
Use -WhatIf to inspect the plan without accessing a device or creating files. The default installation uses
the maintainer's local signing chain. -SkipInstall reuses installed packages and does not isolate existing data.
Only explicitly requested widget-editor-save and widget-editor-change may save an existing binding.
Run web-login-kill immediately followed by web-login-after-kill. Keep the device unlocked and the screen on.

.PARAMETER Scenarios
Catalog names or their exact instrumentation equivalents (for example redesignV4=reminders).

.PARAMETER RestoreRelease
Signed APK to reinstall and verify on the same device, even if a later test step fails.
#>
[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidateNotNullOrEmpty()][string]$Serial,
    [ValidateNotNullOrEmpty()][string[]]$Scenarios = @('render', 'appUi', 'lifecycle', 'read-lifecycle',
        'session-restore', 'widget-editor', 'widget-navigation', 'top-refresh', 'errors', 'menu', 'dock',
        'widget-tabs', 'page-swipe', 'reminders'),
    [ValidateNotNullOrEmpty()][string]$OutputDirectory,
    [switch]$SkipInstall,
    [ValidateNotNullOrEmpty()][string]$RestoreRelease,
    [switch]$PullArtifacts,
    [ValidateRange(1,1440)][int]$TimeoutMinutes = 30
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'DeviceTestTools.ps1')
$projectRoot = Split-Path -Parent $PSScriptRoot
$package = 'cafe.miafetta.tsuki'
$runner = "$package.test/$package.widget.WidgetRenderInstrumentation"
$serialPattern = '\A[A-Za-z0-9\[][A-Za-z0-9_.:\[\]-]{0,254}\z'
if ($Serial -and $Serial -cnotmatch $serialPattern) { throw 'Invalid device serial' }
if (!$OutputDirectory) { $OutputDirectory = Join-Path $projectRoot "build/verification/device-$(Get-Date -Format yyyyMMdd-HHmmss-fff)" }
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory, (Get-Location).Path)
if ($RestoreRelease) { $RestoreRelease = [IO.Path]::GetFullPath($RestoreRelease, (Get-Location).Path) }

$catalog = [ordered]@{ render = @(); appUi = @('appUi','true'); lifecycle = @('lifecycle','true') }
foreach ($name in @('read-lifecycle', 'session-restore', 'widget-editor', 'widget-editor-save', 'widget-editor-change',
    'widget-navigation', 'top-refresh', 'errors', 'errors-before', 'menu', 'page-swipe', 'dock', 'widget-tabs', 'reminders',
    'web-login', 'web-login-kill', 'web-login-after-kill')) {
    $catalog[$name] = @('redesignV4', $name)
}
$seen = [Collections.Generic.HashSet[string]]::new()
$plan = @(foreach ($inputName in $Scenarios) {
    $name = $catalog.Keys | Where-Object { $_ -ceq $inputName -or ($catalog[$_] -join '=') -ceq $inputName }
    if (!$name -or !$inputName) { throw 'Unknown scenario or unsupported instrumentation arguments' }
    $key = if ($name -ceq 'errors-before') { 'errors' } else { $name }
    if (!$seen.Add($key)) { throw "Duplicate scenario: $name" }
    $name
})
if (!$plan.Count) { throw 'Select at least one scenario' }
$kill = [array]::IndexOf($plan, 'web-login-kill')
$after = [array]::IndexOf($plan, 'web-login-after-kill')
if (($kill -ge 0 -or $after -ge 0) -and ($kill -lt 0 -or $after -ne $kill + 1)) {
    throw 'web-login-kill must be followed immediately by web-login-after-kill'
}

function Get-InstrumentArguments([string]$Name, [string]$Proof) {
    $arguments = @('shell', 'am', 'instrument', '-w', '-r')
    if ($catalog[$Name].Count) { $arguments += @('-e') + $catalog[$Name] }
    if ($Name -eq 'web-login-after-kill') { $arguments += @('-e','webLoginProof',$Proof) }
    return $arguments + $runner
}

# A single approval covers the whole plan, including mandatory cleanup. WhatIf never starts a tool.
$preview = @("Output: $OutputDirectory", 'adb devices; select one online device and check get-state')
if (!$SkipInstall) { $preview += 'Gradle Debug build; Sign-Debug.ps1 debug and test; adb install -r' }
else { $preview += 'SkipInstall: reuse existing packages and data without isolation' }
if ($PullArtifacts) { $preview += 'adb shell touch unique marker' }
foreach ($name in $plan) { $preview += "adb $((Get-InstrumentArguments $name '<kill-proof>') -join ' ')" }
if ($PullArtifacts) { $preview += 'adb shell find; adb pull; remove marker' }
if ($RestoreRelease) { $preview += "aapt preflight, restore and verify $RestoreRelease via adb install -r and dumpsys" }
if (!$PSCmdlet.ShouldProcess("test device $Serial", ($preview -join [Environment]::NewLine))) { return }

# A fresh directory prevents stale signed packages, summaries or links under device-files from being reused.
if (Test-Path -LiteralPath $OutputDirectory) {
    $directory = Get-Item -LiteralPath $OutputDirectory -Force
    if (!$directory.PSIsContainer -or $directory.LinkType -or (Get-ChildItem -LiteralPath $OutputDirectory -Force)) {
        throw 'Use a new or empty output directory'
    }
}
$null = [IO.Directory]::CreateDirectory($OutputDirectory)
$artifactRoot = "/sdcard/Android/data/$package/files"
$runMarker = "/data/local/tmp/tsuki-$([guid]::NewGuid().ToString('N')).marker"
$adbPrefix = @()
$rows = [ordered]@{}
$steps = @()
if ($RestoreRelease) { $steps += 'preflight' }
$steps += 'device'
if (!$SkipInstall) { $steps += @('build','debug-install','test-install') }
if ($PullArtifacts) { $steps += 'marker' }
$steps += $plan
if ($PullArtifacts) { $steps += @('pull','cleanup') }
if ($RestoreRelease) { $steps += 'restore' }
foreach ($step in $steps) {
    $rows[$step] = [pscustomobject]@{ Scenario = $step; Status = 'NOT RUN'; Seconds = 0; Reason = 'Prerequisite not completed' }
}

function Invoke-DeviceStep([string]$Step, [scriptblock]$Action) {
    $row = $rows[$Step]
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $row.Status = 'FAIL'
    $row.Reason = 'Interrupted'
    try {
        & $Action
        if ($row.Reason -eq 'Interrupted') { $row.Status = 'PASS'; $row.Reason = 'OK' }
    } catch {
        $row.Status = 'FAIL'
        $row.Reason = $_.Exception.Message
    } finally {
        $row.Seconds = [int]$clock.Elapsed.TotalSeconds
    }
}

function Invoke-Scenario([string]$Name) {
    $entry = $rows[$Name]
    $arguments = Get-InstrumentArguments $Name $script:proof
    $result = Invoke-DeviceProcess $adb ($adbPrefix + $arguments) ($TimeoutMinutes * 60000)
    $text = $result.Text.Trim() -replace '\r\n', ([char]10)
    $log = Join-Path $OutputDirectory "$Name.log"
    Set-Content -LiteralPath $log -Encoding utf8 -Value @("> adb $($arguments -join ' ')", $text, $result.Errors)
    if ($result.TimedOut) { throw "Timed out after $TimeoutMinutes minutes; check for unfinished device work" }
    if ($result.Code -ne 0 -or $result.Errors.Trim()) { throw "adb instrumentation failed (exit $($result.Code)); see $Name.log" }
    if ($Name -eq 'web-login-kill') {
        $expected = '\AINSTRUMENTATION_STATUS: tsukiWebLoginKillReady=([0-9a-f]{32})\nINSTRUMENTATION_STATUS_CODE: 1\n' +
            'INSTRUMENTATION_RESULT: shortMsg=Process crashed\.\nINSTRUMENTATION_CODE: 0\z'
        if ($text -cnotmatch $expected) { throw 'Missing kill proof or unexpected termination' }
        $script:proof = $Matches[1]
        $entry.Status = 'PENDING'
        $entry.Reason = 'Waiting for recovery verification'
        return
    }
    $field = if ($Name -eq 'render') { 'stream' } else { 'result' }
    $expected = "\AINSTRUMENTATION_RESULT: $field=([^\n]+)\n+INSTRUMENTATION_CODE: -1\z"
    if ($text -cnotmatch $expected) {
        if ($text -cmatch '(?m)^INSTRUMENTATION_RESULT: failure=([^\n]+)') { throw $Matches[1] }
        throw "Unexpected instrumentation result; see $Name.log"
    }
    $detail = $Matches[1]
    if ($detail -match 'Process crashed|\bFAIL\b|INSTRUMENTATION_FAILED') { throw "Instrumentation failed; see $Name.log" }
    # Require the runner's own result markers: another scenario's PASS cannot establish crash recovery.
    $success = switch ($Name) {
        'web-login-after-kill' { '^PASS: killed session was present before launch;' }
        'render' { '^PASS [1-9][0-9]* native render cases$' }
        'appUi' { '^PASS [1-9][0-9]* native UI cases;' }
        default { '^PASS: \S' }
    }
    if ($detail -cmatch $success) { $entry.Status = 'PASS' }
    elseif ($Name -in @('widget-editor','widget-editor-change','widget-editor-save') -and $detail -cmatch '^SKIP: \S') {
        $entry.Status = 'SKIP'
    } else { throw "No explicit PASS or valid SKIP; see $Name.log" }
    $entry.Reason = $detail
}

$script:proof = $null
$script:release = $null
$script:adb = $null
try {
    if ($RestoreRelease) { Invoke-DeviceStep 'preflight' { $script:release = Read-RestoreTarget } }
    if (!$RestoreRelease -or $release) {
        Invoke-DeviceStep 'device' {
            $script:adb = Resolve-DeviceTool 'adb'
            $script:adbPrefix = @('-s', (Select-TestDevice))
        }
    }
    if ($rows.device.Status -eq 'PASS') {
        if (!$SkipInstall) {
            Invoke-DeviceStep 'build' { Invoke-DebugBuild }
            foreach ($kind in 'debug','test') {
                if ($rows.Values.Status -contains 'FAIL') { break }
                Invoke-DeviceStep "$kind-install" { Install-DebugPackage $kind }
            }
        }
        if ($PullArtifacts -and $rows.Values.Status -notcontains 'FAIL') {
            Invoke-DeviceStep 'marker' { $null = Invoke-Adb @('shell','touch',$runMarker) }
        }
        foreach ($name in $plan) {
            if ($rows.Values.Status -contains 'FAIL') { break }
            Invoke-DeviceStep $name { Invoke-Scenario $name }
            Write-Host "$name $($rows[$name].Status) $($rows[$name].Reason)"
        }
    }
} finally {
    if ($proof) {
        $killed = $rows['web-login-kill']
        if ($rows['web-login-after-kill'].Status -eq 'PASS') {
            $killed.Status = 'PASS'
            $killed.Reason = 'Expected process termination and recovery verified'
        } else {
            $killed.Status = 'FAIL'
            $killed.Reason = 'Process terminated but recovery was not verified'
        }
    }
    if ($PullArtifacts -and $rows.marker.Status -ne 'NOT RUN') {
        if ($rows.marker.Status -eq 'PASS') { Invoke-DeviceStep 'pull' { Copy-TestArtifacts } }
        Invoke-DeviceStep 'cleanup' { $null = Invoke-Adb @('shell','rm','-f',$runMarker) }
    }
    if ($release -and $rows.device.Status -eq 'PASS') {
        Invoke-DeviceStep 'restore' { Restore-TestRelease }
    }
    $table = @('| Scenario | Status | Seconds | Reason |', '| --- | --- | --- | --- |')
    foreach ($row in $rows.Values) {
        $reason = $row.Reason -replace '[\r\n|]', ' '
        $table += "| $($row.Scenario) | $($row.Status) | $($row.Seconds) | $reason |"
    }
    Set-Content -LiteralPath (Join-Path $OutputDirectory 'summary.md') -Encoding utf8 -Value $table
    Write-Host ($rows.Values | Format-Table -AutoSize -Wrap | Out-String)
}
if ($rows.Values.Status -contains 'FAIL' -or $rows.Values.Status -contains 'NOT RUN') { exit 1 }
exit 0
