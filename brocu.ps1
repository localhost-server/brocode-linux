# BroCode Linux (BroCU) — Windows PowerShell PC Bridge Launcher
# Usage:
#   .\brocu.ps1 devices --scan
#   .\brocu.ps1 shell --tab
#   .\brocu.ps1 shell --attach BTab1
#   .\brocu.ps1 tabs
#   .\brocu.ps1 exec -- uname -a
#   .\brocu.ps1 run --pull bin/app -- "GOOS=linux GOARCH=amd64 go build -o bin/app ."
#   .\brocu.ps1 ssh-setup
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$CliScript = Join-Path $ScriptDir "agent-plugin\scripts\brocode_cli.py"

if (-not (Test-Path -LiteralPath $CliScript)) {
    [Console]::Error.WriteLine("[brocu] Missing CLI engine: $CliScript")
    exit 1
}

function Resolve-BroCodePython {
    $candidates = @(
        @{ Exe = "py"; Prefix = @("-3") },
        @{ Exe = "python"; Prefix = @() },
        @{ Exe = "python3"; Prefix = @() }
    )
    foreach ($cand in $candidates) {
        $cmd = Get-Command $cand.Exe -ErrorAction SilentlyContinue
        if (-not $cmd) { continue }
        # Skip the Windows Store stub that opens Microsoft Store instead of running Python
        if ($cmd.Source -like "*\WindowsApps\python*.exe") {
            try {
                $ver = & $cmd.Source @($cand.Prefix + @("-c", "import sys; print(sys.version_info[0])")) 2>$null
                if ($LASTEXITCODE -eq 0 -and "$ver".Trim() -eq "3") {
                    return @{ Exe = $cmd.Source; Prefix = $cand.Prefix }
                }
            } catch {}
            continue
        }
        try {
            $ver = & $cmd.Source @($cand.Prefix + @("-c", "import sys; print(sys.version_info[0])")) 2>$null
            if ($LASTEXITCODE -eq 0 -and "$ver".Trim() -eq "3") {
                return @{ Exe = $cmd.Source; Prefix = $cand.Prefix }
            }
        } catch {}
    }
    return $null
}

$py = Resolve-BroCodePython
if (-not $py) {
    [Console]::Error.WriteLine("[brocu] Python 3 not found. Install Python 3 from https://www.python.org/downloads/ (or: winget install Python.Python.3.12)")
    exit 1
}

$env:PYTHONUTF8 = "1"
$forwardArgs = @()
if ($py.Prefix.Count -gt 0) { $forwardArgs += $py.Prefix }
$forwardArgs += $CliScript
if ($args.Count -gt 0) { $forwardArgs += $args }

& $py.Exe @forwardArgs
exit $LASTEXITCODE
