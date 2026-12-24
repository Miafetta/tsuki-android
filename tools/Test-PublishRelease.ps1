#Requires -Version 7.0
# Work only on isolated copies, replacing both the release verifier and every external command.
$ErrorActionPreference = 'Stop'
$root = Join-Path (Split-Path -Parent $PSScriptRoot) 'build/verification'
$temp = Join-Path $root ("mock-publish-" + [guid]::NewGuid().ToString('N'))
$tools = Join-Path $temp 'tools'
$null = [IO.Directory]::CreateDirectory($tools)
$entry = Join-Path $tools 'Publish-Release.ps1'
$commit = 'a' * 40
$version = '8.9.10'
$candidate = @{ Version = $version }
$directory = Join-Path $temp "build/verification/v$version-$commit"
$fixture = [pscustomobject]@{ BuildSha = $commit; Version = $version; VersionCode = 123; Size = 7
    Files = @('Tsuki-8.9.10-release.apk','Tsuki.apk'); ApkSha256 = 'b' * 64; CertificateSha256 = 'c' * 64 }
$state = @{ gh = 0; create = 0; upload = 0; patch = 0; download = 0; exists = $false; draft = $true; missing = $false }
$tests = 0
$originalPath = $env:PATH

function Confirm-Failure([string]$Case, [scriptblock]$Action, [string]$Expected) {
    $script:tests++
    try { $null = & $Action } catch {
        if ($_.Exception.Message -notmatch $Expected) { throw "$Case failed unexpectedly ($($_.Exception.Message))" }
        return
    }
    throw "Unexpected success in $Case"
}

function Test-GhStreams {
    $copy = Join-Path $tools 'PublishChecks.ps1'
    $source = Get-Content -Raw -LiteralPath $copy
    $pattern = '(?m)^    \$start\.FileName = .*Get-Command gh .*$'
    if ($source -notmatch $pattern) { throw 'Could not isolate gh' }
    $source = $source -replace $pattern, '    $$start.FileName = Join-Path $$PSHOME $$shell'
    $shell = if ($IsWindows) { 'pwsh.exe' } else { 'pwsh' }
    Set-Content -LiteralPath $copy -Value $source
    . $copy
    $prefix = @('-NoProfile','-NonInteractive','-Command')
    Confirm-Failure 'native' { Invoke-PublishGh ($prefix + 'exit 17') } 'gh failed \(exit 17\)'
    $binary = Join-Path $temp 'download.bin'
    Invoke-PublishGh ($prefix + '[Console]::OpenStandardOutput().Write([byte[]](0,255,13,10),0,4)') $binary
    if (([IO.File]::ReadAllBytes($binary) -join ',') -ne '0,255,13,10') { throw 'Changed binary response' }
}

try {
    $env:PATH = ''
    foreach ($name in 'Publish-Release','PublishChecks','ReleaseChecks') {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot "$name.ps1") -Destination $tools
    }
    Test-GhStreams
    Set-Content -LiteralPath (Join-Path $tools 'Verify-Release.ps1') -Value @'
param($Apk,$Version,$VersionCode,$ApplicationId,$CertificateSha256,$BuildSha)
if ($BuildSha -cne $commit -or $VersionCode -ne 123 -or $Version -cne '8.9.10') { throw 'Wrong verification parameters' }
foreach ($name in $fixture.Files) { $null = Get-ReleaseFile (Join-Path (Split-Path -Parent $Apk) $name) }
$fixture
'@
    Add-Content -LiteralPath (Join-Path $tools 'ReleaseChecks.ps1') -Value @'
function Invoke-ReleaseCommand($Tool,$Arguments) {
    if ($Tool -ne 'git') { throw 'Unexpected native command' }
    $command = $Arguments -join ' '
    $tagObject = 'd' * 40
    switch -Regex ($command) {
        'rev-parse --show-toplevel' { return $temp }
        'remote get-url' {
            if ($Case -eq 'push-url' -and $command -match '--push') { return 'invalid' }
            return 'https://github.com/Miafetta/tsuki-android.git'
        }
        'rev-parse HEAD' { return $commit }
        'status' { if ($Case -eq 'dirty') { return ' M file' }; return '' }
        'symbolic-ref' { if ($Case -eq 'branch') { return 'other' }; return 'main' }
        'cat-file -t' { if ($Case -eq 'lightweight') { return 'commit' }; return 'tag' }
        'rev-parse refs/tags/.*commit' { return $commit }
        'rev-parse refs/tags/' { return $tagObject }
        'ls-remote' {
            $main = if ($Case -eq 'old-main') { 'e' * 40 } else { $commit }
            $peeled = if ($Case -eq 'old-tag') { 'e' * 40 } else { $commit }
            return @("$main$([char]9)refs/heads/main","$tagObject$([char]9)refs/tags/v8.9.10",
                "$peeled$([char]9)refs/tags/v8.9.10^{}") -join [Environment]::NewLine
        }
        default { throw 'Unexpected Git command' }
    }
}
'@

    Add-Content -LiteralPath (Join-Path $tools 'PublishChecks.ps1') -Value @'
