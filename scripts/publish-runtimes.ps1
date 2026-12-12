<#
.SYNOPSIS
Native Windows PowerShell script to pack and publish VMF's C# (NuGet), TypeScript (npm), and Python (PyPI) runtimes.

.DESCRIPTION
Defaults to dry-run (packs and verifies without uploading). Pass -Version <semver-prerelease>
(e.g. 0.5.0-preview.1) to pack/publish a prerelease from a -SNAPSHOT branch without modifying tracked files.

.EXAMPLE
.\scripts\publish-runtimes.ps1 -Version 0.5.0-preview.1
.\scripts\publish-runtimes.ps1 -Mode npm -Version 0.5.0-preview.1 -NpmTag next
.\scripts\publish-runtimes.ps1 -Mode nuget -Version 0.5.0-preview.1
.\scripts\publish-runtimes.ps1 -Mode pypi -Version 0.5.0-preview.1
.\scripts\publish-runtimes.ps1 -Mode all
#>
[CmdletBinding()]
param(
    [ValidateSet('dry-run', 'npm', 'nuget', 'pypi', 'all')]
    [string]$Mode = 'dry-run',
    [string]$Version = '',
    [string]$NpmTag = '',
    [string]$PropsPath = $(if ($env:VMF_PUBLISH_PROPS) { $env:VMF_PUBLISH_PROPS } else { 'F:\gradle.properties' })
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path

function Resolve-PythonExecutable {
    if ($env:VMF_PYTHON -and (Test-Path -LiteralPath $env:VMF_PYTHON)) {
        return $env:VMF_PYTHON
    }
    foreach ($name in @('python3.12', 'python3', 'python')) {
        foreach ($cmd in (Get-Command $name -All -ErrorAction SilentlyContinue)) {
            if ($cmd.Source -and ($cmd.Source -notmatch 'WindowsApps')) {
                return $cmd.Source
            }
        }
    }
    foreach ($rel in @('.local\bin\python3.12.exe', '.local\bin\python3.11.exe', '.local\bin\python3.exe', '.local\bin\python.exe')) {
        $candidate = Join-Path $HOME $rel
        if (Test-Path -LiteralPath $candidate) {
            return $candidate
        }
    }
    throw 'Could not locate Python 3.10+ executable. Set VMF_PYTHON or add python to PATH.'
}

Push-Location $repoRoot
try {
    $commonProps = Get-Content -Path (Join-Path $repoRoot 'config\common.properties') -Raw
    if ($commonProps -notmatch '(?m)^publication\.version\s*=\s*([^\r\n]+)') {
        throw 'Could not read publication.version from config/common.properties'
    }
    $baseVersion = $Matches[1].Trim()
    $gradleArgs = [System.Collections.Generic.List[string]]::new()
    if ($Version) {
        if ($Version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+-[0-9A-Za-z.-]+$' -or $Version.EndsWith('-SNAPSHOT')) {
            throw "-Version must be a valid SemVer 2.0 prerelease (e.g. 0.5.0-preview.1), got '$Version'"
        }
        $targetVersion = $Version
        $gradleArgs.Add("-PvmfRuntimeVersion=$Version")
    } else {
        $targetVersion = $baseVersion
    }

    $pythonExe = Resolve-PythonExecutable
    $wheelScript = Join-Path $repoRoot 'python-runtime\build_wheel.py'
    $pep440Version = (& $pythonExe $wheelScript --pep440 $targetVersion).Trim()
    if ($LASTEXITCODE -ne 0 -or -not $pep440Version) {
        throw "Could not convert version '$targetVersion' to PEP 440"
    }

    $rev = (git rev-parse --short HEAD).Trim()
    Write-Host "==> target runtimes for VMF $targetVersion (pep440=$pep440Version, commit $rev, mode=$Mode)"

    $dirty = git status --porcelain --untracked-files=no
    if ($dirty) {
        Write-Warning "tracked files have uncommitted changes, the packages will not match commit $rev"
    }

    if ($Mode -ne 'dry-run') {
        if ($targetVersion.EndsWith('-SNAPSHOT')) {
            throw "Refusing to publish -SNAPSHOT version '$targetVersion' to npm/NuGet/PyPI; pass -Version 0.5.0-preview.1 or run from a release tag."
        }
        if ($targetVersion.Contains('-') -and -not $NpmTag) {
            $NpmTag = 'next'
        }
    }

    Write-Host '==> packing C#, TypeScript, and Python runtimes'
    if ($Mode -in 'dry-run', 'nuget', 'all') {
        $gradleArgs.Add(':vmf:verifyPackedCSharpRuntime')
    }
    & .\gradlew.bat --no-daemon :vmf:packCSharpRuntime :vmf:packTypeScriptRuntime :vmf:packPythonRuntime @gradleArgs
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $outDir = Join-Path $repoRoot 'core\build\target-runtimes'
    $nupkg = Join-Path $outDir "Mihosoft.Vmf.Runtime.$targetVersion.nupkg"
    $snupkg = Join-Path $outDir "Mihosoft.Vmf.Runtime.$targetVersion.snupkg"
    $tgz = Join-Path $outDir "mihosoft-vmf-runtime-$targetVersion.tgz"
    $whl = Join-Path $outDir "mihosoft_vmf_runtime-$pep440Version-py3-none-any.whl"

    if (-not (Test-Path -LiteralPath $nupkg)) { throw "Missing NuGet package: $nupkg" }
    if (-not (Test-Path -LiteralPath $tgz)) { throw "Missing npm tarball: $tgz" }
    if (-not (Test-Path -LiteralPath $whl)) { throw "Missing Python wheel: $whl" }

    if ($Mode -eq 'dry-run') {
        Write-Host '==> NuGet packages ready:'
        Get-Item $nupkg | Format-Table Name, Length -AutoSize
        if (Test-Path -LiteralPath $snupkg) {
            Get-Item $snupkg | Format-Table Name, Length -AutoSize
        }
        Write-Host '==> Python wheel ready:'
        Get-Item $whl | Format-Table Name, Length -AutoSize
        & $pythonExe $wheelScript --verify $whl --version $targetVersion
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        & $pythonExe -m twine --version 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) {
            & $pythonExe -m twine check --strict $whl
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }
        Write-Host '==> npm publish --dry-run:'
        $dryTag = $NpmTag
        if (-not $dryTag -and $targetVersion.Contains('-')) { $dryTag = 'next' }
        if ($dryTag) {
            & npm publish $tgz --access public --tag $dryTag --dry-run
        } else {
            & npm publish $tgz --access public --dry-run
        }
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        Write-Host '==> dry-run complete (nothing uploaded).'
        return
    }

    $propMap = @{}
    if (Test-Path -LiteralPath $PropsPath) {
        foreach ($rawLine in [System.IO.File]::ReadAllLines($PropsPath)) {
            $line = $rawLine.TrimStart([char]0xFEFF).Trim()
            if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith('#') -or $line.StartsWith('!')) { continue }
            $eq = $line.IndexOf('=')
            if ($eq -le 0) { continue }
            $propMap[$line.Substring(0, $eq).Trim()] = $line.Substring($eq + 1).Trim()
        }
    }

    if ($Mode -eq 'npm' -or $Mode -eq 'all') {
        $token = if ($env:NPM_TOKEN) { $env:NPM_TOKEN } elseif ($propMap.ContainsKey('npm.token')) { $propMap['npm.token'] } else { '' }
        Write-Host "==> publishing @mihosoft/vmf-runtime@$targetVersion to npmjs.org (tag=$(if ($NpmTag) { $NpmTag } else { 'latest' }))"
        $tmpNpmrc = $null
        try {
            $prevConfig = $env:NPM_CONFIG_USERCONFIG
            if ($token) {
                $tmpNpmrc = [System.IO.Path]::GetTempFileName()
                [System.IO.File]::WriteAllText($tmpNpmrc, "//registry.npmjs.org/:_authToken=$token`n", [System.Text.UTF8Encoding]::new($false))
                $env:NPM_CONFIG_USERCONFIG = $tmpNpmrc
            }
            if ($NpmTag) {
                & npm publish $tgz --access public --tag $NpmTag
            } else {
                & npm publish $tgz --access public
            }
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        } finally {
            if ($tmpNpmrc) {
                $env:NPM_CONFIG_USERCONFIG = $prevConfig
                Remove-Item -LiteralPath $tmpNpmrc -Force -ErrorAction SilentlyContinue
            }
        }
    }

    if ($Mode -eq 'nuget' -or $Mode -eq 'all') {
        $apiKey = if ($env:NUGET_API_KEY) { $env:NUGET_API_KEY } elseif ($propMap.ContainsKey('nuget.apiKey')) { $propMap['nuget.apiKey'] } else { '' }
        if (-not $apiKey) {
            throw "Missing NuGet API key: set NUGET_API_KEY, add nuget.apiKey=... to '$PropsPath', or use GitHub Actions Trusted Publishing (.github/workflows/publish-runtimes.yml)."
        }
        Write-Host "==> pushing Mihosoft.Vmf.Runtime.$targetVersion.nupkg (+ symbols if present) to NuGet.org"
        & dotnet nuget push $nupkg --api-key $apiKey --source https://api.nuget.org/v3/index.json --skip-duplicate
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        if (Test-Path -LiteralPath $snupkg) {
            & dotnet nuget push $snupkg --api-key $apiKey --source https://api.nuget.org/v3/index.json --skip-duplicate
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }
    }

    if ($Mode -eq 'pypi' -or $Mode -eq 'all') {
        $pypiToken = if ($env:PYPI_API_TOKEN) { $env:PYPI_API_TOKEN } elseif ($propMap.ContainsKey('pypi.token')) { $propMap['pypi.token'] } else { '' }
        if (-not $pypiToken) {
            throw "Missing PyPI API token: set PYPI_API_TOKEN, add pypi.token=... to '$PropsPath', or use GitHub Actions Trusted Publishing (.github/workflows/publish-runtimes.yml)."
        }
        & $pythonExe $wheelScript --verify $whl --version $targetVersion
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        Write-Host "==> publishing mihosoft-vmf-runtime==$pep440Version to PyPI"
        $uvCmd = Get-Command uv -ErrorAction SilentlyContinue
        if ($uvCmd) {
            $prevUvToken = $env:UV_PUBLISH_TOKEN
            try {
                $env:UV_PUBLISH_TOKEN = $pypiToken
                & $uvCmd.Source publish --check-url https://pypi.org/simple/ $whl
                if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            } finally {
                $env:UV_PUBLISH_TOKEN = $prevUvToken
            }
        } else {
            & $pythonExe -m twine --version 2>$null | Out-Null
            if ($LASTEXITCODE -ne 0) {
                throw "Neither 'uv' nor 'twine' is installed. Install one (e.g. 'pip install twine' or 'scoop install uv'), or use GitHub Actions Trusted Publishing (.github/workflows/publish-runtimes.yml)."
            }
            $prevUser = $env:TWINE_USERNAME
            $prevPass = $env:TWINE_PASSWORD
            try {
                $env:TWINE_USERNAME = '__token__'
                $env:TWINE_PASSWORD = $pypiToken
                & $pythonExe -m twine upload --non-interactive --skip-existing $whl
                if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            } finally {
                $env:TWINE_USERNAME = $prevUser
                $env:TWINE_PASSWORD = $prevPass
            }
        }
    }

    Write-Host '==> done.'
} finally {
    Pop-Location
}
