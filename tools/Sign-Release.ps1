#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$Version,
    [Parameter(Mandatory)] [int]$VersionCode,
    [Parameter(Mandatory)] [string]$BuildSha,
    [Parameter(Mandatory)] [DateTimeOffset]$BuildStartedUtc
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot

function Get-SigningRoot { Join-Path $env:USERPROFILE '.android' }

function Get-SigningInputs {
    try {
        $root = Get-SigningRoot
        $inputs = @{
            Debug = Join-Path $root 'debug.keystore'
            Key = Join-Path $root 'tsuki-release/tsuki-release.p12'
            Password = Join-Path $root 'tsuki-release/password.dpapi'
            Lineage = Join-Path $root 'tsuki-release/debug-to-release.lineage'
        }
        foreach ($path in $inputs.Values) { $null = Get-ReleaseFile $path }
        return $inputs
    } catch { throw 'Required signing inputs missing or invalid. No initialization is performed.' }
}

function Invoke-ReleaseSignature($Inputs, $Aligned, $Signed) {
    $arguments = @(
        'sign','--ks',$Inputs.Debug,'--ks-key-alias','androiddebugkey','--ks-pass','pass:android','--key-pass','pass:android',
        '--next-signer','--ks',$Inputs.Key,'--ks-key-alias','tsuki-release','--ks-pass','env:TSUKI_SIGNING_PASSWORD',
        '--key-pass','env:TSUKI_SIGNING_PASSWORD','--lineage',$Inputs.Lineage,'--rotation-min-sdk-version','33',
        '--debuggable-apk-permitted','false','--out',$Signed,$Aligned
    )
    $secret = $null
    $pointer = [IntPtr]::Zero
    try {
        $secret = [IO.File]::ReadAllText($Inputs.Password).Trim() | ConvertTo-SecureString
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
        $env:TSUKI_SIGNING_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
        $pointer = [IntPtr]::Zero
        $null = Invoke-ReleaseCommand apksigner $arguments
    } catch { throw 'Release signing failed' }
    finally {
        [Environment]::SetEnvironmentVariable('TSUKI_SIGNING_PASSWORD', $null, 'Process')
        if ($pointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
        if ($null -ne $secret) { $secret.Dispose() }
    }
}

function Get-CandidateApk {
    $directory = Join-Path $projectRoot 'app/build/outputs/apk/release'
    $apk = Get-ReleaseFile (Join-Path $directory 'app-release-unsigned.apk')
    $metadata = Get-ReleaseFile (Join-Path $directory 'output-metadata.json')
    $git = @('--no-optional-locks','-C',$projectRoot,'show','-s','--format=%ct',$BuildSha)
    $commitTime = Invoke-ReleaseCommand git $git
    if ($commitTime -cnotmatch '\A[0-9]+\z' -or $BuildStartedUtc.ToUnixTimeSeconds() -lt [long]$commitTime) {
        throw 'Build start predates candidate commit'
    }
    $now = [DateTime]::UtcNow
    foreach ($file in $apk,$metadata) {
        if ($file.LastWriteTimeUtc -lt $BuildStartedUtc.UtcDateTime -or $file.LastWriteTimeUtc -gt $now) {
            throw 'Stale release output or incorrect build start'
        }
    }
    $data = Get-Content -Raw -LiteralPath $metadata.FullName | ConvertFrom-Json
    if ($data.variantName -cne 'release' -or $data.applicationId -cne $TsukiApplicationId -or $data.elements.Count -ne 1) {
        throw 'Expected single release output'
    }
    $entry = $data.elements[0]
    if ($entry.type -cne 'SINGLE' -or $entry.outputFile -cne $apk.Name -or
        $entry.versionName -cne $Version -or $entry.versionCode -ne $VersionCode) { throw 'Unexpected build metadata' }
    Assert-ReleasePackage $apk.FullName $Version $VersionCode
    return $apk.FullName
}

. (Join-Path $PSScriptRoot 'ReleaseChecks.ps1')
Assert-ReleaseIdentity $Version $VersionCode $BuildSha $TsukiApplicationId $TsukiCertificate
Assert-ReleaseSource $projectRoot $Version $VersionCode $BuildSha
$git = @('--no-optional-locks','-C',$projectRoot,'tag','--list',"v$Version")
if (Invoke-ReleaseCommand git $git) { throw 'Candidate tag already exists' }
$directory = Join-Path $projectRoot "build/verification/v$Version-$BuildSha"
if (Test-Path -LiteralPath $directory) { throw 'Candidate output directory already exists' }
$unsigned = Get-CandidateApk
$inputs = Get-SigningInputs
$null = New-Item -ItemType Directory -Path $directory
$work = (New-Item -ItemType Directory -Path (Join-Path $directory 'work')).FullName
$aligned = Join-Path $work 'aligned.apk'
$signed = Join-Path $work 'signed.apk'
$null = Invoke-ReleaseCommand zipalign @('-p','4',$unsigned,$aligned)
Assert-ReleaseSource $projectRoot $Version $VersionCode $BuildSha
Invoke-ReleaseSignature $inputs $aligned $signed

# Keep intermediate files and any signer sidecars separate from the two public assets.
$apk = Join-Path $directory "Tsuki-$Version-release.apk"
[IO.File]::Copy($signed, $apk)
[IO.File]::Copy($apk, (Join-Path $directory 'Tsuki.apk'))
$verification = Get-ReleaseVerification $apk $Version $VersionCode $BuildSha
Assert-ReleaseSource $projectRoot $Version $VersionCode $BuildSha
$verification | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $directory 'verification.json') -Encoding utf8NoBOM
$verification | Add-Member -NotePropertyName Artifacts -NotePropertyValue $directory -PassThru
