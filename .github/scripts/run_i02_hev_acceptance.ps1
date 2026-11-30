[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]] $GateArguments
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$windowsApps = [IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'Microsoft\WindowsApps')).TrimEnd('\')

function Test-WindowsAppsAlias([string] $Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return $true }
    try {
        $resolved = [IO.Path]::GetFullPath($Path)
        return $resolved.StartsWith($windowsApps + '\', [StringComparison]::OrdinalIgnoreCase)
    } catch { return $true }
}

function Test-PythonExecutable([string] $Path) {
    if ([string]::IsNullOrWhiteSpace($Path) -or !(Test-Path -LiteralPath $Path -PathType Leaf) -or (Test-WindowsAppsAlias $Path)) { return $false }
    try {
        $probe = & $Path -I -c "import sys; print('%d.%d' % sys.version_info[:2])" 2>$null
        if ($LASTEXITCODE -ne 0 -or $probe -notmatch '^\d+\.\d+$') { return $false }
        $parts = $probe -split '\.' | ForEach-Object { [int] $_ }
        return ($parts[0] -gt 3 -or ($parts[0] -eq 3 -and $parts[1] -ge 10))
    } catch { return $false }
}

$candidates = [System.Collections.Generic.List[string]]::new()
if ($env:GATE_PYTHON) { $candidates.Add($env:GATE_PYTHON) }

# The Python launcher lists registered real installations; never execute a bare `python` alias.
$pyLauncher = Get-Command py.exe -ErrorAction SilentlyContinue | Select-Object -First 1
if ($pyLauncher) {
    try {
        $launcherOutput = & $pyLauncher.Source -0p 2>$null
        foreach ($line in $launcherOutput) {
            if ($line -match '([A-Za-z]:\\.*?python(?:w)?\.exe)\s*$') { $candidates.Add($Matches[1].Trim('"')) }
        }
    } catch { }
}

# Common per-user and machine-wide installation roots cover PCs without the launcher.
$roots = @(
    (Join-Path $env:LOCALAPPDATA 'Programs\Python'),
    $env:ProgramFiles,
    ${env:ProgramFiles(x86)}
) | Where-Object { $_ -and (Test-Path -LiteralPath $_) }
foreach ($root in $roots) {
    Get-ChildItem -LiteralPath $root -Directory -Filter 'Python*' -ErrorAction SilentlyContinue |
        ForEach-Object { $candidates.Add((Join-Path $_.FullName 'python.exe')) }
}

# Search PATH directories directly as well as PowerShell command resolution; this catches
# standard system/user installs even when an alias/function named `python` shadows them.
foreach ($directory in ($env:PATH -split [IO.Path]::PathSeparator)) {
    if ([string]::IsNullOrWhiteSpace($directory)) { continue }
    $pathCandidate = Join-Path $directory 'python.exe'
    if (Test-Path -LiteralPath $pathCandidate -PathType Leaf) { $candidates.Add($pathCandidate) }
}

# Command discovery is a final fallback; execution probes reject disabled Store aliases.
Get-Command python.exe -All -ErrorAction SilentlyContinue | ForEach-Object { $candidates.Add($_.Source) }
Get-Command python -All -ErrorAction SilentlyContinue | ForEach-Object { $candidates.Add($_.Source) }

$python = $null
$pythonProbeFailures = [System.Collections.Generic.List[string]]::new()
foreach ($candidate in $candidates | Select-Object -Unique) {
    if (Test-WindowsAppsAlias $candidate) {
        $pythonProbeFailures.Add("${candidate}: rejected WindowsApps alias")
        continue
    }
    if (!(Test-Path -LiteralPath $candidate -PathType Leaf)) {
        $pythonProbeFailures.Add("${candidate}: executable file not found")
        continue
    }
    if (Test-PythonExecutable $candidate) {
        $python = (Resolve-Path -LiteralPath $candidate).Path
        break
    }
    $pythonProbeFailures.Add("${candidate}: execution/version probe failed or Python is below 3.10")
}
if (!$python) {
    $searched = if ($pythonProbeFailures.Count -gt 0) { $pythonProbeFailures -join '; ' } else { 'no candidate paths were returned' }
    Write-Error "SETUP_ERROR[python]: no executable Python >=3.10 found. Searched GATE_PYTHON, py -0p, common install roots, PATH directories and PowerShell command resolution. Candidates: $searched. Set GATE_PYTHON to the actual python.exe only if it is outside those discovery sources. No Android device action was started."
    exit 2
}

$env:GATE_PYTHON = $python
Write-Host "Selected Python executable: $python"
& $python (Join-Path $PSScriptRoot 'run_i02_hev_acceptance.py') @GateArguments
$gateExitCode = $LASTEXITCODE
exit $gateExitCode
