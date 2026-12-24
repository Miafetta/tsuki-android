#Requires -Version 7.0
# Simulate a clean build and the external commands in a temporary tree. Never invoke a real signer or Git.
$ErrorActionPreference = 'Stop'
$root = Join-Path (Split-Path -Parent $PSScriptRoot) 'build/verification'
$temp = Join-Path $root ("mock-release-" + [guid]::NewGuid().ToString('N'))
$tools = Join-Path $temp 'tools'
$null = [IO.Directory]::CreateDirectory($tools)
$certificate = '22e27016a1e62b2ea47d33b35f3c1010b546b9e3625b37ea259820b3fed5bdf3'
$commit = 'a' * 40
$version = '8.9.10'
$appId = 'cafe.miafetta.tsuki'
$candidate = @{ Version = $version; VersionCode = 123; BuildSha = $commit }
$start = [DateTimeOffset]::UtcNow.AddSeconds(-5)
$output = Join-Path $temp "build/verification/v$version-$commit"
$apk = Join-Path $output "Tsuki-$version-release.apk"
$alias = Join-Path $output 'Tsuki.apk'
$verify = $candidate + @{ ApplicationId = $appId; CertificateSha256 = $certificate; Apk = $apk }
$tests = 0

function Confirm-ReleaseFailure([string]$Case, [scriptblock]$Action, [string]$Expected) {
    $script:tests++
    try { $null = & $Action } catch {
        if ($_.Exception.Message -notmatch $Expected) { throw "Unexpected error for $Case ($($_.Exception.Message))" }
        return
    }
    throw "Unexpected success in $Case"
}

function Test-NativeFailure {
    . (Join-Path $tools 'ReleaseChecks.ps1')
    $stub = Join-Path $temp 'Android/Sdk/build-tools/36.0.0'
    $null = [IO.Directory]::CreateDirectory($stub)
    Set-Content -LiteralPath (Join-Path $stub 'apksigner.bat') -Value '@echo Verifies','@exit /b 19' -Encoding ascii
    $saved = $env:LOCALAPPDATA
    try {
        $env:LOCALAPPDATA = $temp
        Confirm-ReleaseFailure 'exit-code' { Invoke-ReleaseCommand apksigner @('verify','fixture.apk') } '^apksigner failed \(exit 19\)$'
    } finally { $env:LOCALAPPDATA = $saved }
}

try {
    foreach ($name in 'Sign-Release','Verify-Release','ReleaseChecks') {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot "$name.ps1") -Destination $tools
    }
    $signScript = Join-Path $tools 'Sign-Release.ps1'
    $verifyScript = Join-Path $tools 'Verify-Release.ps1'
    if ($IsWindows) { Test-NativeFailure }
    $mockSigning = Join-Path $temp 'fixture'
    $null = [IO.Directory]::CreateDirectory((Join-Path $mockSigning 'tsuki-release'))
    foreach ($file in 'debug.keystore','tsuki-release/tsuki-release.p12','tsuki-release/password.dpapi') {
        Set-Content -LiteralPath (Join-Path $mockSigning $file) -Value 'mock'
    }
    $build = Join-Path $temp 'app/build/outputs/apk/release'
    $null = [IO.Directory]::CreateDirectory($build)
    $unsigned = Join-Path $build 'app-release-unsigned.apk'
    Set-Content -LiteralPath $unsigned -Value 'unsigned'
    $metadata = @{variantName = 'release'; applicationId = $appId; elements = @(@{
        type = 'SINGLE'; outputFile = 'app-release-unsigned.apk'; versionName = $version; versionCode = 123
    })}
    Set-Content -LiteralPath (Join-Path $build 'output-metadata.json') -Value ($metadata | ConvertTo-Json -Depth 4)
    Set-Content -LiteralPath (Join-Path $temp 'app/build.gradle.kts') -Value @(
        'applicationId = "cafe.miafetta.tsuki"', 'versionCode = 123', 'versionName = "8.9.10"', 'minSdk = 33', 'targetSdk = 37')
    Add-Content -LiteralPath (Join-Path $tools 'ReleaseChecks.ps1') -Value @'
