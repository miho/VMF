<#
.SYNOPSIS
Native Windows PowerShell equivalent of scripts/publish-central.sh.

.DESCRIPTION
Publishes the version in config/common.properties to Maven Central:
vmf, vmf-runtime, vmf-gradle-plugin (+ marker) from the root build, vmf-jackson, vmf-protobuf and vmf-grpc.

- A -SNAPSHOT version uploads to the Central snapshot repository (no staging,
  no hand-off, does not count toward Central Portal monthly limits).
- A release version uploads to the staging API and hands off as one Portal
  deployment.

.EXAMPLE
.\scripts\publish-central.ps1 -DryRun  # local repositories only, no credentials required
.\scripts\publish-central.ps1
.\scripts\publish-central.ps1 -PublishingType automatic
.\scripts\publish-central.ps1 -PropsPath D:\secrets\gradle.properties
#>
[CmdletBinding()]
param(
    [ValidateSet('user_managed', 'automatic')]
    [string]$PublishingType = 'user_managed',
    [string]$PropsPath = $(if ($env:VMF_PUBLISH_PROPS) { $env:VMF_PUBLISH_PROPS } else { 'F:\gradle.properties' }),
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Push-Location $repoRoot
try {
    $commonProps = Get-Content -Path (Join-Path $repoRoot 'config\common.properties') -Raw
    if ($commonProps -notmatch '(?m)^publication\.version\s*=\s*([^\r\n]+)') {
        throw 'Could not read publication.version from config/common.properties'
    }
    $version = $Matches[1].Trim()
    $rev = (git rev-parse --short HEAD).Trim()
    $task = if ($DryRun) { 'publishAllPublicationsToBuildDirRepository' } else { 'publishAllPublicationsToMavenCentralRepository' }
    Write-Host "==> VMF $version (commit $rev, $task)"

    $dirty = git status --porcelain --untracked-files=no
    if ($dirty) {
        Write-Warning "tracked files have uncommitted changes, the artifacts will not match commit $rev"
    }

    $propArgs = [System.Collections.Generic.List[string]]::new()
    if ($DryRun) {
        $propArgs.Add("-Dmaven.repo.local=$repoRoot/build/central-dry-run/maven")
    } else {
        if (-not (Test-Path -LiteralPath $PropsPath)) {
            throw "Credentials file not found: $PropsPath (mount the drive or pass -PropsPath / set VMF_PUBLISH_PROPS)"
        }

        try {
            $lines = [System.IO.File]::ReadAllLines($PropsPath)
        } catch {
            throw "Cannot read credentials file '$PropsPath': $($_.Exception.Message) (check Windows file permissions or run from the same user/elevation that mounted the drive)"
        }

        $propMap = @{}
        foreach ($rawLine in $lines) {
            $line = $rawLine.TrimStart([char]0xFEFF).Trim()
            if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith('#') -or $line.StartsWith('!')) {
                continue
            }
            $eq = $line.IndexOf('=')
            if ($eq -le 0) { continue }
            $key = $line.Substring(0, $eq).Trim()
            $val = $line.Substring($eq + 1).Trim()
            $propMap[$key] = $val
            $propArgs.Add("-P$key=$val")
        }

        if (-not $propMap.ContainsKey('mavenCentralUsername') -or -not $propMap.ContainsKey('mavenCentralPassword')) {
            throw "Missing mavenCentralUsername or mavenCentralPassword in '$PropsPath' (found keys: $($propMap.Keys -join ', '))"
        }
    }

    # Finish the native checks before any publication task can upload an artifact.
    & .\gradlew.bat --no-daemon :vmf:verifyJavaAot
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # Resolve each standalone build against the matching local artifacts from this checkout.
    foreach ($module in @('.', 'jackson', 'protobuf', 'grpc')) {
        $localTasks = @()
        if ($module -in '.', 'protobuf') { $localTasks += 'publishToMavenLocal' }
        & .\gradlew.bat --no-daemon -p $module @localTasks $task @propArgs
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    if ($DryRun) {
        & .\gradlew.bat --no-daemon -p examples/grpc-polyglot/maven verifyMavenGrpc
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        Write-Host "==> local Maven artifacts ready in each project's build/artifacts (nothing uploaded)."
        return
    }

    if ($version.EndsWith('-SNAPSHOT')) {
        Write-Host '==> SNAPSHOT: no staging hand-off needed; checking https://central.sonatype.com/repository/maven-snapshots/:'
        $artifacts = @('vmf', 'vmf-runtime', 'vmf-gradle-plugin', 'eu.mihosoft.vmf.gradle.plugin', 'vmf-jackson', 'vmf-protobuf', 'vmf-grpc')
        foreach ($a in $artifacts) {
            $url = "https://central.sonatype.com/repository/maven-snapshots/eu/mihosoft/vmf/$a/$version/maven-metadata.xml"
            try {
                [xml]$meta = Invoke-RestMethod -Uri $url -ErrorAction Stop
                $snap = $meta.metadata.versioning.snapshot
                Write-Host ("{0,-32} build {1,-3} {2}" -f $a, $snap.buildNumber, $snap.timestamp)
            } catch {
                Write-Host ("{0,-32} (none or pending)" -f $a)
            }
        }
        return
    }

    $token = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes("$($propMap['mavenCentralUsername']):$($propMap['mavenCentralPassword'])"))
    $headers = @{ Authorization = "Bearer $token" }

    Write-Host '==> staging repositories (open)'
    $openResp = Invoke-RestMethod -Headers $headers -Uri 'https://ossrh-staging-api.central.sonatype.com/manual/search/repositories?state=open'
    $repos = @($openResp.repositories)
    if ($repos.Count -eq 0) {
        throw 'No open staging repository found'
    }
    foreach ($r in $repos) {
        Write-Host "$($r.key) $($r.state) $($r.portal_deployment_id)"
    }
    $repoKey = $repos[0].key

    Write-Host "==> hand-off of $repoKey (publishing_type=$PublishingType)"
    $centralArgs = @(
        '-PsonatypeNamespace=eu.mihosoft',
        "-PrepositoryKey=$repoKey",
        "-PpublishingType=$PublishingType",
        "-PmavenCentralUsername=$($propMap['mavenCentralUsername'])",
        "-PmavenCentralPassword=$($propMap['mavenCentralPassword'])"
    )
    & .\gradlew.bat :vmf:releaseToCentralPortal --no-daemon @centralArgs
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host '==> released repositories'
    $relResp = Invoke-RestMethod -Headers $headers -Uri 'https://ossrh-staging-api.central.sonatype.com/manual/search/repositories?state=released'
    $depId = $null
    foreach ($r in @($relResp.repositories)) {
        Write-Host "$($r.key) $($r.state) $($r.portal_deployment_id)"
        if (-not $depId -and $r.portal_deployment_id -and $r.portal_deployment_id -ne 'None') {
            $depId = $r.portal_deployment_id
        }
    }
    if ($depId) {
        Write-Host "==> deployment $depId"
        $status = Invoke-RestMethod -Method Post -Headers $headers -Uri "https://central.sonatype.com/api/v1/publisher/status?id=$depId"
        Write-Host "state: $($status.deploymentState)"
        Write-Host "purls: $($status.purls -join ', ')"
        if ($status.errors) { Write-Host "errors: $($status.errors)" }
    }
    Write-Host '==> done. Check https://central.sonatype.com/publishing/deployments and the Usage Center.'
} finally {
    Pop-Location
}
