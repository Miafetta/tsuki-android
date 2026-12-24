#Requires -Version 7.0
# Remote operations are only called from explicit draft and publication modes.
$repository = 'Miafetta/tsuki-android'
$repositoryUrl = "https://github.com/$repository"
$releasesApi = "repos/$repository/releases"

function Invoke-PublishGh([string[]]$Arguments, [string]$Destination) {
    # Stream octet responses directly to disk, including on PowerShell versions before 7.4.
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = (Get-Command gh -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    $start.Environment['GH_HOST'] = 'github.com'
    $start.Environment['GH_PROMPT_DISABLED'] = '1'
    $start.Environment['GH_NO_UPDATE_NOTIFIER'] = '1'
    foreach ($value in $Arguments) { $start.ArgumentList.Add($value) }
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    $stream = $null
    try {
        if ($Destination) { $stream = [IO.File]::Open($Destination, [IO.FileMode]::CreateNew) }
        if (!$process.Start()) { throw 'Failed to start gh' }
        $errors = $process.StandardError.ReadToEndAsync()
        if ($stream) { $copy = $process.StandardOutput.BaseStream.CopyToAsync($stream) }
        else { $text = $process.StandardOutput.ReadToEndAsync() }
        $process.WaitForExit()
        $null = $errors.GetAwaiter().GetResult()
        if ($stream) { $null = $copy.GetAwaiter().GetResult() }
        else { $result = $text.GetAwaiter().GetResult() }
        if ($process.ExitCode -ne 0) { throw "gh failed (exit $($process.ExitCode)). Check remote state before retrying." }
        if (!$stream) { return $result.Trim() }
    } finally {
        if ($stream) { $stream.Dispose() }
        $process.Dispose()
    }
}

function Get-PublishAccount {
    $login = Invoke-PublishGh @('api','user','--jq','.login')
    $repo = Invoke-PublishGh @('repo','view',$repository,'--json','nameWithOwner,url,viewerPermission') | ConvertFrom-Json
    if ($login -cnotmatch '\A[a-zA-Z0-9-]+\z' -or $repo.nameWithOwner -cne $repository -or $repo.url -cne $repositoryUrl -or
        $repo.viewerPermission -cnotin 'ADMIN','MAINTAIN','WRITE') { throw 'Invalid repository or account permissions' }
    return $login
}

function Get-PushedTag {
    $ref = "refs/tags/$tag"
    $type = Invoke-ReleaseCommand git ($git + @('cat-file','-t',$ref))
    $object = Invoke-ReleaseCommand git ($git + @('rev-parse',$ref))
    $peeled = Invoke-ReleaseCommand git ($git + @('rev-parse',"$ref^{commit}"))
    if ($type -cne 'tag' -or $object -cnotmatch '\A[0-9a-f]{40}\z' -or $peeled -cne $buildSha) {
        throw 'Expected annotated candidate tag'
    }
    $lines = (Invoke-ReleaseCommand git ($git + @('ls-remote','--exit-code','origin','refs/heads/main',$ref,"$ref^{}"))) -split '\r?\n'
    if ($lines.Count -ne 3 -or $lines -cnotcontains "$buildSha$([char]9)refs/heads/main" -or
        $lines -cnotcontains "$object$([char]9)$ref" -or $lines -cnotcontains "$buildSha$([char]9)$ref^{}") {
        throw 'Remote main or tag mismatch'
    }
    return $object
}

function Get-ExistingRelease {
    $json = Invoke-PublishGh @('api',"$($releasesApi)?per_page=100",'--paginate','--slurp')
    $pages = ConvertFrom-Json -InputObject $json -NoEnumerate
    if ($pages -isnot [array] -or !$pages.Count) { throw 'Invalid release list' }
    $found = $null
    foreach ($page in $pages) {
        if ($page -isnot [array]) { throw 'Invalid release page' }
        foreach ($release in $page) {
            if ($release.tag_name -match '\Av?([0-9]+\.[0-9]+\.[0-9]+)\z' -and $release.tag_name -cne $tag -and
                [version]$Matches[1] -ge [version]$Version) { throw 'A conflicting or newer release exists' }
            if ($release.tag_name -eq $tag -or $release.name -eq $title) {
                if ($found -or $release.tag_name -cne $tag -or $release.draft -isnot [bool] -or !$release.draft) {
                    throw 'Conflicting or published release exists'
                }
                $found = [string]$release.id
                if ($found -cnotmatch '\A[1-9][0-9]{0,18}\z') { throw 'Missing release ID' }
            }
        }
    }
    return $found
}

function Assert-DownloadedAsset($AssetId) {
    $parent = Join-Path $projectRoot 'build/verification'
    $path = Join-Path $parent ("asset-" + [guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path $path
    $destination = Join-Path $path 'asset.apk'
    try {
        $null = Invoke-PublishGh @('api',"$releasesApi/assets/$AssetId",'-H','Accept: application/octet-stream') $destination
        if ((Get-ReleaseFile $destination).Length -ne $verification.Size -or
            (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash -ne $verification.ApkSha256) {
            throw 'Downloaded asset digest mismatch'
        }
    } finally {
        if (Test-Path -LiteralPath $destination) { Remove-Item -LiteralPath $destination }
        Remove-Item -LiteralPath $path
    }
}

function Get-MissingAssets($Release) {
    if ($Release.assets -isnot [array]) { throw 'Missing release asset list' }
    $seen = @()
    $ids = @()
    foreach ($asset in $Release.assets) {
        $name = $asset.name
        $id = [string]$asset.id
        if ($verification.Files -cnotcontains $name -or $seen -ccontains $name -or $ids -contains $id -or
            $id -cnotmatch '\A[1-9][0-9]{0,18}\z' -or $asset.state -cne 'uploaded' -or
            [string]$asset.size -cne [string]$verification.Size) { throw 'Invalid or conflicting release asset' }
        if (!$Release.draft -and $asset.browser_download_url -cne "$repositoryUrl/releases/download/$tag/$name") {
            throw 'Unexpected public asset URL'
        }
        if (!$asset.digest) { Assert-DownloadedAsset $id }
        elseif ($asset.digest -cne "sha256:$($verification.ApkSha256)") { throw 'Asset digest mismatch' }
        $seen += $name
        $ids += $id
    }
    foreach ($expected in $verification.Files) {
        if ($seen -cnotcontains $expected) { Join-Path $directory $expected }
    }
}

function Get-CheckedRelease([bool]$Draft) {
    $record = Invoke-PublishGh @('api',"$releasesApi/$ReleaseId") | ConvertFrom-Json
    $fields = 'id,name,tagName,url,isDraft,isPrerelease'
    $view = Invoke-PublishGh @('release','view',$tag,'-R',$repository,'--json',$fields) | ConvertFrom-Json
    if ([string]$record.id -cne $ReleaseId -or !$record.node_id -or $view.id -cne $record.node_id -or
        $record.tag_name -cne $tag -or $view.tagName -cne $tag -or $record.name -cne $title -or $view.name -cne $title -or
        $record.draft -isnot [bool] -or $record.draft -ne $Draft -or $view.isDraft -isnot [bool] -or $view.isDraft -ne $Draft -or
        $record.prerelease -isnot [bool] -or $record.prerelease -or $view.isPrerelease -isnot [bool] -or $view.isPrerelease -or
        $record.target_commitish -cnotin 'main',$buildSha -or $record.author.login -cne $account) {
        throw 'Release ID, draft state, tag, title or author mismatch'
    }
    if (![string]::Equals((ConvertTo-ReleaseBody $record.body),$body,[StringComparison]::Ordinal)) { throw 'Release body mismatch' }
    $draftUrl = "\A$([regex]::Escape($repositoryUrl))/releases/(?:untagged/[a-zA-Z0-9_-]+|tag/untagged-[0-9a-f]{20})\z"
    if (![string]::Equals($record.html_url,$view.url,[StringComparison]::Ordinal) -or
        (![string]::Equals($record.html_url,"$repositoryUrl/releases/tag/$tag",[StringComparison]::Ordinal) -and
            (!$Draft -or $record.html_url -cnotmatch $draftUrl))) {
        throw 'Release URL mismatch'
    }
    return $record
}
