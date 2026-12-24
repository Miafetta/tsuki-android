#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$Version,
    [string]$Artifacts,
    [switch]$WhatIf,
    [switch]$VerifyOnly,
    [switch]$DraftOnly,
    [switch]$Publish,
    [string]$ReleaseId
)

$ErrorActionPreference = 'Stop'
if (@($WhatIf,$VerifyOnly,$DraftOnly,$Publish).Where({ $_ }).Count -gt 1) { throw 'Choose one release mode' }
$resuming = $PSBoundParameters.ContainsKey('ReleaseId')
if (($Publish -and !$resuming) -or ($resuming -and ((!$DraftOnly -and !$Publish) -or
    $ReleaseId -cnotmatch '\A[1-9][0-9]{0,18}\z'))) { throw 'Expected a numeric release ID in draft recovery or publish mode' }

. (Join-Path $PSScriptRoot 'ReleaseChecks.ps1')
. (Join-Path $PSScriptRoot 'PublishChecks.ps1')
$projectRoot = Split-Path -Parent $PSScriptRoot
$git = @('--no-optional-locks','-C',$projectRoot)
$buildSha = Invoke-ReleaseCommand git ($git + @('rev-parse','HEAD'))
$source = Get-Content -Raw -LiteralPath (Join-Path $projectRoot 'app/build.gradle.kts')
if ($source -cnotmatch '(?m)^\s*versionCode\s*=\s*([0-9]+)\s*$') { throw 'Missing versionCode' }
$versionCode = [int]$Matches[1]
Assert-ReleaseIdentity $Version $versionCode $buildSha $TsukiApplicationId $TsukiCertificate
$tag = "v$Version"
$title = "Tsuki $Version"

function Assert-PublishSource {
    Assert-ReleaseSource $projectRoot $Version $versionCode $buildSha
    if ((Invoke-ReleaseCommand git ($git + @('symbolic-ref','--short','HEAD'))) -cne 'main') { throw 'Expected main branch' }
    $push = Invoke-ReleaseCommand git ($git + @('remote','get-url','--push','--all','origin'))
    if ($push -notmatch '\A(?:https://github\.com/|git@github\.com:|ssh://git@github\.com/)Miafetta/tsuki-android(?:\.git)?\z') {
        throw 'Unexpected push URL'
    }
}

function ConvertTo-ReleaseBody([string]$Text) {
    return ($Text -replace '\r\n', [char]10).TrimEnd([char]10)
}

function Assert-InputsUnchanged {
    Assert-PublishSource
    if ((Get-PushedTag) -cne $tagObject -or (Get-PublishAccount) -cne $account) { throw 'Tag or account changed' }
    if ((Get-FileHash -LiteralPath $notes -Algorithm SHA256).Hash -cne $notesHash) { throw 'Release notes changed' }
    foreach ($path in $files) {
        if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $verification.ApkSha256) { throw 'Asset changed' }
    }
}

function Confirm-LocalRecord($Path,$Expected,[bool]$AllowCreate,$Label) {
    if (Test-Path -LiteralPath $Path) {
        if ([IO.File]::ReadAllText((Get-ReleaseFile $Path).FullName) -cne $Expected) { throw "Conflicting $Label" }
    } elseif ($AllowCreate) {
        # Never overwrite a previous or concurrent run's record.
        $stream = [IO.File]::Open($Path,[IO.FileMode]::CreateNew)
        try {
            $bytes = [Text.Encoding]::UTF8.GetBytes($Expected)
            $stream.Write($bytes,0,$bytes.Length)
        } finally { $stream.Dispose() }
    } else { throw "Missing $Label" }
}

function Get-DraftReceipt($Release) {
    [ordered]@{
        ReleaseId = $ReleaseId; NodeId = $release.node_id; Request = ($request | ConvertFrom-Json)
        Assets = @($release.assets | Sort-Object name | Select-Object name,id,size)
    } | ConvertTo-Json -Depth 4 -Compress
}

Assert-PublishSource
$explicit = $PSBoundParameters.ContainsKey('Artifacts')
if (!$explicit) { $Artifacts = Join-Path $projectRoot "build/verification/$tag-$buildSha" }
$preview = [pscustomobject]@{
    Mode = 'Preview'; Tag = $tag; BuildSha = $buildSha; Artifacts = $Artifacts
    Plan = 'Verify both APKs, check pushed main and annotated tag, create draft, review, publish by release ID.'
}
if (!$DraftOnly -and !$Publish -and !$VerifyOnly -and !$explicit) { return $preview }
$directory = (Get-Item -LiteralPath $Artifacts -Force).FullName
if (![IO.Directory]::Exists($directory) -or $directory -match '[#?*\[\]\r\n]') { throw 'Invalid artifacts directory' }
$parameters = @{
    Apk = Join-Path $directory "Tsuki-$Version-release.apk"
    Version = $Version; VersionCode = $versionCode; BuildSha = $buildSha
    ApplicationId = $TsukiApplicationId; CertificateSha256 = $TsukiCertificate
}
$verification = & (Join-Path $PSScriptRoot 'Verify-Release.ps1') @parameters
if ($VerifyOnly) { return $verification }
if (!$DraftOnly -and !$Publish) { return $preview | Add-Member -NotePropertyName Verified -NotePropertyValue $verification -PassThru }

