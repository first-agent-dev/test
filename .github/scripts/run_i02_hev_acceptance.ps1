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
        $probe = & $Path -c "import sys; print('%d.%d' % sys.version_info[:2])" 2>$null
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

# PATH candidates are last: an execution probe rejects disabled Store App Execution Aliases.
Get-Command python.exe -All -ErrorAction SilentlyContinue | ForEach-Object { $candidates.Add($_.Source) }
Get-Command python -All -ErrorAction SilentlyContinue | ForEach-Object { $candidates.Add($_.Source) }

$python = $null
foreach ($candidate in $candidates | Select-Object -Unique) {
    if (Test-PythonExecutable $candidate) { $python = (Resolve-Path -LiteralPath $candidate).Path; break }
}
if (!$python) {
    Write-Error 'SETUP_ERROR[python]: no executable Python >=3.10 found. Probed GATE_PYTHON, `py -0p`, common install roots, and PATH; WindowsApps aliases are excluded. Install Python or pass GATE_PYTHON to an installed interpreter, then rerun. No Android device action was started.'
    exit 2
}

$env:GATE_PYTHON = $python
Write-Host "Selected Python executable: $python"
& $python (Join-Path $PSScriptRoot 'run_i02_hev_acceptance.py') @GateArguments
$gateExitCode = $LASTEXITCODE
exit $gateExitCode
