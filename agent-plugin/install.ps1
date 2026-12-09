# Universal Windows installer for the BroCode Linux AI Agent Plugin (Antigravity `agy`, Claude Code & `brocode` CLI).
# Usage:
#   .\agent-plugin\install.ps1              # Auto-detect installed agents (agy / claude) + install brocode CLI
#   .\agent-plugin\install.ps1 -Agy         # Install for Antigravity (agy) + brocode CLI
#   .\agent-plugin\install.ps1 -Claude      # Install for Claude Code (MCP + skill) + brocode CLI
#   .\agent-plugin\install.ps1 -All         # Install for BOTH agy and Claude Code + brocode CLI
#   .\agent-plugin\install.ps1 -CliOnly     # Install only the `brocode` CLI
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$HomeDir = $env:USERPROFILE
if (-not $HomeDir) { $HomeDir = $HOME }

$ShareDir = Join-Path $HomeDir ".local\share\brocode-linux-plugin"
$AgyPluginDir = Join-Path $HomeDir ".gemini\config\plugins\brocode-linux"
$ClaudeSkillDir = Join-Path $HomeDir ".claude\skills\brocode-linux"
$BinDir = Join-Path $HomeDir ".local\bin"

$DoAgy = $false
$DoClaude = $false
$DoCli = $true
$Auto = $true

foreach ($arg in $args) {
    switch -Regex ($arg) {
        '^(-Agy|--agy)$'            { $DoAgy = $true; $Auto = $false }
        '^(-Claude|--claude)$'      { $DoClaude = $true; $Auto = $false }
        '^(-All|--all)$'            { $DoAgy = $true; $DoClaude = $true; $DoCli = $true; $Auto = $false }
        '^(-CliOnly|--cli-only)$'   { $DoAgy = $false; $DoClaude = $false; $DoCli = $true; $Auto = $false }
        '^(-h|-Help|--help|/\?)$' {
            Write-Host "Usage:"
            Write-Host "  .\agent-plugin\install.ps1            # Auto-detect agy/claude + install brocode CLI"
            Write-Host "  .\agent-plugin\install.ps1 -Agy       # Install for Antigravity (agy) + brocode CLI"
            Write-Host "  .\agent-plugin\install.ps1 -Claude    # Install for Claude Code + brocode CLI"
            Write-Host "  .\agent-plugin\install.ps1 -All       # Install for BOTH agy and Claude Code + brocode CLI"
            Write-Host "  .\agent-plugin\install.ps1 -CliOnly   # Install only the brocode CLI"
            exit 0
        }
        default {
            [Console]::Error.WriteLine("Unknown option: $arg (use -Agy, -Claude, -All, or -CliOnly)")
            exit 1
        }
    }
}

function Resolve-PythonExe {
    $candidates = @(
        @{ Exe = "python"; Prefix = @() },
        @{ Exe = "py"; Prefix = @("-3") },
        @{ Exe = "python3"; Prefix = @() }
    )
    foreach ($cand in $candidates) {
        $cmd = Get-Command $cand.Exe -ErrorAction SilentlyContinue
        if (-not $cmd) { continue }
        try {
            $exePath = & $cmd.Source @($cand.Prefix + @("-c", "import sys; print(sys.executable if sys.version_info[0] == 3 else '')")) 2>$null
            if ($LASTEXITCODE -eq 0 -and $exePath) {
                $trimmed = "$exePath".Trim()
                if ($trimmed -and (Test-Path -LiteralPath $trimmed)) {
                    return $trimmed
                }
            }
        } catch {}
    }
    return $null
}

$PythonExe = Resolve-PythonExe
if (-not $PythonExe) {
    [Console]::Error.WriteLine("[brocode] Python 3 is required. Install it via: winget install Python.Python.3.12")
    exit 1
}

if ($Auto) {
    if ((Get-Command agy -ErrorAction SilentlyContinue) -or (Test-Path -LiteralPath (Join-Path $HomeDir ".gemini"))) {
        $DoAgy = $true
    }
    if ((Get-Command claude -ErrorAction SilentlyContinue) -or (Test-Path -LiteralPath (Join-Path $HomeDir ".claude"))) {
        $DoClaude = $true
    }
    if (-not $DoAgy -and -not $DoClaude) {
        $DoAgy = $true
        $DoClaude = $true
    }
}