function Invoke-PublishGh($Arguments, $Destination) {
    $state.gh++
    if ($Case -eq 'exit-code') { throw 'gh failed (exit 17)' }
    $command = $Arguments -join ' '
    $url = 'https://github.com/Miafetta/tsuki-android'
    $tag = 'v8.9.10'
    $title = 'Tsuki 8.9.10'
    $versioned = Join-Path $directory $fixture.Files[0]
    $alias = Join-Path $directory $fixture.Files[1]
    if ($command -match '^release (create|view|upload) ' -and $command -notmatch '-R Miafetta/tsuki-android') {
        throw 'Missing repository'
    }
    $record = @{
        draft = $state.draft; prerelease = ($Case -eq 'prerelease')
        tag_name = $tag; target_commitish = 'main'; name = $title; id = 1234; node_id = 'node'
        html_url = "$url/releases/tag/$tag"; body = $notesText; author = @{ login = 'maintainer' }
    }
    if ($Case -eq 'author') { $record.author.login = 'someone' }
    if ($Case -eq 'notes') { $record.body = 'other' }
    if ($Case -eq 'tag-mismatch') { $record.tag_name = 'v8.9.9' }
    $draftUrl = "$url/releases/tag/untagged-0123456789abcdefabcd"
    switch ($Case) {
        'draft-url' { $record.html_url = $draftUrl }
        'public-draft-url' { $record.html_url = $draftUrl }
        'legacy-url' { $record.html_url = "$url/releases/untagged/legacy_1-2" }
        'bad-suffix' { $record.html_url = $draftUrl + 'a' }
        'bad-hex' { $record.html_url = $draftUrl.Replace('abcd','ABCD') }
        'bad-domain' { $record.html_url = $draftUrl.Replace('github.com','github.com.example.org') }
    }
    switch -Regex ($command) {
        '^api user' { return 'maintainer' }
        '^repo view Miafetta/tsuki-android ' {
            $permission = if ($Case -eq 'permission') { 'READ' } else { 'ADMIN' }
            $name = if ($Case -eq 'repo') { 'other/app' } else { 'Miafetta/tsuki-android' }
            return @{ nameWithOwner = $name; viewerPermission = $permission; url = $url } | ConvertTo-Json
        }
        '^release create ' {
            if ($state.exists -or $Arguments[-2] -ne $versioned -or $Arguments[-1] -ne $alias -or
                $Arguments.Count -ne 13 -or $command -notmatch '--verify-tag --draft --title Tsuki 8.9.10 --notes-file ') {
                throw 'Unexpected create arguments'
            }
            $state.create++
            if ($Case -eq 'timeout') { throw 'gh exit 1' }
            $state.exists = $true
            if ($Case -eq 'partial') { $state.missing = $true; throw 'gh exit 1' }
            return $record.html_url
        }
        '^release upload ' {
            if (!$state.missing -or $Arguments.Count -ne 6 -or $Arguments[-1] -ne $alias) { throw 'Unsafe upload' }
            $state.missing = $false
            $state.upload++
            return ''
        }
        '^release view ' {
            $node = if ($Case -eq 'node') { 'another' } else { 'node' }
            if ($Case -eq 'url-mismatch') { $record.html_url = $draftUrl }
            return @{ id = $node; name = $title; tagName = $tag; isDraft = $state.draft
                isPrerelease = $false; url = $record.html_url } | ConvertTo-Json
        }
        default { Get-MockReleaseResponse }
    }
}
function Get-MockReleaseResponse {
    switch -Regex ($command) {
        '^api repos/Miafetta/tsuki-android/releases\?per_page=100 --paginate --slurp' {
            if ($Case -eq 'newer') { return '[[{"tag_name":"v9.0.0"}]]' }
            if (!$state.exists) { return '[[]]' }
            return '[[' + ($record | ConvertTo-Json) + ']]'
        }
        '^api repos/Miafetta/tsuki-android/releases/1234 --method PATCH -F draft=false -f make_latest=true$' {
            if (!$state.draft -or $state.missing) { throw 'Unsafe patch' }
            $state.draft = $false
            $state.patch++
            return '{}'
        }
        '^api repos/Miafetta/tsuki-android/releases/(1234|latest)$' {
            if ($Case -eq 'wrong-latest' -and $command.EndsWith('/latest')) { return '{"id":111,"tag_name":"v8.9.9"}' }
            $record.assets = @()
            foreach ($name in $fixture.Files) {
                if ($name -eq 'Tsuki.apk' -and ($state.missing -or $Case -eq 'missing')) { continue }
                $asset = @{ name = $name; id = 10 + $record.assets.Count; size = 7; state = 'uploaded'
                    digest = "sha256:$($fixture.ApkSha256)"; browser_download_url = "$url/releases/download/$tag/$name" }
                if ($Case -eq 'download') { $asset.digest = $null }
                if ($Case -eq 'replaced') { $asset.id += 10 }
                if ($Case -eq 'bad-download') { $asset.digest = $null }
                if ($Case -eq 'digest') { $asset.digest = 'sha256:bad' }
                if ($Case -eq 'wrong-state') { $asset.state = 'starter' }
                if ($Case -eq 'size') { $asset.size = 12 }
                $record.assets += $asset
            }
            if ($Case -eq 'extra') { $record.assets += @{name = 'other.apk'} }
            return $record | ConvertTo-Json -Depth 5
        }
        '^api repos/Miafetta/tsuki-android/releases/assets/(10|11) -H Accept: application/octet-stream$' {
            if (!$Destination) { throw 'Missing binary destination' }
            $state.download++
            [IO.File]::Copy($versioned, $Destination)
            if ($Case -eq 'bad-download') { [IO.File]::WriteAllText($Destination,'changed') }
            return ''
        }
        default { throw 'Unexpected gh command' }
    }
}
'@
    $null = [IO.Directory]::CreateDirectory((Join-Path $temp 'app'))
    Set-Content -LiteralPath (Join-Path $temp 'app/build.gradle.kts') -Value @(
        'applicationId = "cafe.miafetta.tsuki"', 'versionCode = 123', 'versionName = "8.9.10"', 'minSdk = 33', 'targetSdk = 37')
    $draft = { & $entry @candidate -DraftOnly }
    $resume = { & $entry @candidate -DraftOnly -ReleaseId 1234 }
    $publish = { & $entry @candidate -Publish -ReleaseId 1234 }
    $null = & $entry @candidate
    $null = & $entry @candidate -WhatIf
    if ((Test-Path -LiteralPath $directory) -or $state.gh) { throw 'Preview side effect' }
    Confirm-Failure 'conflict' { & $entry @candidate -WhatIf -DraftOnly } 'mode'
    Confirm-Failure 'no-id' { & $entry @candidate -Publish } 'ID'
    Confirm-Failure 'bad-id' { & $entry @candidate -Publish -ReleaseId '../1234' } 'ID'
    Confirm-Failure 'bad-version' { & $entry -Version '../../other' } 'version'
    $null = [IO.Directory]::CreateDirectory($directory)
    Set-Content -LiteralPath (Join-Path $directory $fixture.Files[0]) -Value 'fixture' -NoNewline
    $fixture.ApkSha256 = (Get-FileHash -LiteralPath (Join-Path $directory $fixture.Files[0])).Hash.ToLowerInvariant()
    $notesText = "中文 Release notes $commit $($fixture.ApkSha256) $($fixture.CertificateSha256)"
    Set-Content -LiteralPath (Join-Path $directory 'release-notes.md') -Value $notesText
    Confirm-Failure 'local-missing' $draft 'file'
    Set-Content -LiteralPath (Join-Path $directory $fixture.Files[1]) -Value 'fixture' -NoNewline
    $null = & $entry @candidate -VerifyOnly -Artifacts $directory
    $null = & $entry @candidate -WhatIf
    $null = & $entry @candidate -WhatIf -Artifacts $directory
    if ($state.gh -or @(Get-ChildItem -LiteralPath $directory).Count -ne 3) { throw 'Local mode side effect' }
    foreach ($caseName in 'dirty','branch','push-url','lightweight','old-main','old-tag','repo','permission','exit-code') {
        Confirm-Failure $caseName $draft 'candidate|main|push|tag|repository|permission|exit'
    }
    $state.exists = $true
    Confirm-Failure 'existing' $draft 'exist|conflict'
    Confirm-Failure 'newer' $draft 'exist|conflict'
    Confirm-Failure 'foreign' $resume 'request'
    $state.exists = $false
    if ($state.create -or $state.upload -or $state.patch) { throw 'Unexpected write during preflight' }
    Confirm-Failure 'timeout' $draft 'exit|uncertain'
    Confirm-Failure 'partial' $draft 'exit|uncertain'
    Confirm-Failure 'retry' $draft 'exist|conflict'
    Confirm-Failure 'foreign-id' { & $entry @candidate -DraftOnly -ReleaseId 9876 } 'ID'
    Confirm-Failure 'unverified' $publish 'receipt|verified'
    Confirm-Failure 'digest' $resume 'digest'
    foreach ($mode in 'bad-suffix','bad-hex','bad-domain','url-mismatch') {
        Confirm-Failure $mode $resume 'Release URL mismatch'
    }
    if ($state.upload) { throw 'Uploaded before checking existing assets' }
    $case = 'draft-url'
    $verified = & $resume
    if ($state.create -ne 2 -or $state.upload -ne 1 -or $verified.ReleaseId -ne 1234) { throw 'Unsafe recovery' }
    if (!$verified.IsDraft -or !$verified.Url.EndsWith('/releases/tag/untagged-0123456789abcdefabcd')) { throw 'Wrong draft URL' }
    $case = 'legacy-url'
    $null = & $resume
    $case = ''
    Confirm-Failure 'duplicate' $draft 'exist|receipt'
    Confirm-Failure 'replaced' $publish 'receipt'
    Confirm-Failure 'bad-download' $publish 'digest'
    $notesFile = Join-Path $directory 'release-notes.md'
    Set-Content -LiteralPath $notesFile -Value "$notesText modified"
    Confirm-Failure 'changed-notes' $publish 'request'
    Set-Content -LiteralPath $notesFile -Value $notesText
    foreach ($mode in 'digest','missing','extra','wrong-state','size','node','author','notes','prerelease','tag-mismatch') {
        Confirm-Failure $mode $publish 'digest|asset|draft|release|tag|body|author'
    }
    if ($state.upload -ne 1 -or $state.patch) { throw 'Unexpected write on conflict' }
    $case = 'download'
    $published = & $publish
    if (!$state.download -or $state.patch -ne 1 -or $published.IsDraft) { throw 'Publication checks missed' }
    Confirm-Failure 'already-public' $publish 'published|draft|exist'
    if ($state.patch -ne 1) { throw 'Duplicate publication' }
    $fresh = (New-Item -ItemType Directory -Path (Join-Path $temp 'fresh')).FullName
    foreach ($name in 'release-notes.md','Tsuki.apk','Tsuki-8.9.10-release.apk') {
        Copy-Item -LiteralPath (Join-Path $directory $name) -Destination $fresh
    }
    $case = ''
    $state.exists = $false
    $state.draft = $true
    $created = & $entry @candidate -DraftOnly -Artifacts $fresh
    if (!$created.IsDraft -or $state.create -ne 3 -or $state.upload -ne 1) { throw 'Unexpected creation' }
    Confirm-Failure 'public-draft-url' { & $entry @candidate -Publish -ReleaseId 1234 -Artifacts $fresh } '已公开，验证异常.*URL'
    $state.draft = $true
    Confirm-Failure 'wrong-latest' { & $entry @candidate -Publish -ReleaseId 1234 -Artifacts $fresh } '已公开，验证异常.*Latest'
    if ($state.patch -ne 3) { throw 'Missing publish action' }
    Write-Output "PASS simulated preview, recovery, publication and $tests negative checks"
} finally {
    $env:PATH = $originalPath
    $target = (Resolve-Path -LiteralPath $temp).Path
    if ((Split-Path -Parent $target) -ne [IO.Path]::GetFullPath($root) -or
        (Split-Path -Leaf $target) -notmatch '^mock-publish-[a-f0-9]{32}$') { throw 'Unexpected temporary path' }
    Remove-Item -LiteralPath $target -Recurse -Force
}
