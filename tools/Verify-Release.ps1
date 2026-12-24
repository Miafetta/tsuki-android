#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$Apk,
    [Parameter(Mandatory)] [string]$Version,
    [Parameter(Mandatory)] [int]$VersionCode,
    [Parameter(Mandatory)] [string]$ApplicationId,
    [Parameter(Mandatory)] [string]$CertificateSha256,
    [Parameter(Mandatory)] [string]$BuildSha,
    [string]$Manifest
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ReleaseChecks.ps1')
Assert-ReleaseIdentity $Version $VersionCode $BuildSha $ApplicationId $CertificateSha256
if (!$PSBoundParameters.ContainsKey('Manifest')) {
    $Manifest = Join-Path (Get-ReleaseFile $Apk).DirectoryName 'verification.json'
}
$record = Get-ReleaseFile $Manifest
$verification = Get-ReleaseVerification $Apk $Version $VersionCode $BuildSha
# Compare the complete generated record, including field names, types, order and exact hashes.
$expected = (Get-Content -Raw -LiteralPath $record.FullName).TrimEnd() -replace '\r\n', [Environment]::NewLine
if ($expected -cne ($verification | ConvertTo-Json)) { throw 'Release manifest mismatch' }
$verification