$files = @($verification.Files | ForEach-Object { Join-Path $directory $_ })
$notes = (Get-ReleaseFile (Join-Path $directory 'release-notes.md')).FullName
$notesHash = (Get-FileHash -LiteralPath $notes -Algorithm SHA256).Hash
$body = ConvertTo-ReleaseBody ([IO.File]::ReadAllText($notes))
foreach ($required in $buildSha,$verification.ApkSha256,$verification.CertificateSha256) {
    if (!$body.Contains($required)) { throw 'Release notes must include the build, APK and certificate hashes' }
}
$tagObject = Get-PushedTag
$account = Get-PublishAccount
$existing = Get-ExistingRelease
$request = [ordered]@{
    Repository = $repository; Account = $account; BuildSha = $buildSha; Tag = $tag; TagObject = $tagObject
    NotesSha256 = $notesHash; ApkSha256 = $verification.ApkSha256
} | ConvertTo-Json -Compress
$requestPath = Join-Path $directory 'draft-request.json'
$receiptPath = Join-Path $directory 'draft-verified.json'

if (!$resuming) {
    if ($existing) { throw "Release ID $existing exists. Only resume a matching request with its explicit ID." }
    if (Test-Path -LiteralPath $receiptPath) { throw 'A verified receipt already exists' }
    Assert-InputsUnchanged
    Confirm-LocalRecord $requestPath $request $true 'draft request'
    $create = @('release','create',$tag,'-R',$repository,'--verify-tag','--draft','--title',$title,'--notes-file',$notes)
    $null = Invoke-PublishGh ($create + $files)
    $ReleaseId = Get-ExistingRelease
    if (!$ReleaseId) { throw 'Created draft not visible. Check its ID before retrying.' }
} else {
    Confirm-LocalRecord $requestPath $request $false 'draft request'
    if ($existing -cne $ReleaseId) { throw 'Release ID mismatch' }
    if ($Publish -and !(Test-Path -LiteralPath $receiptPath)) { throw 'Missing verified draft receipt' }
}

$release = Get-CheckedRelease $true
$missing = @(Get-MissingAssets $release)
if ($missing.Count) {
    if (!$resuming -or !$DraftOnly -or (Test-Path -LiteralPath $receiptPath)) {
        throw "Missing release assets on ID $ReleaseId. Check draft recovery before publication."
    }
    Assert-InputsUnchanged
    if ((Get-ExistingRelease) -cne $ReleaseId) { throw 'Release ID changed' }
    $null = Invoke-PublishGh (@('release','upload',$tag,'-R',$repository) + $missing)
    $release = Get-CheckedRelease $true
    if (@(Get-MissingAssets $release).Count) { throw 'Missing assets after upload' }
}

Assert-InputsUnchanged
Confirm-LocalRecord $receiptPath (Get-DraftReceipt $release) $DraftOnly 'verified draft receipt'
if ($Publish) {
    try {
        $null = Invoke-PublishGh @('api',"$releasesApi/$ReleaseId",'--method','PATCH','-F','draft=false','-f','make_latest=true')
        $release = Get-CheckedRelease $false
        if (@(Get-MissingAssets $release).Count) { throw 'Missing published assets' }
        Confirm-LocalRecord $receiptPath (Get-DraftReceipt $release) $false 'verified draft receipt'
        $latest = Invoke-PublishGh @('api',"$releasesApi/latest") | ConvertFrom-Json
        if ([string]$latest.id -cne $ReleaseId -or $latest.tag_name -cne $tag) { throw 'Latest release mismatch' }
        if ((Get-PushedTag) -cne $tagObject) { throw 'Published tag changed' }
    } catch {
        $observed = $null
        try { $observed = Invoke-PublishGh @('api',"$releasesApi/$ReleaseId") | ConvertFrom-Json } catch {}
        if ($observed.draft -is [bool] -and !$observed.draft) { throw "已公开，验证异常 (ID $ReleaseId). $($_.Exception.Message)" }
        throw "Check release ID $ReleaseId before any retry. $($_.Exception.Message)"
    }
}

[pscustomobject]@{
    ReleaseId = $ReleaseId; IsDraft = $release.draft; Url = $release.html_url; Tag = $tag; BuildSha = $buildSha
    ApkSha256 = $verification.ApkSha256; Files = $verification.Files; Size = $verification.Size
    DownloadUrls = if ($Publish) { $release.assets.browser_download_url }
}
