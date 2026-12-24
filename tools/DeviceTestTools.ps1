# Native boundary for Run-DeviceTests.ps1. No shell expansion of paths or instrumentation arguments.
function Resolve-DeviceTool([string]$Name) {
    $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
    if ($Name -eq 'aapt') {
        $path = Join-Path $sdk 'build-tools/36.0.0/aapt.exe'
        if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw 'Android build-tools 36.0.0 aapt.exe is required' }
        return $path
    }
    $path = Join-Path $sdk 'platform-tools/adb.exe'
    if (Test-Path -LiteralPath $path -PathType Leaf) { return $path }
    return (Get-Command adb -CommandType Application -ErrorAction Stop).Source
}

function Invoke-DeviceProcess([string]$Path, [string[]]$Arguments, [int]$TimeoutMs) {
    $start = [Diagnostics.ProcessStartInfo]::new($Path)
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = $start.StandardErrorEncoding = [Text.Encoding]::UTF8
    $process = [Diagnostics.Process]::Start($start)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (!$process.WaitForExit($TimeoutMs)) {
            if (!$process.HasExited) { $process.Kill($true) }
            $null = $process.WaitForExit(5000)
            return [pscustomobject]@{ Code = -1; TimedOut = $true; Text = ''; Errors = '' }
        }
        if (!$stdout.Wait(5000) -or !$stderr.Wait(5000)) { throw 'Process streams were not closed' }
        return [pscustomobject]@{ Code = $process.ExitCode; TimedOut = $false; Text = $stdout.Result; Errors = $stderr.Result }
    } finally { $process.Dispose() }
}

function Invoke-Adb([string[]]$Arguments, [int]$TimeoutMs = 60000) {
    $result = Invoke-DeviceProcess $adb (@($adbPrefix) + $Arguments) $TimeoutMs
    if ($result.TimedOut) { throw "adb $($Arguments[0]) timed out" }
    if ($result.Code -ne 0) { throw "adb $($Arguments[0]) failed (exit $($result.Code))" }
    return $result.Text
}

function Select-TestDevice {
    $listing = Invoke-Adb @('devices')
    $entries = @($listing -split '\r?\n' | Where-Object { $_.Trim() })
    if (!$entries.Count -or $entries[0] -cne 'List of devices attached') { throw 'Cannot read adb devices' }
    $devices = @($entries | Select-Object -Skip 1 | ForEach-Object {
        if ($_ -cnotmatch '^(\S+)\s+(\S+)') { throw 'Invalid device listing' }
        if (!$Serial -or $Matches[1] -ceq $Serial) { [pscustomobject]@{ Id = $Matches[1]; State = $Matches[2] } }
    })
    if ($devices.Count -ne 1 -or $devices[0].State -cne 'device') {
        throw 'Select one authorized, online adb device with -Serial'
    }
    $id = $devices[0].Id
    if ($id -cnotmatch $serialPattern) { throw 'Invalid device serial' }
    $adbPrefix = @('-s', $id)
    if ((Invoke-Adb @('get-state')).Trim() -cne 'device') { throw 'Selected device is not ready' }
    return $id
}

function Invoke-DebugBuild {
    & (Join-Path $projectRoot 'gradlew.bat') -p $projectRoot :app:assembleDebug :app:assembleDebugAndroidTest *> $null
    if ($LASTEXITCODE -ne 0) { throw 'Gradle Debug build failed' }
}

function Install-TestPackage([string]$Apk) {
    $message = Invoke-Adb @('install', '-r', $Apk) 180000
    if ($message -cnotmatch '(?m)^Success\r?$' -or $message -match '\b(Failure|failed)\b') { throw 'APK was not installed' }
}

