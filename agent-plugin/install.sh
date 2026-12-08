#!/usr/bin/env bash
# Universal installer for the BroCode Linux AI Agent Plugin (Antigravity `agy`, Claude Code & `brocode` CLI).
# Usage:
#   ./agent-plugin/install.sh              # Auto-detect installed agents (agy / claude) + install brocode CLI
#   ./agent-plugin/install.sh --agy        # Install for Antigravity (agy) + brocode CLI
#   ./agent-plugin/install.sh --claude     # Install for Claude Code (MCP + skill) + brocode CLI
#   ./agent-plugin/install.sh --all        # Install for BOTH agy and Claude Code + brocode CLI
#   ./agent-plugin/install.sh --cli-only   # Install only the `brocode` CLI
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SHARE_DIR="${HOME}/.local/share/brocode-linux-plugin"
AGY_PLUGIN_DIR="${HOME}/.gemini/config/plugins/brocode-linux"
CLAUDE_SKILL_DIR="${HOME}/.claude/skills/brocode-linux"
BIN_DIR="${HOME}/.local/bin"

DO_AGY=0
DO_CLAUDE=0
DO_CLI=1
AUTO=1

for arg in "$@"; do
  case "$arg" in
    --agy)      DO_AGY=1; AUTO=0 ;;
    --claude)   DO_CLAUDE=1; AUTO=0 ;;
    --all)      DO_AGY=1; DO_CLAUDE=1; DO_CLI=1; AUTO=0 ;;
    --cli-only) DO_AGY=0; DO_CLAUDE=0; DO_CLI=1; AUTO=0 ;;
    -h|--help)
      sed -n '2,8p' "${BASH_SOURCE[0]}"
      exit 0
      ;;
    *)
      echo "Unknown option: $arg (use --agy, --claude, --all, or --cli-only)" >&2
      exit 1
      ;;
  esac
done

if [ "$AUTO" -eq 1 ]; then
  if command -v agy >/dev/null 2>&1 || [ -d "${HOME}/.gemini" ]; then
    DO_AGY=1
  fi
  if command -v claude >/dev/null 2>&1 || [ -d "${HOME}/.claude" ]; then
    DO_CLAUDE=1
  fi
  # If neither agent directory exists yet, install both cleanly so whichever is added later works immediately
  if [ "$DO_AGY" -eq 0 ] && [ "$DO_CLAUDE" -eq 0 ]; then
    DO_AGY=1
    DO_CLAUDE=1
  fi
fi

copy_plugin_tree() {
  local dest="$1"
  local staging="${dest}.staging.$$"
  mkdir -p "$(dirname "$dest")"
  rm -rf "$staging"
  mkdir -p "$staging"
  cp -a "$SCRIPT_DIR/plugin.json" "$SCRIPT_DIR/mcp_config.json" "$staging/"
  cp -a "$SCRIPT_DIR/.claude-plugin" "$SCRIPT_DIR/assets" "$SCRIPT_DIR/rules" "$SCRIPT_DIR/skills" "$SCRIPT_DIR/scripts" "$staging/"
  find "$staging" -type d -name "__pycache__" -exec rm -rf {} + 2>/dev/null || true
  find "$staging" -type f -name "*.pyc" -delete 2>/dev/null || true
  chmod +x "$staging/scripts/"*.py
  rm -rf "$dest"
  mv "$staging" "$dest"
}

# 1. Stage canonical shared copy (used by Claude Code MCP & `brocode` CLI)
copy_plugin_tree "$SHARE_DIR"

# 2. Install `brocode` PC CLI
if [ "$DO_CLI" -eq 1 ]; then
  mkdir -p "$BIN_DIR"
  ln -sf "$SHARE_DIR/scripts/brocode_cli.py" "$BIN_DIR/brocode"
  echo "[brocode] Linked CLI -> $BIN_DIR/brocode"
fi

# 3. Install for Antigravity (`agy`)
if [ "$DO_AGY" -eq 1 ]; then
  copy_plugin_tree "$AGY_PLUGIN_DIR"
  echo "[agy] Installed plugin -> $AGY_PLUGIN_DIR"
  if command -v agy >/dev/null 2>&1; then
    if agy plugin validate --strict "$AGY_PLUGIN_DIR" >/dev/null; then
      echo "[agy] Strict validation: PASSED"
    else
      echo "[agy] Warning: strict validation reported an issue (continuing install)" >&2
    fi
  fi
fi

# 4. Install for Claude Code (shared SKILL.md + user-scoped stdio MCP server)
if [ "$DO_CLAUDE" -eq 1 ]; then
  mkdir -p "$(dirname "$CLAUDE_SKILL_DIR")"
  rm -rf "$CLAUDE_SKILL_DIR"
  cp -a "$SHARE_DIR/skills/brocode-linux" "$CLAUDE_SKILL_DIR"
  echo "[claude] Installed skill -> $CLAUDE_SKILL_DIR"

  MCP_SCRIPT="$SHARE_DIR/scripts/brocode_mcp.py"
  if command -v claude >/dev/null 2>&1; then
    claude mcp remove -s user brocode >/dev/null 2>&1 || true
    if claude mcp add -s user brocode -- python3 "$MCP_SCRIPT" >/dev/null 2>&1; then
      echo "[claude] Registered user-scoped MCP server 'brocode' via claude CLI"
    else
      echo "[claude] Note: run manually -> claude mcp add -s user brocode -- python3 $MCP_SCRIPT"
    fi
  else
    # Register directly in ~/.claude.json (standard Claude Code user-scope MCP config) safely via python3
    python3 - "${HOME}/.claude.json" "$MCP_SCRIPT" <<'PY'
import json, os, sys, tempfile
from pathlib import Path

cfg_path = Path(sys.argv[1])
mcp_script = sys.argv[2]
data = {}
if cfg_path.exists():
    raw = cfg_path.read_text(encoding="utf-8")
    if raw.strip():
        try:
            loaded = json.loads(raw)
        except json.JSONDecodeError as e:
            sys.stderr.write(f"[claude] Refusing to overwrite invalid JSON in {cfg_path}: {e}\n")
            sys.exit(1)
        if not isinstance(loaded, dict):
            sys.stderr.write(f"[claude] Refusing to overwrite non-object JSON in {cfg_path}\n")
            sys.exit(1)
        data = loaded
servers = data.setdefault("mcpServers", {})
servers["brocode"] = {
    "type": "stdio",
    "command": "python3",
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
PY
    echo "[claude] Registered user-scoped MCP server 'brocode' -> ${HOME}/.claude.json"
  fi
fi

echo ""
echo "BroCode Linux Agent Plugin installed! Open a new agy or Claude Code session to use all 13 brocode_* MCP tools."
if [[ ":${PATH}:" != *":${BIN_DIR}:"* ]]; then
  echo "Tip: Add ${BIN_DIR} to your PATH to run 'brocode devices' from any shell."
fi