function Copy-PluginTree {
    param([string]$Dest)
    $parent = Split-Path -Parent $Dest
    if (-not (Test-Path -LiteralPath $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
    $staging = "$Dest.staging.$PID"
    if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Recurse -Force }
    New-Item -ItemType Directory -Path $staging -Force | Out-Null

    foreach ($file in @("plugin.json", "mcp_config.json")) {
        Copy-Item -LiteralPath (Join-Path $ScriptDir $file) -Destination (Join-Path $staging $file) -Force
    }
    foreach ($dir in @(".claude-plugin", "assets", "rules", "skills", "scripts")) {
        Copy-Item -LiteralPath (Join-Path $ScriptDir $dir) -Destination (Join-Path $staging $dir) -Recurse -Force
    }
    Get-ChildItem -LiteralPath $staging -Recurse -Directory -Filter "__pycache__" -ErrorAction SilentlyContinue | Remove-Item -Recurse -Force
    Get-ChildItem -LiteralPath $staging -Recurse -File -Filter "*.pyc" -ErrorAction SilentlyContinue | Remove-Item -Force

    # Patch installed mcp_config.json to use the verified Windows Python 3 executable instead of POSIX 'python3'
    $mcpCfgPath = Join-Path $staging "mcp_config.json"
    $pyMcpPatch = @'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
d = json.loads(p.read_text(encoding='utf-8'))
d['mcpServers']['brocode']['command'] = sys.argv[2]
p.write_text(json.dumps(d, indent=2) + '\n', encoding='utf-8')
'@
    $pyMcpPatch | & $PythonExe - $mcpCfgPath $PythonExe
    if ($LASTEXITCODE -ne 0) { throw "Failed to update $mcpCfgPath" }

    if (Test-Path -LiteralPath $Dest) { Remove-Item -LiteralPath $Dest -Recurse -Force }
    Move-Item -LiteralPath $staging -Destination $Dest
}

# 1. Stage canonical shared copy (used by Claude Code MCP & `brocode` CLI)
Copy-PluginTree -Dest $ShareDir

# 2. Install `brocode.cmd` PC CLI wrapper
if ($DoCli) {
    if (-not (Test-Path -LiteralPath $BinDir)) {
        New-Item -ItemType Directory -Path $BinDir -Force | Out-Null
    }
    $CliScript = Join-Path $ShareDir "scripts\brocode_cli.py"
    $CmdWrapper = Join-Path $BinDir "brocode.cmd"
    $wrapperContent = "@echo off`r`nsetlocal`r`nset PYTHONUTF8=1`r`n`"$PythonExe`" `"$CliScript`" %*`r`n"
    [System.IO.File]::WriteAllText($CmdWrapper, $wrapperContent, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "[brocode] Installed CLI -> $CmdWrapper"

    # Add ~/.local/bin to User PATH if missing (non-destructive)
    $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
    $parts = @()
    if ($userPath) { $parts = $userPath -split ";" | Where-Object { $_ } }
    if (-not ($parts | Where-Object { $_.TrimEnd("\") -ieq $BinDir.TrimEnd("\") })) {
        $newUserPath = (($parts + $BinDir) -join ";")
        [Environment]::SetEnvironmentVariable("Path", $newUserPath, "User")
        Write-Host "[brocode] Added $BinDir to User PATH (open a new terminal to run 'brocode' anywhere)."
    }
}

# 3. Install for Antigravity (`agy`)
if ($DoAgy) {
    Copy-PluginTree -Dest $AgyPluginDir
    Write-Host "[agy] Installed plugin -> $AgyPluginDir"
    if (Get-Command agy -ErrorAction SilentlyContinue) {
        try {
            & agy plugin validate --strict $AgyPluginDir | Out-Null
            if ($LASTEXITCODE -eq 0) {
                Write-Host "[agy] Strict validation: PASSED"
            } else {
                Write-Warning "[agy] Strict validation reported an issue (continuing install)"
            }
        } catch {
            Write-Warning "[agy] Strict validation check failed (continuing install)"
        }
    }
}

# 4. Install for Claude Code (shared SKILL.md + user-scoped stdio MCP server)
if ($DoClaude) {
    $claudeSkillsParent = Split-Path -Parent $ClaudeSkillDir
    if (-not (Test-Path -LiteralPath $claudeSkillsParent)) {
        New-Item -ItemType Directory -Path $claudeSkillsParent -Force | Out-Null
    }
    if (Test-Path -LiteralPath $ClaudeSkillDir) { Remove-Item -LiteralPath $ClaudeSkillDir -Recurse -Force }
    Copy-Item -LiteralPath (Join-Path $ShareDir "skills\brocode-linux") -Destination $ClaudeSkillDir -Recurse -Force
    Write-Host "[claude] Installed skill -> $ClaudeSkillDir"

    $McpScript = Join-Path $ShareDir "scripts\brocode_mcp.py"
    if (Get-Command claude -ErrorAction SilentlyContinue) {
        try { & claude mcp remove -s user brocode 2>$null | Out-Null } catch {}
        & claude mcp add -s user brocode -- $PythonExe $McpScript 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) {
            Write-Host "[claude] Registered user-scoped MCP server 'brocode' via claude CLI"
        } else {
            Write-Host "[claude] Note: run manually -> claude mcp add -s user brocode -- `"$PythonExe`" `"$McpScript`""
        }
    } else {
        $ClaudeJson = Join-Path $HomeDir ".claude.json"
        $pyPatch = @'
import json, os, sys, tempfile
from pathlib import Path

cfg_path = Path(sys.argv[1])
py_exe = sys.argv[2]
mcp_script = sys.argv[3]
data = {}
if cfg_path.exists():
    raw = cfg_path.read_text(encoding="utf-8")
    if raw.strip():
        loaded = json.loads(raw)
        if not isinstance(loaded, dict):
            sys.stderr.write(f"[claude] Refusing to overwrite non-object JSON in {cfg_path}\n")
            sys.exit(1)
        data = loaded
servers = data.setdefault("mcpServers", {})
servers["brocode"] = {
    "type": "stdio",
    "command": py_exe,
    "args": [mcp_script],
}
cfg_path.parent.mkdir(parents=True, exist_ok=True)
fd, tmp = tempfile.mkstemp(prefix=".claude_", suffix=".tmp", dir=str(cfg_path.parent))
try:
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(json.dumps(data, indent=2) + "\n")
    os.replace(tmp, cfg_path)
except Exception:
    try:
        os.unlink(tmp)
    except OSError:
        pass
    raise
'@
        $pyPatch | & $PythonExe - $ClaudeJson $PythonExe $McpScript
        if ($LASTEXITCODE -ne 0) { throw "Failed to register Claude MCP config in $ClaudeJson" }
        Write-Host "[claude] Registered user-scoped MCP server 'brocode' -> $ClaudeJson"
    }
}

Write-Host ""
Write-Host "BroCode Linux Agent Plugin installed! Open a new agy, Claude Code, or PowerShell session to use all 13 brocode_* MCP tools and 'brocode' CLI."
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
    Write-Host "Tip: Install Android Platform-Tools (adb) if not yet installed: winget install Google.PlatformTools"
}