function Install-DebugPackage([string]$Kind) {
    $signer = Join-Path $PSScriptRoot 'Sign-Debug.ps1'
    $apk = Join-Path $OutputDirectory "Tsuki-$Kind.apk"
    if (Test-Path -LiteralPath $apk) { throw 'Refusing to reuse an existing signed APK' }
    # The signer runs in a separate process. Never copy its streams or credential environment into a report.
    $result = Invoke-DeviceProcess (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile', '-NonInteractive', '-File', $signer,
        '-Kind', $Kind, '-OutputDirectory', $OutputDirectory) 300000
    if ($result.TimedOut -or $result.Code -ne 0 -or !(Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw "Signing $Kind failed"
    }
    Install-TestPackage $apk
}

function Read-RestoreTarget {
    if (![IO.File]::Exists($RestoreRelease) -or [IO.Path]::GetExtension($RestoreRelease) -ine '.apk') {
        throw 'A signed release APK is required'
    }
    $hash = (Get-FileHash -LiteralPath $RestoreRelease -Algorithm SHA256).Hash
    $result = Invoke-DeviceProcess (Resolve-DeviceTool 'aapt') @('dump', 'badging', $RestoreRelease) 60000
    $lines = @($result.Text -split '\r?\n' | Where-Object { $_ -cmatch '^package:' })
    if ($result.TimedOut -or $result.Code -ne 0 -or $lines.Count -ne 1 -or
        $result.Text -match '(?im)^\s*application-debuggable\b' -or
        $lines[0] -cnotmatch "^package: name='([^']+)' versionCode='([1-9][0-9]*)' versionName='([^']+)'") {
        throw 'aapt could not verify a non-debuggable release package and version'
    }
    if ($Matches[1] -cne $package) { throw 'Wrong restore package' }
    [pscustomobject]@{ Hash = $hash; Code = $Matches[2]; Name = $Matches[3] }
}

function Restore-TestRelease {
    if ((Get-FileHash -LiteralPath $RestoreRelease -Algorithm SHA256).Hash -ne $release.Hash) {
        throw 'Restore APK changed after preflight'
    }
    Install-TestPackage $RestoreRelease
    $header = '(?m)^[ \t]*Package \[' + [regex]::Escape($package) + '\][^\r\n]*\r?\n(?<data>(?:[ \t]{4,}[^\r\n]*\r?\n?)*)'
    for ($attempt = 0; $attempt -lt 5; $attempt++) {
        if ($attempt) { Start-Sleep -Seconds 1 }
        $dump = Invoke-Adb @('shell', 'dumpsys', 'package', $package)
        $block = [regex]::Match($dump, $header).Groups['data'].Value
        if ($block) { break }
    }
    $flags = @($block -split '\r?\n' | Where-Object { $_ -match '^\s*(pkg)?flags=' })
    if (!$flags.Count -or ($flags -notmatch '=\[[^\]]+\]\s*$') -or ($flags -join ' ') -match '\bDEBUGGABLE\b' -or
        $block -cnotmatch '(?m)^\s*versionCode=([0-9]+)(?=\s|$)' -or $Matches[1] -cne $release.Code -or
        $block -cnotmatch '(?m)^\s*versionName=([^\r\n]+)' -or $Matches[1].Trim() -cne $release.Name) {
        throw 'Restored package, versionCode, versionName or non-debuggable flags did not match the release'
    }
    Set-Content -LiteralPath (Join-Path $OutputDirectory 'installed-release.txt') -Encoding utf8 -Value (
        @("SHA256 $($release.Hash)", "package=$package", "versionCode=$($release.Code)", "versionName=$($release.Name)") + $flags)
}

function Copy-TestArtifacts {
    $listing = Invoke-Adb @('shell', 'find', $artifactRoot, '-type', 'f', '-newer', $runMarker)
    $files = @($listing -split '\r?\n' | Where-Object { $_ -ne '' })
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $log = Join-Path $OutputDirectory 'pull.log'
    Set-Content -LiteralPath $log -Value "$($files.Count) file(s)" -Encoding utf8
    $failed = 0
    foreach ($file in $files) {
        if (!$file.StartsWith("$artifactRoot/", [StringComparison]::Ordinal)) { throw 'Unexpected artifact root' }
        $relative = $file.Substring($artifactRoot.Length + 1)
        if ($relative -cnotmatch '^(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-][a-zA-Z0-9_.-]*\.(png|txt|mp4)$' -or
            $relative -match '(?:^|/)(?:con|nul|prn|aux|com\d|lpt\d)(?:\.|/|$)' -or !$seen.Add($relative)) {
            throw 'Unsafe or duplicate artifact name'
        }
        $target = Join-Path $OutputDirectory "device-files/$relative"
        if (Test-Path -LiteralPath $target) { throw 'Refusing to replace a local artifact' }
        $null = [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
        try {
            $null = Invoke-Adb @('pull', '-a', $file, $target) 180000
            if (![IO.File]::Exists($target)) { throw 'Missing pulled file' }
            Add-Content -LiteralPath $log -Value "OK $relative" -Encoding utf8
        } catch {
            $failed++
            Add-Content -LiteralPath $log -Value "FAIL $relative" -Encoding utf8
        }
    }
    if ($failed) { throw "$failed pull(s) failed; see pull.log" }
}
