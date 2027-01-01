#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

chmod +x "$SCRIPT_DIR"/*.sh 2>/dev/null || true

resolve_active_home() {
  local _uid _uname _p_home
  _uid="$(id -u)"
  _uname="$(id -un 2>/dev/null || true)"
  if [ -n "${HOME:-}" ] && [ "$HOME" != "/" ] && [ -d "$HOME" ]; then
    if [ "$_uid" -ne 0 ] || [ "$HOME" != "/root" ]; then
      printf '%s\n' "$HOME"
      return 0
    fi
  fi
  _p_home="$(getent passwd "$_uid" 2>/dev/null | cut -d: -f6 || true)"
  if [ -n "$_p_home" ] && [ -d "$_p_home" ] && { [ "$_uid" -ne 0 ] || [ "$_p_home" != "/root" ]; }; then
    printf '%s\n' "$_p_home"
    return 0
  fi
  for _u in "${SUDO_USER:-}" "${REMOTE_USER:-}" "${GITHUB_USER:-}" "$_uname" vscode codespace node; do
    if [ -n "$_u" ] && [ "$_u" != "root" ] && [ -d "/home/$_u" ]; then
      printf '/home/%s\n' "$_u"
      return 0
    fi
  done
  for _hd in /home/*; do
    if [ -d "$_hd" ] && [ "$(basename "$_hd")" != "lost+found" ]; then
      printf '%s\n' "$_hd"
      return 0
    fi
  done
  printf '%s\n' "${HOME:-/home/vscode}"
}

HOME="$(resolve_active_home)"
export HOME

# Retire legacy conflicting scripts/processes without touching system sshd
if command -v pkill >/dev/null 2>&1; then
  pkill -f "\.persist/(auto-backup|sync)\.sh" 2>/dev/null || true
fi
rm -f \
  "$REPO_ROOT/.persist/sync.sh" \
  "$REPO_ROOT/.persist/auto-backup.sh" \
  "$REPO_ROOT/.persist/sync.log" \
  "$SCRIPT_DIR/setup-ssh.sh" \
  "$SCRIPT_DIR/post-start.sh" 2>/dev/null || true

# Persist token env vars securely into user config when supplied by Codespaces secrets (never echoed)
PERSIST_CFG_DIR="$HOME/.config/codespace-persist"
umask 077
mkdir -p "$PERSIST_CFG_DIR" 2>/dev/null || true
if [ -n "${CODESPACE_PERSIST_KEY:-}" ] && [ ! -s "$PERSIST_CFG_DIR/key" ]; then
  printf '%s' "$CODESPACE_PERSIST_KEY" > "$PERSIST_CFG_DIR/key" 2>/dev/null || true
  chmod 600 "$PERSIST_CFG_DIR/key" 2>/dev/null || true
fi
_ENV_GIT_TOKEN="${CODESPACE_GIT_TOKEN:-${GITHUB_TOKEN:-}}"
if [ -n "$_ENV_GIT_TOKEN" ] && [ ! -s "$PERSIST_CFG_DIR/git-token" ]; then
  printf '%s' "$_ENV_GIT_TOKEN" > "$PERSIST_CFG_DIR/git-token" 2>/dev/null || true
  chmod 600 "$PERSIST_CFG_DIR/git-token" 2>/dev/null || true
fi

# Configure non-interactive git credential helper via x-access-token (never logs raw tokens)
CRED_HELPER="$PERSIST_CFG_DIR/git-cred-helper.sh"
cat > "$CRED_HELPER" <<'CREDEOF' 2>/dev/null || true
#!/usr/bin/env bash
_tok="${GITHUB_TOKEN:-${CODESPACE_GIT_TOKEN:-}}"
if [ -z "${_tok}" ] && [ -r "${HOME}/.config/codespace-persist/git-token" ]; then
  _tok="$(tr -d '\r\n' < "${HOME}/.config/codespace-persist/git-token" 2>/dev/null || true)"
fi
if [ -z "${_tok}" ]; then
  for _tf in /home/*/.config/codespace-persist/git-token /root/.config/codespace-persist/git-token; do
    if [ -r "${_tf}" ]; then
      _tok="$(tr -d '\r\n' < "${_tf}" 2>/dev/null || true)"
      [ -n "${_tok}" ] && break
    fi
  done
