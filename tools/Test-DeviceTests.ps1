#Requires -Version 7.0
# No SDK, device, build or credentials. In an isolated copy replace only the native boundary.
$ErrorActionPreference = 'Stop'
$root = Join-Path (Split-Path -Parent $PSScriptRoot) 'build/verification'
$workspace = Join-Path $root ("mock-device-" + [guid]::NewGuid().ToString('N'))
$tools = Join-Path $workspace 'tools'
$null = [IO.Directory]::CreateDirectory($tools)
$testScript = Join-Path $tools 'Run-DeviceTests.ps1'
$helper = Join-Path $tools 'DeviceTestTools.ps1'
$apk = Join-Path $workspace 'sample release.apk'
$mockProof = '0123456789abcdef0123456789abcdef'
$cases = 0

function Assert-DeviceTest([bool]$Ok, [string]$Message) {
    if (!$Ok) { throw $Message }
}

function Test-DevicePlan([string]$Case, [string[]]$Names, [string]$Pattern, [int]$Expected = 1,
    [switch]$Restore, [switch]$Pull, [switch]$Preview, [switch]$Install) {
    $script:cases++
    $out = Join-Path $workspace "result $cases"
    $calls = [Collections.Generic.List[string]]::new()
    $options = @{ Scenarios = $Names; OutputDirectory = $out; SkipInstall = !$Install; WhatIf = $Preview; PullArtifacts = $Pull }
    if ($Restore) { $options.RestoreRelease = $apk }
    if ($Case -eq 'selected') { $options.Serial = 'mock-device' }
    if ($Case -eq 'wrong-serial') { $options.Serial = 'missing' }
    if ($Case -eq 'default') { $options.Remove('Scenarios') }
    if ($Case -eq 'zero-timeout') { $options.TimeoutMinutes = 0 }
    $failed = $false
    try {
        $global:LASTEXITCODE = 0
        & $testScript @options *> $null
        $failed = $LASTEXITCODE -ne 0
    } catch {
        $failed = $true
        if ($Pattern) { throw }
    }
    $summary = Join-Path $out 'summary.md'
    if ($failed -ne ($Expected -ne 0)) {
        if (Test-Path -LiteralPath $summary) { Write-Host (Get-Content -LiteralPath $summary -Raw) }
        throw "Unexpected exit in $Case"
    }
    if (!$Pattern) {
        Assert-DeviceTest (!$calls.Count -and !(Test-Path -LiteralPath $out)) "Side effect in $Case"
        return
    }
    $report = Get-Content -LiteralPath $summary -Raw
    Assert-DeviceTest ($report -match $Pattern) "Wrong result in $Case. $report"
    if ($Case -in @('bad-apk','debug-apk','bad-aapt','missing-version')) {
        Assert-DeviceTest ($calls.Count -eq 1 -and $calls[0].StartsWith('mock-aapt ')) "Device touched after $Case"
    } elseif ($Restore) {
        Assert-DeviceTest (($calls -join ' ') -match 'install -r .*sample release\.apk') "Restore skipped in $Case"
    }
    if ($Pull) { Assert-DeviceTest (($calls -join ' ') -match 'shell rm -f /data/local/tmp/tsuki-') "Marker leaked in $Case" }
    if ($Case -eq 'kill') { Assert-DeviceTest (($calls -join ' ') -match "-e webLoginProof $mockProof") 'Missing proof' }
    if ($Case -eq 'default') {
        $runs = @($calls | Where-Object { $_ -match 'shell am instrument' })
        Assert-DeviceTest ($runs.Count -eq 14 -and !($runs -match 'web-login|widget-editor-(save|change)')) 'Unsafe default plan'
    }
    if ($Install) {
        $logs = Get-ChildItem -LiteralPath $out -File | Select-String -SimpleMatch 'private-signing-output'
        Assert-DeviceTest (!$logs) 'Signing details escaped'
    }
}

try {
    . (Join-Path $PSScriptRoot 'DeviceTestTools.ps1')
    $engine = (Get-Process -Id $PID).Path
    $failed = Invoke-DeviceProcess $engine @('-NoProfile', '-Command', 'exit 7') 15000
    Assert-DeviceTest ($failed.Code -eq 7) 'Lost native failure'
    $slow = Invoke-DeviceProcess $engine @('-NoProfile', '-Command', 'Start-Sleep -Seconds 8') 200
    Assert-DeviceTest $slow.TimedOut 'Process timeout was ignored'
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'Run-DeviceTests.ps1') -Destination $testScript
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'DeviceTestTools.ps1') -Destination $helper
    Set-Content -LiteralPath $apk -Value 'mock'
    Add-Content -LiteralPath $helper -Value @'
