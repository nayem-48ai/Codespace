#!/usr/bin/env bash
set -euo pipefail

STARTUP=0
FORCE=0
for arg in "$@"; do
  case "$arg" in
    --startup) STARTUP=1 ;;
    --force) FORCE=1 ;;
  esac
done

log() {
  printf '[persist:restore] %s\n' "$*"
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PERSIST_DIR="$REPO_ROOT/.persist"
PERSIST_HOME="$PERSIST_DIR/home"
OPENCODE_BACKUP_DIR="$REPO_ROOT/opencode-backup"

# Resolve active Codespace user HOME dynamically
if [ -z "${HOME:-}" ] || [ "$HOME" = "/" ]; then
  HOME="$(getent passwd "$(id -u 2>/dev/null || echo 1000)" 2>/dev/null | cut -d: -f6 || echo /home/vscode)"
  export HOME
fi

# Retire any conflicting legacy .persist scripts
rm -f "$PERSIST_DIR/sync.sh" "$PERSIST_DIR/auto-backup.sh" "$PERSIST_DIR/sync.log" 2>/dev/null || true

# Container boot marker in ephemeral tmpfs /run (resets cleanly on every container start/recreate)
resolve_boot_marker() {
  local uid
  uid="$(id -u)"
  if [ -w /run ]; then
    printf '/run/codespace-persist.booted.%s\n' "$uid"
    return 0
  fi
  if command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
    sudo -n mkdir -p /run/codespace-persist >/dev/null 2>&1 || true
    sudo -n chmod 1777 /run/codespace-persist >/dev/null 2>&1 || true
    if [ -w /run/codespace-persist ]; then
      printf '/run/codespace-persist/booted.%s\n' "$uid"
      return 0
    fi
  fi
  if [ -d /run/lock ] && [ -w /run/lock ]; then
    printf '/run/lock/codespace-persist.booted.%s\n' "$uid"
    return 0
  fi
  printf '/tmp/codespace-persist.booted.%s\n' "$uid"
}

STAMP_FILE="$(resolve_boot_marker)"
BOOT_SIG="$(hostname 2>/dev/null || echo 'cs'):$(date -u +%Y%m%dT%H%M%SZ)"

HAS_PERSIST=0
if [ -f "$PERSIST_DIR/home.tar.gz" ] || [ -f "$PERSIST_DIR/root.tar.gz" ] || \
   [ -f "$PERSIST_DIR/core.tar.gz" ] || [ -d "$PERSIST_HOME" ] || \
   [ -f "$PERSIST_DIR/secrets.enc" ] || [ -d "$PERSIST_DIR/workspace" ] || \
   [ -d "$PERSIST_DIR/config/opencode" ] || [ -d "$PERSIST_DIR/opencode" ]; then
  HAS_PERSIST=1
fi
HAS_OPENCODE_BACKUP=0
if [ -d "$OPENCODE_BACKUP_DIR" ]; then
  HAS_OPENCODE_BACKUP=1
fi

if [ "$HAS_PERSIST" -eq 0 ] && [ "$HAS_OPENCODE_BACKUP" -eq 0 ]; then
  printf '%s' "$BOOT_SIG" > "$STAMP_FILE" 2>/dev/null || true
  log "No backup found yet in $PERSIST_DIR or $OPENCODE_BACKUP_DIR (skipping)."
  exit 0
fi

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"$LOCK_FILE"
if ! flock -w 8 9; then
  log "Another backup/restore sync is active; skipping restore."
  exit 0
fi

if [ "$STARTUP" -eq 1 ] && [ "$FORCE" -eq 0 ] && [ -f "$STAMP_FILE" ]; then
  exit 0
fi

STAGE="$(mktemp -d /tmp/codespace-persist-restore.XXXXXX)"
cleanup() {
  rm -rf "$STAGE" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

IS_FRESH_BOOT=0
if [ ! -d "/tmp/persist-pre-restore.bak" ]; then
  IS_FRESH_BOOT=1
  mkdir -p /tmp/persist-pre-restore.bak
  cp -a "$HOME/.bashrc" "$HOME/.profile" "$HOME/.zshrc" /tmp/persist-pre-restore.bak/ 2>/dev/null || true
fi

verify_tar_and_extract() {
  local tar_path="$1"
  local sha_key="$2"
  local extract_dir="$3"
  local expected_sub="$4"
  [ -f "$tar_path" ] && [ -s "$tar_path" ] || return 1
  tar -tzf "$tar_path" >/dev/null 2>&1 || return 1
  if [ -n "$sha_key" ] && [ -f "$PERSIST_DIR/manifest.json" ] && command -v python3 >/dev/null 2>&1; then
    local expected_sha actual_sha
    expected_sha="$(python3 -c "import json,sys; print(json.load(open(sys.argv[1])).get(sys.argv[2],''))" "$PERSIST_DIR/manifest.json" "$sha_key" 2>/dev/null || true)"
    actual_sha="$(sha256sum "$tar_path" | awk '{print $1}')"
    if [ -n "$expected_sha" ] && [ "$expected_sha" != "$actual_sha" ]; then
      log "Warning: SHA-256 mismatch on $(basename "$tar_path")."
      return 1
    fi
  fi
  mkdir -p "$extract_dir"
  tar -xzf "$tar_path" -C "$extract_dir" 2>/dev/null || return 1
  [ -d "$extract_dir/$expected_sub" ]
}

SRC_HOME=""
# Prioritize verified .persist/home.tar.gz, then legacy core.tar.gz, then uncompressed .persist/home
if verify_tar_and_extract "$PERSIST_DIR/home.tar.gz" "homeSha256" "$STAGE/home_pkg" "home"; then
  SRC_HOME="$STAGE/home_pkg/home"
elif verify_tar_and_extract "$PERSIST_DIR/core.tar.gz" "coreSha256" "$STAGE/core_pkg" "home"; then
  SRC_HOME="$STAGE/core_pkg/home"
elif [ -d "$PERSIST_HOME" ] && [ -n "$(ls -A "$PERSIST_HOME" 2>/dev/null)" ]; then
  SRC_HOME="$PERSIST_HOME"
fi

SRC_ROOT=""
if verify_tar_and_extract "$PERSIST_DIR/root.tar.gz" "rootSha256" "$STAGE/root_pkg" "root"; then
  SRC_ROOT="$STAGE/root_pkg/root"
fi

OVERWRITE_OLDER=0

merge_tree() {
  local src="$1"
  local dst="$2"
  local force_override="${3:-$OVERWRITE_OLDER}"
  [ -d "$src" ] || return 0
  mkdir -p "$dst"
  if command -v rsync >/dev/null 2>&1; then
    if [ "$FORCE" -eq 1 ] || [ "$force_override" -eq 1 ]; then
      rsync -a --min-size=1 "$src/" "$dst/" 2>/dev/null || true
    else
      rsync -a --update --min-size=1 "$src/" "$dst/" 2>/dev/null || true
    fi
  else
    if [ "$FORCE" -eq 1 ] || [ "$force_override" -eq 1 ]; then
      cp -a "$src/." "$dst/" 2>/dev/null || true
    else
      cp -au "$src/." "$dst/" 2>/dev/null || cp -a "$src/." "$dst/" 2>/dev/null || true
    fi
  fi
}

copy_file_safe() {
  local src="$1"
  local dst="$2"
  [ -f "$src" ] && [ -s "$src" ] || return 0
  mkdir -p "$(dirname "$dst")"
  if [ "$FORCE" -eq 1 ] || [ "$OVERWRITE_OLDER" -eq 1 ] || [ ! -f "$dst" ] || [ ! -s "$dst" ] || [ "$src" -nt "$dst" ]; then
    cp -a "$src" "$dst" 2>/dev/null || true
  fi
}

migrate_legacy_persist_to_home() {
  local target_home="$1"
  if [ -d "$PERSIST_DIR/config/opencode" ]; then
    merge_tree "$PERSIST_DIR/config/opencode" "$target_home/.config/opencode"
  fi
  if [ -d "$PERSIST_DIR/opencode" ]; then
    merge_tree "$PERSIST_DIR/opencode" "$target_home/.local/share/opencode"
  fi
  if [ -d "$PERSIST_DIR/share/opencode" ]; then
    merge_tree "$PERSIST_DIR/share/opencode" "$target_home/.local/share/opencode"
  fi
}

restore_opencode_backup_to_home() {
  local target_home="$1"
  [ -d "$OPENCODE_BACKUP_DIR" ] || return 0
  local oc_share="$target_home/.local/share/opencode"
  local oc_cfg="$target_home/.config/opencode"
  mkdir -p "$oc_share" "$oc_cfg" "$target_home/.local/state/opencode"

  if [ -d "$OPENCODE_BACKUP_DIR/config" ]; then
    merge_tree "$OPENCODE_BACKUP_DIR/config" "$oc_cfg"
  fi
  for f in opencode.json tui.json cli.json service.json config.json; do
    copy_file_safe "$OPENCODE_BACKUP_DIR/$f" "$oc_cfg/$f"
  done
  if [ -f "$OPENCODE_BACKUP_DIR/auth.json" ] && [ -s "$OPENCODE_BACKUP_DIR/auth.json" ]; then
    copy_file_safe "$OPENCODE_BACKUP_DIR/auth.json" "$oc_share/auth.json"
    copy_file_safe "$OPENCODE_BACKUP_DIR/auth.json" "$oc_cfg/auth.json"
    chmod 600 "$oc_share/auth.json" "$oc_cfg/auth.json" 2>/dev/null || true
  fi
  if [ -f "$OPENCODE_BACKUP_DIR/opencode.db" ] && [ -s "$OPENCODE_BACKUP_DIR/opencode.db" ]; then
    if [ "$FORCE" -eq 1 ] || [ "$OVERWRITE_OLDER" -eq 1 ] || [ ! -f "$oc_share/opencode.db" ] || [ ! -s "$oc_share/opencode.db" ] || [ "$OPENCODE_BACKUP_DIR/opencode.db" -nt "$oc_share/opencode.db" ]; then
      rm -f "$oc_share/opencode.db-wal" "$oc_share/opencode.db-shm" 2>/dev/null || true
      copy_file_safe "$OPENCODE_BACKUP_DIR/opencode.db" "$oc_share/opencode.db"
    fi
  fi
  for sub in storage snapshot project shell; do
    if [ -d "$OPENCODE_BACKUP_DIR/$sub" ]; then
      merge_tree "$OPENCODE_BACKUP_DIR/$sub" "$oc_share/$sub"
    fi
  done
  for extra in sessions.json session_messages.jsonl WORK_HISTORY.md; do
    copy_file_safe "$OPENCODE_BACKUP_DIR/$extra" "$oc_share/$extra"
  done
  copy_file_safe "$OPENCODE_BACKUP_DIR/WORK_HISTORY.md" "$target_home/WORK_HISTORY.md"

  if [ -f "$OPENCODE_BACKUP_DIR/restore-opencode.sh" ]; then
    if [ "$FORCE" -eq 1 ] || [ ! -s "$oc_share/opencode.db" ]; then
      chmod +x "$OPENCODE_BACKUP_DIR/restore-opencode.sh" 2>/dev/null || true
      HOME="$target_home" CODESPACE_PERSIST_REPO_ROOT="$REPO_ROOT" OPENCODE_BACKUP_DIR="$OPENCODE_BACKUP_DIR" \
        bash "$OPENCODE_BACKUP_DIR/restore-opencode.sh" </dev/null >/tmp/persist-opencode-restore.log 2>&1 || true
    fi
  fi
}

# Decrypt secrets into staging if CODESPACE_PERSIST_KEY is configured
KEY_FILE="$HOME/.config/codespace-persist/key"
PASSKEY="${CODESPACE_PERSIST_KEY:-}"
if [ -z "$PASSKEY" ] && [ -r "$KEY_FILE" ]; then
  PASSKEY="$(tr -d '\r\n' < "$KEY_FILE")"
fi
if [ -z "$PASSKEY" ]; then
  for _kf in /home/*/.config/codespace-persist/key /root/.config/codespace-persist/key; do
    if [ -r "$_kf" ]; then
      PASSKEY="$(tr -d '\r\n' < "$_kf")"
      break
    fi
  done
fi

SECRETS_RESTORED="false"
SECRET_STAGE_HOME=""
if [ -f "$PERSIST_DIR/secrets.enc" ]; then
  if [ -n "$PASSKEY" ] && command -v openssl >/dev/null 2>&1; then
    mkdir -p "$STAGE/secrets"
    export PERSIST_PASSKEY="$PASSKEY"
    if openssl enc -d -aes-256-cbc -pbkdf2 -iter 100000 -pass env:PERSIST_PASSKEY -in "$PERSIST_DIR/secrets.enc" -out "$STAGE/secrets.tar.gz" 2>/dev/null && \
       tar -tzf "$STAGE/secrets.tar.gz" >/dev/null 2>&1; then
      tar -xzf "$STAGE/secrets.tar.gz" -C "$STAGE/secrets"
      if [ -d "$STAGE/secrets/home" ]; then
        SECRET_STAGE_HOME="$STAGE/secrets/home"
        SECRETS_RESTORED="true"
      fi
    else
      log "Warning: Unable to decrypt secrets.enc (passkey mismatch or missing)."
    fi
    unset PERSIST_PASSKEY
  else
    log "Notice: secrets.enc exists; configure CODESPACE_PERSIST_KEY to restore auth/SSH credentials."
  fi
fi

if [ -d "$PERSIST_DIR/workspace" ]; then
  merge_tree "$PERSIST_DIR/workspace" "$REPO_ROOT" 0
fi

TARGET_HOMES=("$HOME")
if [ "$(id -u)" -eq 0 ]; then
  for uh in /home/*; do
    if [ -d "$uh" ] && [ "$uh" != "$HOME" ]; then
      TARGET_HOMES+=("$uh")
    fi
  done
fi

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

for target_home in "${TARGET_HOMES[@]}"; do
  [ -d "$target_home" ] || continue
  [ -w "$target_home" ] || continue

  CONTAINER_MARKER="$target_home/.config/codespace-persist/.container-restored"
  if [ ! -f "$CONTAINER_MARKER" ]; then
    OVERWRITE_OLDER=1
  else
    OVERWRITE_OLDER=0
  fi

  if [ -n "$SRC_HOME" ]; then
    if [ -f "$SRC_HOME/.local/share/opencode/opencode.db" ] && [ -s "$SRC_HOME/.local/share/opencode/opencode.db" ]; then
      if [ "$FORCE" -eq 1 ] || [ "$OVERWRITE_OLDER" -eq 1 ] || [ ! -f "$target_home/.local/share/opencode/opencode.db" ] || [ "$SRC_HOME/.local/share/opencode/opencode.db" -nt "$target_home/.local/share/opencode/opencode.db" ]; then
        rm -f "$target_home/.local/share/opencode/opencode.db-wal" "$target_home/.local/share/opencode/opencode.db-shm" 2>/dev/null || true
      fi
    fi
    if [ "$IS_FRESH_BOOT" -eq 1 ] || [ "$OVERWRITE_OLDER" -eq 1 ]; then
      for rc_dot in .bashrc .profile .zshrc .bash_profile .gitconfig .tmux.conf; do
        if [ -f "$SRC_HOME/$rc_dot" ] && [ -s "$SRC_HOME/$rc_dot" ]; then
          if [ "$OVERWRITE_OLDER" -eq 1 ] || [ ! -f "$target_home/$rc_dot" ] || ! grep -Fq "$HOOK_MARKER" "$target_home/$rc_dot" 2>/dev/null; then
            cp -a "$SRC_HOME/$rc_dot" "$target_home/$rc_dot" 2>/dev/null || true
          fi
        fi
      done
    fi
    merge_tree "$SRC_HOME" "$target_home" "$OVERWRITE_OLDER"
  fi

  migrate_legacy_persist_to_home "$target_home"

  if [ -n "$SECRET_STAGE_HOME" ]; then
    merge_tree "$SECRET_STAGE_HOME" "$target_home" "$OVERWRITE_OLDER"
  fi

  restore_opencode_backup_to_home "$target_home"

  # Ensure restored user CLI binaries & npm global bin symlinks are executable
  for bdir in "$target_home/.local/bin" "$target_home/.opencode/bin" "$target_home/.npm-global/bin" "$target_home/.cargo/bin" "$target_home/.bun/bin"; do
    if [ -d "$bdir" ]; then
      chmod +x "$bdir"/* 2>/dev/null || true
    fi
  done
  if [ -d "$target_home/.nvm/versions/node" ]; then
    chmod +x "$target_home/.nvm/versions/node"/*/bin/* 2>/dev/null || true
  fi

  # Strip legacy .persist/sync hooks and ensure unified shell hook sourcing across .bashrc, .profile, .zshrc
  for rc_file in "$target_home/.bashrc" "$target_home/.profile" "$target_home/.zshrc"; do
    touch "$rc_file"
    if grep -Eq '\.persist/(sync|auto-backup)\.sh' "$rc_file" 2>/dev/null; then
      grep -Ev '\.persist/(sync|auto-backup)\.sh' "$rc_file" > "$rc_file.tmp" 2>/dev/null && mv -f "$rc_file.tmp" "$rc_file" || true
    fi
    if ! grep -Fq "$HOOK_MARKER" "$rc_file" 2>/dev/null; then
      printf '\n%s\n' "$HOOK_BLOCK" >> "$rc_file"
    fi
  done

  if [ -d "$target_home/.ssh" ]; then
    chmod go-w "$target_home" 2>/dev/null || true
    chmod 700 "$target_home/.ssh" 2>/dev/null || true
    for f in "$target_home/.ssh"/*; do
      [ -f "$f" ] || continue
      case "$(basename "$f")" in
        *.pub|known_hosts) chmod 644 "$f" 2>/dev/null || true ;;
        *) chmod 600 "$f" 2>/dev/null || true ;;
      esac
    done
  fi

  for authfile in \
    "$target_home/.local/share/opencode/auth.json" \
    "$target_home/.config/opencode/auth.json" \
    "$target_home/.codex/auth.json" \
    "$target_home/.gemini/oauth_creds.json" \
    "$target_home/.claude/.credentials.json" \
    "$target_home/.claude.json" \
    "$target_home/.config/gh/hosts.yml"; do
    [ -f "$authfile" ] && chmod 600 "$authfile" 2>/dev/null || true
  done

  mkdir -p "$target_home/.config/codespace-persist" 2>/dev/null || true
  printf '%s\n' "$BOOT_SIG" > "$CONTAINER_MARKER" 2>/dev/null || true

  if [ "$(id -u)" -eq 0 ] && [ "$target_home" != "/root" ]; then
    target_user="$(basename "$target_home")"
    if id "$target_user" >/dev/null 2>&1; then
      chown -R "$target_user:$target_user" "$target_home" 2>/dev/null || true
    fi
  fi
done

# Restore /root archive when present (directly if root or via sudo -n)
ROOT_RESTORED="false"
if [ -n "$SRC_ROOT" ]; then
  if [ "$(id -u)" -eq 0 ]; then
    merge_tree "$SRC_ROOT" "/root" 1
    ROOT_RESTORED="true"
  elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
    if sudo -n mkdir -p /root 2>/dev/null && tar -cf - -C "$SRC_ROOT" . 2>/dev/null | sudo -n tar -xf - -C /root 2>/dev/null; then
      ROOT_RESTORED="true"
    fi
  fi
fi

# Reinstall recorded CLI packages detached if missing after container rebuild
if [ -f "$PERSIST_DIR/cli-packages.txt" ] && [ -s "$PERSIST_DIR/cli-packages.txt" ]; then
  export PATH="$HOME/.opencode/bin:$HOME/.local/bin:$HOME/.npm-global/bin:$HOME/node_modules/.bin:$HOME/.cargo/bin:$HOME/.bun/bin:$PATH:/usr/local/bin:/usr/bin:/bin"
  if [ -d "$HOME/.nvm/versions/node" ]; then
    for _d in "$HOME/.nvm/versions/node"/*/bin; do
      [ -d "$_d" ] && export PATH="$_d:$PATH"
    done
  fi
  MISSING_CLIS=""
  while IFS= read -r cli_name || [ -n "$cli_name" ]; do
    [ -n "$cli_name" ] || continue
    if ! command -v "$cli_name" >/dev/null 2>&1; then
      MISSING_CLIS="$MISSING_CLIS $cli_name"
    fi
  done < "$PERSIST_DIR/cli-packages.txt"
  if [ -n "$MISSING_CLIS" ]; then
    nohup bash -c '
      export PATH="$HOME/.opencode/bin:$HOME/.local/bin:$HOME/.npm-global/bin:$HOME/.cargo/bin:$HOME/.bun/bin:$PATH:/usr/local/bin:/usr/bin:/bin"
      if [ -d "$HOME/.nvm/versions/node" ]; then
        for _d in "$HOME/.nvm/versions/node"/*/bin; do
          [ -d "$_d" ] && export PATH="$_d:$PATH"
        done
      fi
      if command -v npm >/dev/null 2>&1; then
        _NP=$(npm config get prefix 2>/dev/null || echo /usr/local)
        if [ ! -w "$_NP" ]; then
          mkdir -p "$HOME/.npm-global/bin" && npm config set prefix "$HOME/.npm-global" >/dev/null 2>&1 || true
          export PATH="$HOME/.npm-global/bin:$PATH"
        fi
      fi
      for c in '"$MISSING_CLIS"'; do
        case "$c" in
          opencode) (curl -fsSL https://opencode.ai/install | bash) || npm install -g opencode-ai || true ;;
          codex) npm install -g @openai/codex || true ;;
          claude) npm install -g @anthropic-ai/claude-code || true ;;
          gemini) npm install -g @google/gemini-cli || true ;;
        esac
      done
    ' </dev/null >/tmp/persist-cli-install.log 2>&1 &
  fi
fi

printf '%s' "$BOOT_SIG" > "$STAMP_FILE" 2>/dev/null || true
log "Restore complete (persist=$HAS_PERSIST, root=$ROOT_RESTORED, opencodeBackup=$HAS_OPENCODE_BACKUP, secrets=$SECRETS_RESTORED)"