fi
if [ -n "${_tok}" ]; then
  printf 'username=x-access-token\npassword=%s\n' "${_tok}"
fi
CREDEOF
chmod 700 "$CRED_HELPER" 2>/dev/null || true

export GIT_TERMINAL_PROMPT=0
if command -v git >/dev/null 2>&1; then
  if [ -x "$CRED_HELPER" ]; then
    git config --global credential.helper "$CRED_HELPER" 2>/dev/null || true
  else
    git config --global credential.helper '!f() { _t="${GITHUB_TOKEN:-${CODESPACE_GIT_TOKEN:-}}"; [ -n "$_t" ] && { echo "username=x-access-token"; echo "password=$_t"; }; }; f' 2>/dev/null || true
  fi
fi

# Idempotently wire shell-hook.sh into .bashrc, .profile, and .zshrc
HOOK_MARKER="# >>> codespace-persist >>>"
HOOK_END="# <<< codespace-persist <<<"
HOOK_BLOCK="$(cat <<EOF
$HOOK_MARKER
export CODESPACE_PERSIST_REPO_ROOT="$REPO_ROOT"
if [ -f "$REPO_ROOT/.devcontainer/shell-hook.sh" ]; then
  . "$REPO_ROOT/.devcontainer/shell-hook.sh"
fi
$HOOK_END
EOF
)"

wire_rc_for_home() {
  local th="$1"
  [ -d "$th" ] && [ -w "$th" ] || return 0
  for rc_name in .bashrc .profile .zshrc; do
    local rc_file="$th/$rc_name"
    touch "$rc_file" 2>/dev/null || continue
    if grep -Eq '\.persist/(sync|auto-backup)\.sh' "$rc_file" 2>/dev/null; then
      grep -Ev '\.persist/(sync|auto-backup)\.sh' "$rc_file" > "$rc_file.tmp" 2>/dev/null && mv -f "$rc_file.tmp" "$rc_file" || true
    fi
    if ! grep -Fq "$HOOK_MARKER" "$rc_file" 2>/dev/null; then
      printf '\n%s\n' "$HOOK_BLOCK" >> "$rc_file" 2>/dev/null || true
    fi
  done
  if [ "$(id -u)" -eq 0 ] && [ "$th" != "/root" ]; then
    local tu="$(basename "$th")"
    id "$tu" >/dev/null 2>&1 && chown "$tu:$tu" "$th/.bashrc" "$th/.profile" "$th/.zshrc" 2>/dev/null || true
  fi
}

wire_rc_for_home "${HOME:-}"
if [ "$(id -u)" -eq 0 ]; then
  for uh in /home/*; do
    [ -d "$uh" ] && [ "$uh" != "${HOME:-}" ] && wire_rc_for_home "$uh"
  done
fi

# Detach sqlite3 setup, startup restore, and initial post-start snapshot so boot.sh returns in <150ms
nohup bash -c '
  if ! command -v sqlite3 >/dev/null 2>&1; then
    if [ "$(id -u)" -eq 0 ]; then
      apt-get update -qq >/dev/null 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq sqlite3 >/dev/null 2>&1 || true
    elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
      sudo -n apt-get update -qq >/dev/null 2>&1 && sudo -n env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq sqlite3 >/dev/null 2>&1 || true
    fi
  fi
  bash "$1/restore.sh" --startup
  bash "$1/backup.sh" --quiet --reason=post-start
' _ "$SCRIPT_DIR" </dev/null >>/tmp/codespace-persist.log 2>&1 &

# Ensure single periodic background auto-backup daemon (every 300s)
PID_FILE="/tmp/codespace-persist-daemon.pid"
if [ -f "$PID_FILE" ]; then
  OLD_PID="$(cat "$PID_FILE" 2>/dev/null || true)"
  if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
    exit 0
  fi
fi

nohup bash "$SCRIPT_DIR/auto-backup-loop.sh" </dev/null >/tmp/codespace-persist-daemon.log 2>&1 &
echo "$!" > "$PID_FILE"
