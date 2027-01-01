# Sourced automatically in Codespace bash/zsh/login shells
if [ -z "${CODESPACE_PERSIST_REPO_ROOT:-}" ]; then
  if [ -n "${BASH_SOURCE[0]:-}" ]; then
    export CODESPACE_PERSIST_REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
  elif [ -n "${0:-}" ] && [ -f "$(dirname "$0")/restore.sh" ]; then
    export CODESPACE_PERSIST_REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
  fi
fi

# Ensure all user CLI tool binary directories are always on PATH
export PATH="$HOME/.opencode/bin:$HOME/.local/bin:$HOME/.npm-global/bin:$HOME/node_modules/.bin:$HOME/.cargo/bin:$HOME/.bun/bin:$PATH:/usr/local/bin:/usr/bin:/bin"
if [ -d "$HOME/.nvm/versions/node" ]; then
  for _nvm_bin in "$HOME/.nvm/versions/node"/*/bin; do
    [ -d "$_nvm_bin" ] && export PATH="$_nvm_bin:$PATH"
  done
fi

KEY_FILE="$HOME/.config/codespace-persist/key"
if [ -z "${CODESPACE_PERSIST_KEY:-}" ] && [ -r "$KEY_FILE" ]; then
  export CODESPACE_PERSIST_KEY="$(tr -d '\r\n' < "$KEY_FILE")"
fi

_codespace_boot_marker_path() {
  local uid
  uid="$(id -u)"
  if [ -w /run ]; then
    printf '/run/codespace-persist.booted.%s\n' "$uid"
  elif [ -d /run/codespace-persist ] && [ -w /run/codespace-persist ]; then
    printf '/run/codespace-persist/booted.%s\n' "$uid"
  elif [ -d /run/lock ] && [ -w /run/lock ]; then
    printf '/run/lock/codespace-persist.booted.%s\n' "$uid"
  else
    printf '/tmp/codespace-persist.booted.%s\n' "$uid"
  fi
}

# Auto-trigger idempotent startup restore if tmpfs /run boot marker is absent for this container start
if [ -n "${CODESPACE_PERSIST_REPO_ROOT:-}" ] && [ -f "$CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" ]; then
  _CS_STAMP="$(_codespace_boot_marker_path)"
  if [ ! -f "$_CS_STAMP" ] && [ ! -f "/run/codespace-persist.booted.$(id -u)" ] && [ ! -f "/run/codespace-persist.booted" ]; then
    nohup bash "$CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" --startup </dev/null >>/tmp/codespace-persist.log 2>&1 &
  fi
fi

persist-backup() {
  bash "$CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --reason=manual "$@"
}

persist-restore() {
  bash "$CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" --force "$@"
}

persist-status() {
  local _pid_file="/tmp/codespace-persist-daemon.pid"
  local _daemon="stopped"
  if [ -f "$_pid_file" ]; then
    local _pid
    _pid="$(cat "$_pid_file" 2>/dev/null || true)"
    if [ -n "$_pid" ] && kill -0 "$_pid" 2>/dev/null; then
      _daemon="running (pid=$_pid)"
    fi
  fi
  local _stamp
  _stamp="$(_codespace_boot_marker_path)"
  local _restored="no"
  if [ -f "$_stamp" ]; then
    _restored="yes ($(cat "$_stamp" 2>/dev/null || true))"
  elif [ -f "/run/codespace-persist.booted" ]; then
    _restored="yes ($(cat /run/codespace-persist.booted 2>/dev/null || true))"
  fi
  printf 'daemon: %s\n' "$_daemon"
  printf 'restored: %s\n' "$_restored"
  if [ -n "${CODESPACE_PERSIST_REPO_ROOT:-}" ] && [ -f "$CODESPACE_PERSIST_REPO_ROOT/.persist/manifest.json" ]; then
    printf 'manifest:\n'
    cat "$CODESPACE_PERSIST_REPO_ROOT/.persist/manifest.json"
  fi
  if [ -f /tmp/codespace-persist.log ]; then
    printf 'recent log:\n'
    tail -n 10 /tmp/codespace-persist.log
  fi
}

case "$-" in
  *i*)
    _codespace_persist_on_exit() {
      if [ -f "${CODESPACE_PERSIST_REPO_ROOT:-}/.devcontainer/backup.sh" ]; then
        nohup bash "$CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --quiet --reason=shell-exit </dev/null >>/tmp/codespace-persist.log 2>&1 &
      fi
    }
    trap _codespace_persist_on_exit EXIT SIGHUP
    ;;
esac