function Get-SigningRoot { return $mockSigning }
function Invoke-ReleaseSignature($Inputs, $Aligned, $Signed) {
    if (!$Aligned.StartsWith($temp) -or !$Signed.StartsWith($temp)) { throw 'Unsafe signing test path' }
    [IO.File]::Copy($Aligned, $Signed)
}
function Invoke-ReleaseCommand($Tool, $Arguments) {
    $command = $Arguments -join ' '
    $lines = switch ($Tool) {
        'git' {
            if ($command -match '--show-toplevel') { $temp }
            elseif ($command -match 'remote get-url origin') {
                if ($Case -eq 'repo') { 'invalid' } else { 'https://github.com/Miafetta/tsuki-android.git' }
            } elseif ($command -match 'rev-parse HEAD') {
                if ($Case -eq 'head') { 'b' * 40 } else { $commit }
            } elseif ($command -match 'status') { if ($Case -eq 'dirty') { ' M app/build.gradle.kts' } }
            elseif ($command -match 'show -s --format=%ct') { $start.ToUnixTimeSeconds() }
            elseif ($command -match 'tag --list') { if ($Case -eq 'tag') { 'v8.9.10' } }
            else { throw 'Unrecognized Git command' }
        }
        'aapt' {
            $code = if ($Case -eq 'wrong-version') { 124 } else { 123 }
            "package: name='cafe.miafetta.tsuki' versionCode='$code' versionName='8.9.10'"
            "sdkVersion:'33'"
            if ($Case -eq 'target') { "targetSdkVersion:'36'" } else { "targetSdkVersion:'37'" }
            if ($Case -eq 'debug') { 'application-debuggable' }
        }
        'zipalign' {
            if ($Arguments -contains '-c') { if ($Case -eq 'nonzero') { throw 'zipalign failed (exit 9)' } }
            else { [IO.File]::Copy($Arguments[-2], $Arguments[-1]) }
        }
        'apksigner' {
            if ($command -notmatch '^verify --verbose --print-certs --min-sdk-version (33|37) --max-sdk-version \1 ') {
                throw 'Unexpected signature verification arguments'
            }
            $api = $Matches[1]
            'Verifies'
            if ($Case -eq 'multiple') { 'Number of signers: 2' } else { 'Number of signers: 1' }
            if ($Case -eq "wrong-$api") {
                "Signer #1 certificate SHA-256 digest: $('0' * 64)"
                "Historical certificate SHA-256 digest: $certificate"
            } else { "Signer #1 certificate SHA-256 digest: $certificate" }
            if ($Case -eq 'duplicate') { "Signer #1 certificate SHA-256 digest: $certificate" }
        }
        default { throw 'Unrecognized command' }
    }
    return $lines -join [Environment]::NewLine
}
'@
    $sign = { & $signScript @candidate -BuildStartedUtc $start }
    $read = { & $verifyScript @verify }
    Confirm-ReleaseFailure 'missing-lineage' $sign 'signing inputs'
    Set-Content -LiteralPath (Join-Path $mockSigning 'tsuki-release/debug-to-release.lineage') -Value 'mock'
    foreach ($mode in 'repo','head','dirty','tag') { Confirm-ReleaseFailure $mode $sign 'candidate|origin|tag|repository' }
    Confirm-ReleaseFailure 'pre-commit' { & $signScript @candidate -BuildStartedUtc $start.AddMinutes(-1) } 'predates'
    Confirm-ReleaseFailure 'stale' { & $signScript @candidate -BuildStartedUtc ([DateTimeOffset]::UtcNow) } 'stale|start'
    $signed = & $sign
    $verified = & $read
    if ($verified.ApkSha256 -ne $signed.ApkSha256 -or $verified.BuildSha -ne $commit -or
        $verified.CertificateSha256 -ne $certificate -or $verified.ApkSha256 -eq $certificate) { throw 'Bad release identity' }
    $download = (New-Item -ItemType Directory -Path (Join-Path $temp 'download')).FullName
    Copy-Item -LiteralPath $apk,$alias -Destination $download
    $external = $verify.Clone()
    $external.Apk = Join-Path $download (Split-Path -Leaf $apk)
    Confirm-ReleaseFailure 'unbound' { & $verifyScript @external } 'missing'
    $external.Manifest = Join-Path $signed.Artifacts 'verification.json'
    $downloaded = & $verifyScript @external
    if ($downloaded.ApkSha256 -ne $signed.ApkSha256) { throw 'External verification mismatch' }
    $badName = Join-Path $download 'Other.apk'
    Copy-Item -LiteralPath $apk -Destination $badName
    $external.Apk = $badName
    Confirm-ReleaseFailure 'renamed' { & $verifyScript @external } 'file name'
    Confirm-ReleaseFailure 'duplicate-output' $sign 'exists'
    foreach ($mode in 'wrong-33','wrong-37','duplicate','multiple') {
        Confirm-ReleaseFailure $mode $read 'signer|certificate'
    }
    foreach ($mode in 'wrong-version','debug','target') { Confirm-ReleaseFailure $mode $read 'metadata|package' }
    Confirm-ReleaseFailure 'nonzero' $read 'zipalign'
    $changed = $verify.Clone()
    $changed.BuildSha = 'c' * 40
    Confirm-ReleaseFailure 'wrong-sha' { & $verifyScript @changed } 'manifest'
    $changed = $verify.Clone()
    $changed.CertificateSha256 = 'f' * 64
    Confirm-ReleaseFailure 'untrusted' { & $verifyScript @changed } 'certificate'
    Add-Content -LiteralPath $alias -Value 'changed'
    Confirm-ReleaseFailure 'alias' $read 'alias|identical'
    [IO.File]::Copy($alias, $apk, $true)
    Confirm-ReleaseFailure 'wrong-digest' $read 'manifest'
    Remove-Item -LiteralPath $alias
    Confirm-ReleaseFailure 'missing-file' $read 'missing|file'
    Write-Output "PASS simulated signing, verification and $tests negative checks"
} finally {
    $target = (Resolve-Path -LiteralPath $temp).Path
    if ((Split-Path -Parent $target) -ne [IO.Path]::GetFullPath($root) -or
        (Split-Path -Leaf $target) -notmatch '^mock-release-[a-f0-9]{32}$') { throw 'Unexpected temporary path' }
    Remove-Item -LiteralPath $target -Recurse -Force
}
