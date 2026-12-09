# BroCode Linux (BroCU) — Windows PowerShell PC Bridge Launcher (Standalone or Repo)
# Usage:
#   .\brocu.ps1 scan                  # Auto-discover & connect Wireless ADB over Wi-Fi
#   .\brocu.ps1 devices               # List online BroCode Linux devices
#   .\brocu.ps1 tabs                  # List open live Android BroCU tabs
#   .\brocu.ps1 shell --tab           # Open persistent Android BTab (native Win32 VT100)
#   .\brocu.ps1 shell --attach BTab1  # Reconnect to an existing Android tab
#   .\brocu.ps1 exec -- uname -a      # Run a one-shot Linux command on Android
#   .\brocu.ps1 ssh-setup             # Configure passwordless key-auth OpenSSH (:8022)
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$HomeDir = $env:USERPROFILE
if (-not $HomeDir) { $HomeDir = $HOME }

function Resolve-BroCodePython {
    $candidates = @(
        @{ Exe = "py"; Prefix = @("-3") },
        @{ Exe = "python"; Prefix = @() },
        @{ Exe = "python3"; Prefix = @() }
    )
    foreach ($cand in $candidates) {
        $cmd = Get-Command $cand.Exe -ErrorAction SilentlyContinue
        if (-not $cmd) { continue }
        try {
            $ver = & $cmd.Source @($cand.Prefix + @("-c", "import sys; print(sys.version_info[0])")) 2>$null
            if ($LASTEXITCODE -eq 0 -and "$ver".Trim() -eq "3") {
                return @{ Exe = $cmd.Source; Prefix = $cand.Prefix }
            }
        } catch {}
    }
    return $null
}

function Resolve-BroCodeCliScript {
    $repoCli = Join-Path $ScriptDir "agent-plugin\scripts\brocode_cli.py"
    if (Test-Path -LiteralPath $repoCli) { return $repoCli }

    $pluginCli = Join-Path $HomeDir ".local\share\brocode-linux-plugin\scripts\brocode_cli.py"
    if (Test-Path -LiteralPath $pluginCli) { return $pluginCli }

    # Standalone single-file fallback: cache brocode_core.py + brocode_cli.py once locally
    $cacheScripts = Join-Path $HomeDir ".local\share\brocode-linux-standalone\scripts"
    $cachedCli = Join-Path $cacheScripts "brocode_cli.py"
    $cachedCore = Join-Path $cacheScripts "brocode_core.py"
    if ((Test-Path -LiteralPath $cachedCli) -and (Test-Path -LiteralPath $cachedCore)) {
        return $cachedCli
    }

    if (-not (Test-Path -LiteralPath $cacheScripts)) {
        New-Item -ItemType Directory -Path $cacheScripts -Force | Out-Null
    }
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    } catch {}
    $baseUrl = "https://raw.githubusercontent.com/localhost-server/brocode-linux/main/agent-plugin/scripts"
    [Console]::Error.WriteLine("[brocu] Downloading BroCode Linux Python bridge engine (one-time cache)...")
    try {
        Invoke-WebRequest -UseBasicParsing -Uri "$baseUrl/brocode_core.py" -OutFile $cachedCore
        Invoke-WebRequest -UseBasicParsing -Uri "$baseUrl/brocode_cli.py" -OutFile $cachedCli
    } catch {
        [Console]::Error.WriteLine("[brocu] Standalone download failed: $($_.Exception.Message)")
        [Console]::Error.WriteLine("[brocu] Clone the repo instead: git clone https://github.com/localhost-server/brocode-linux.git")
        exit 1
    }
    return $cachedCli
}

$py = Resolve-BroCodePython
if (-not $py) {
    [Console]::Error.WriteLine("[brocu] Python 3 not found. Install Python 3 from https://www.python.org/downloads/ (or: winget install Python.Python.3.12)")
    exit 1
}

$CliScript = Resolve-BroCodeCliScript
$env:PYTHONUTF8 = "1"
$forwardArgs = @()
if ($py.Prefix.Count -gt 0) { $forwardArgs += $py.Prefix }
$forwardArgs += $CliScript
if ($args.Count -gt 0) { $forwardArgs += $args }

& $py.Exe @forwardArgs
exit $LASTEXITCODE