function Resolve-DeviceTool($Name) { return "mock-$Name" }
function Invoke-DebugBuild { if ($Case -eq 'build') { throw 'Mock build stopped' } }
function Invoke-DeviceProcess($Path, $Arguments, $TimeoutMs) {
    $cmd = $Arguments -join ' '
    $calls.Add("$Path $cmd")
    $code = 0
    $timedOut = $false
    $text = switch -Regex ($cmd) {
        '^devices$' {
            'List of devices attached'
            if ($Case -eq 'unauthorized') { 'mock-device unauthorized' } else { 'mock-device device' }
            if ($Case -in @('multiple','selected')) { 'other device' }
            break
        }
        '^-NoProfile -NonInteractive -File .*Sign-Debug.ps1' {
            'private-signing-output'
            if ($Case -eq 'sign-failure') { $code = 8 }
            $kind = $Arguments[$Arguments.IndexOf('-Kind') + 1]
            Set-Content -LiteralPath (Join-Path $Arguments[-1] "Tsuki-$kind.apk") -Value 'mock'
            break
        }
        'dump badging' {
            $name = if ($Case -eq 'bad-apk') { 'cafe.miafetta.tsuki.test' } else { 'cafe.miafetta.tsuki' }
            if ($Case -eq 'missing-version') { "package: name='$name'" }
            else { "package: name='$name' versionCode='17' versionName='2.3.4'" }
            if ($Case -eq 'debug-apk') { 'application-debuggable' }
            if ($Case -eq 'bad-aapt') { $code = 8 }
            break
        }
        '^-s mock-device get-state$' { 'device'; break }
        '^-s mock-device install -r ' {
            if ($Case -eq 'install-failure' -and $cmd.EndsWith('Tsuki-test.apk')) { $code = 4 }
            'Success'
            break
        }
        '^-s mock-device shell dumpsys package' {
            $name = if ($Case -eq 'wrong-package') { 'cafe.miafetta.tsuki.test' } else { 'cafe.miafetta.tsuki' }
            "  Package [$name] (123):"
            if ($Case -eq 'wrong-code') { '    versionCode=171' } else { '    versionCode=17 minSdk=33' }
            if ($Case -eq 'wrong-name') { '    versionName=2.3.40' } else { '    versionName=2.3.4' }
            if ($Case -eq 'debug') { '    flags=[ DEBUGGABLE ]' }
            elseif ($Case -eq 'broken-flags') { '    flags=[' }
            elseif ($Case -ne 'no-flags') { '    flags=[ HAS_CODE ]' }
            if ($Case -eq 'bad-dump') { $code = 9 }
            break
        }
        '^-s mock-device shell (touch|rm|find)' {
            if ($cmd -match "shell $Case ") { $code = 5 }
            if ($cmd -match 'shell find') {
                $leaf = if ($Case -eq 'traversal') { '../secret.png' } else { 'ui-tests-native/foo.png' }
                "/sdcard/Android/data/cafe.miafetta.tsuki/files/$leaf"
                if ($Case -eq 'collision') { '/sdcard/Android/data/cafe.miafetta.tsuki/files/ui-tests-native/FOO.png' }
            }
            break
        }
        '^-s mock-device pull ' {
            if ($Case -eq 'pull') { $code = 6 } else { Set-Content -LiteralPath $Arguments[-1] -Value 'picture' }
            break
        }
        '^-s mock-device shell am instrument' {
            if ($cmd -match 'redesignV4 web-login-kill ') {
                if ($Case -ne 'unknown-crash') {
                    "INSTRUMENTATION_STATUS: tsukiWebLoginKillReady=$mockProof"
                    'INSTRUMENTATION_STATUS_CODE: 1'
                }
                if ($Case -eq 'wrong-crash') { 'INSTRUMENTATION_RESULT: failure=bad' }
                'INSTRUMENTATION_RESULT: shortMsg=Process crashed.'
                'INSTRUMENTATION_CODE: 0'
                break
            }
            if ($Case -eq 'timeout') { $timedOut = $true }
            if ($Case -eq 'nonzero') { $code = 1 }
            if ($Case -in @('widget-missing', 'widget-fail')) { 'INSTRUMENTATION_RESULT: result=SKIP: none configured' }
            elseif ($Case -eq 'invalid-pass') { 'INSTRUMENTATION_RESULT: result=unknown' }
            elseif ($Case -eq 'unrelated-recovery') { 'INSTRUMENTATION_RESULT: result=PASS: unrelated test' }
            elseif ($cmd -match 'web-login-after-kill') {
                'INSTRUMENTATION_RESULT: result=PASS: killed session was present before launch; checked'
            }
            elseif ($cmd -match 'appUi true') { 'INSTRUMENTATION_RESULT: result=PASS 70 native UI cases; screenshots: folder' }
            elseif ($cmd -match ' -e ') { 'INSTRUMENTATION_RESULT: result=PASS: verified' }
            else { 'INSTRUMENTATION_RESULT: stream=PASS 1 native render cases' }
            if ($Case -in @('widget-fail', 'after-fail')) { 'INSTRUMENTATION_RESULT: failure=Widget restoration failed' }
            'INSTRUMENTATION_CODE: -1'
            break
        }
        default { throw 'Unrecognized native invocation' }
    }
    [pscustomobject]@{Code = $code; Text = ($text -join [Environment]::NewLine); Errors = ''; TimedOut = $timedOut}
}
'@
    $pair = @('web-login-kill', 'web-login-after-kill')
    Test-DevicePlan 'preview' $pair '' 0 -Preview -Install -Restore -Pull
    Test-DevicePlan 'arbitrary' 'redesignV4=../../rogue' ''
    Test-DevicePlan 'duplicate' @('appUi', 'appUi=true') ''
    Test-DevicePlan 'aliases' @('errors', 'errors-before') ''
    Test-DevicePlan 'missing' @() ''
    Test-DevicePlan 'zero-timeout' 'appUi' ''
    Test-DevicePlan 'unknown-argument' 'extra=value' ''
    Test-DevicePlan 'mismatch' 'redesignV4=lifecycle' ''
    Test-DevicePlan 'unpaired' 'web-login-after-kill' ''
    Test-DevicePlan 'out-of-order' @($pair[0], 'render', $pair[1]) ''
    Test-DevicePlan 'success' @('render', 'redesignV4=errors-before', 'lifecycle=true') 'errors-before \| PASS' 0 -Pull -Restore
    Test-DevicePlan 'default' 'render' 'appUi \| PASS' 0
    Test-DevicePlan 'selected' 'render' 'render \| PASS' 0
    foreach ($mode in 'multiple','unauthorized','wrong-serial') { Test-DevicePlan $mode 'render' 'device \| FAIL' }
    Test-DevicePlan 'nonzero' 'render' 'render \| FAIL' -Restore
    Test-DevicePlan 'timeout' @('render','appUi') 'appUi \| NOT RUN' -Restore
    Test-DevicePlan 'invalid-pass' 'appUi' 'appUi \| FAIL'
    foreach ($name in 'widget-editor','widget-editor-save','widget-editor-change') {
        Test-DevicePlan 'widget-missing' $name "$name \| SKIP" 0
    }
    Test-DevicePlan 'widget-fail' 'widget-editor-change' 'widget-editor-change \| FAIL'
    Test-DevicePlan 'kill' $pair 'web-login-kill \| PASS' 0
    foreach ($mode in 'wrong-crash','unknown-crash','after-fail','unrelated-recovery') {
        Test-DevicePlan $mode $pair 'web-login-kill \| FAIL'
    }
    foreach ($mode in 'find','touch','pull','rm','traversal','collision') { Test-DevicePlan $mode 'render' '\| FAIL' -Pull -Restore }
    foreach ($mode in 'bad-apk','debug-apk','bad-aapt','missing-version') { Test-DevicePlan $mode 'render' 'preflight \| FAIL' -Restore }
    foreach ($mode in 'wrong-package','wrong-code','wrong-name','debug','bad-dump','no-flags','broken-flags') {
        Test-DevicePlan $mode 'render' 'restore \| FAIL' -Restore
    }
    Test-DevicePlan 'build' 'render' 'build \| FAIL' -Install -Restore
    Test-DevicePlan 'sign-failure' 'render' 'debug-install \| FAIL' -Install -Restore
    Test-DevicePlan 'install-failure' 'render' 'test-install \| FAIL' -Install -Restore
    Test-DevicePlan 'signed' 'render' 'test-install \| PASS' 0 -Install
    Write-Output "PASS $cases simulated plans and native exit/timeout checks"
} finally {
    $target = (Resolve-Path -LiteralPath $workspace).Path
    if ((Split-Path -Parent $target) -ne [IO.Path]::GetFullPath($root) -or
        (Split-Path -Leaf $target) -notmatch '^mock-device-[a-f0-9]{32}$') {
        throw 'Refusing to remove an unexpected test path'
    }
    Remove-Item -LiteralPath $target -Recurse -Force
}
