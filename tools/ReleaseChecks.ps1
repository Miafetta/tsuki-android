#Requires -Version 7.0
# Shared by signing and read-only verification. Never trust a fingerprint supplied by the APK.
$TsukiApplicationId = 'cafe.miafetta.tsuki'
$TsukiCertificate = '22e27016a1e62b2ea47d33b35f3c1010b546b9e3625b37ea259820b3fed5bdf3'

function Invoke-ReleaseCommand([ValidateSet('git','aapt','zipalign','apksigner')] [string]$Tool, [string[]]$Arguments) {
    $PSNativeCommandUseErrorActionPreference = $false
    try {
        if ($Tool -eq 'git') {
            $file = (Get-Command git -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
        } else {
            $name = if ($Tool -eq 'apksigner') { 'apksigner.bat' } else { "$Tool.exe" }
            $file = Join-Path $env:LOCALAPPDATA "Android/Sdk/build-tools/36.0.0/$name"
            if (![IO.File]::Exists($file)) { throw 'Tool unavailable' }
            # Batch files run through cmd.exe even when invoked with an argument array.
            if ($Tool -eq 'apksigner' -and (($Arguments + $file) -match '[%!"&|^<>()\r\n]')) { throw 'Unsafe argument' }
        }
        $lines = & $file @Arguments 2>&1
        $code = $LASTEXITCODE
    } catch { throw "Could not run $Tool safely" }
    if ($code -ne 0) { throw "$Tool failed (exit $code)" }
    return $lines -join [Environment]::NewLine
}

function Assert-ReleaseIdentity($Version, $VersionCode, $BuildSha, $ApplicationId, $CertificateSha256) {
    if ($Version -cnotmatch '\A(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}\z' -or $VersionCode -le 0) {
        throw 'Invalid release version'
    }
    if ($BuildSha -cnotmatch '\A[0-9a-f]{40}\z' -or $BuildSha -eq ('0' * 40)) { throw 'Expected full Git SHA' }
    if ($ApplicationId -cne $TsukiApplicationId) { throw 'Unexpected application ID' }
    if ($CertificateSha256 -cne $TsukiCertificate) { throw 'Untrusted certificate baseline' }
}

function Assert-ReleaseSource($Root, $Version, $VersionCode, $BuildSha) {
    $git = @('--no-optional-locks','-C',$Root)
    $top = Invoke-ReleaseCommand git ($git + @('rev-parse','--show-toplevel'))
    if ([IO.Path]::GetFullPath($top) -ne $Root) { throw 'Unexpected repository root' }
    $origin = Invoke-ReleaseCommand git ($git + @('remote','get-url','origin'))
    if ($origin -notmatch '\A(?:https://github\.com/|git@github\.com:|ssh://git@github\.com/)Miafetta/tsuki-android(?:\.git)?\z') {
        throw 'Unexpected repository origin'
    }
    if ((Invoke-ReleaseCommand git ($git + @('rev-parse','HEAD'))) -cne $BuildSha -or
        (Invoke-ReleaseCommand git ($git + @('status','--porcelain=v1','--untracked-files=all')))) {
        throw 'Expected a clean candidate at BuildSha'
    }
    $source = Get-Content -LiteralPath (Join-Path $Root 'app/build.gradle.kts')
    $expected = @{
        applicationId = '"cafe.miafetta.tsuki"'; versionName = '"' + $Version + '"'
        minSdk = '33'; targetSdk = '37'; versionCode = "$VersionCode"
    }
    foreach ($key in $expected.Keys) {
        $lines = @($source -cmatch "^\s*$key\s*=")
        if ($lines.Count -ne 1 -or $lines[0] -cnotmatch "^\s*$key\s*=\s*$([regex]::Escape($expected[$key]))\s*$") {
            throw "Candidate source mismatch ($key)"
        }
    }
}

function Get-ReleaseFile([string]$Path) {
    $file = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    if ($file -isnot [IO.FileInfo] -or $file.Length -le 0 -or ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Required release file missing, empty or linked'
    }
    return $file
}

function Assert-ReleasePackage($Apk, $Version, $VersionCode) {
    $lines = (Invoke-ReleaseCommand aapt @('dump','badging',$Apk)) -split '\r?\n'
    $package = "package: name='$TsukiApplicationId' versionCode='$VersionCode' versionName='$Version'"
    $packages = @($lines -cmatch '^package:')
    $minimum = @($lines -cmatch '^sdkVersion:')
    $target = @($lines -cmatch '^targetSdkVersion:')
    if ($packages.Count -ne 1 -or $packages[0] -cnotmatch "^$([regex]::Escape($package))(?: |$)" -or
        $minimum.Count -ne 1 -or $minimum[0] -cne "sdkVersion:'33'" -or
        $target.Count -ne 1 -or $target[0] -cne "targetSdkVersion:'37'" -or ($lines -match 'application-debuggable')) {
        throw 'Unexpected release package metadata'
    }
}

function Assert-ReleaseSigner($Apk, $Api) {
    $arguments = @('verify','--verbose','--print-certs','--min-sdk-version',"$Api",'--max-sdk-version',"$Api",$Apk)
    $lines = (Invoke-ReleaseCommand apksigner $arguments) -split '\r?\n'
    $counts = @($lines -cmatch '^Number of signers:')
    $current = @($lines -cmatch '^Signer #[0-9]+ certificate SHA-256 digest:')
    if ($counts.Count -ne 1 -or $counts[0] -cne 'Number of signers: 1' -or
        $current.Count -ne 1 -or $current[0] -cne "Signer #1 certificate SHA-256 digest: $TsukiCertificate") {
        throw "Unexpected current signer or certificate on API $Api"
    }
}

function Get-ReleaseVerification($Apk, $Version, $VersionCode, $BuildSha) {
    $names = @("Tsuki-$Version-release.apk",'Tsuki.apk')
    $file = Get-ReleaseFile $Apk
    $alias = Get-ReleaseFile (Join-Path $file.DirectoryName $names[1])
    if ($file.Name -cne $names[0] -or $alias.Name -cne $names[1]) { throw 'Unexpected release file name' }
    $digest = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    Assert-ReleasePackage $file.FullName $Version $VersionCode
    $null = Invoke-ReleaseCommand zipalign @('-c','-p','4',$file.FullName)
    foreach ($api in 33,37) { Assert-ReleaseSigner $file.FullName $api }
    if ($file.Length -ne $alias.Length -or
        ![Linq.Enumerable]::SequenceEqual([IO.File]::ReadAllBytes($file.FullName), [IO.File]::ReadAllBytes($alias.FullName))) {
        throw 'Release APK and alias are not byte-identical'
    }
    if ((Get-FileHash -LiteralPath $alias.FullName -Algorithm SHA256).Hash -ne $digest) { throw 'Release file changed' }
    [pscustomobject]@{
        BuildSha = $BuildSha
        Version = $Version
        VersionCode = $VersionCode
        ApplicationId = $TsukiApplicationId
        MinSdk = 33
        TargetSdk = 37
        VerifiedApis = @(33,37)
        CertificateSha256 = $TsukiCertificate
        Files = $names
        Size = $file.Length
        ApkSha256 = $digest
    }
}
