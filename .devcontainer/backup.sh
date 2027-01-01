#!/usr/bin/env bash
set -euo pipefail

QUIET=0
REASON="manual"
for arg in "$@"; do
  case "$arg" in
    --quiet) QUIET=1 ;;
    --reason=*) REASON="${arg#--reason=}" ;;
  esac
done

log() {
  if [ "$QUIET" -eq 0 ]; then
    printf '[persist:backup] %s\n' "$*"
  fi
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PERSIST_DIR="$REPO_ROOT/.persist"
mkdir -p "$PERSIST_DIR/.tmp"

# Resolve active Codespace user's real HOME dynamically (never hardcode usernames)
if [ -z "${HOME:-}" ] || [ "$HOME" = "/" ]; then
  HOME="$(getent passwd "$(id -u 2>/dev/null || echo 1000)" 2>/dev/null | cut -d: -f6 || echo /home/vscode)"
  export HOME
fi
if [ "$(id -u)" -eq 0 ]; then
  _FOUND_HOME=""
  for _u in "${SUDO_USER:-}" "${REMOTE_USER:-}" "${GITHUB_USER:-}" vscode codespace node; do
    if [ -n "$_u" ] && [ "$_u" != "root" ] && [ -d "/home/$_u" ]; then
      _FOUND_HOME="/home/$_u"
      break
    fi
  done
  if [ -z "$_FOUND_HOME" ]; then
    for _hd in /home/*; do
      if [ -d "$_hd" ] && [ "$(basename "$_hd")" != "lost+found" ]; then
        _FOUND_HOME="$_hd"
        break
      fi
    done
  fi
  if [ -n "$_FOUND_HOME" ]; then
    HOME="$_FOUND_HOME"
    export HOME
  fi
fi

# Retire any conflicting legacy .persist scripts
rm -f "$PERSIST_DIR/sync.sh" "$PERSIST_DIR/auto-backup.sh" "$PERSIST_DIR/sync.log" 2>/dev/null || true

REPO_PRIVATE="false"
MAX_LOGS="5"
if [ -f "$SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "$SCRIPT_DIR/.persist-config" || true
  REPO_PRIVATE="${PERSIST_REPO_PRIVATE:-false}"
  MAX_LOGS="${PERSIST_MAX_LOG_FILES:-5}"
fi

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

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"$LOCK_FILE"
if ! flock -n 9; then
  log "Another backup/restore sync is active; skipping."
  exit 0
fi

STAGE="$(mktemp -d "$PERSIST_DIR/.tmp/stage.XXXXXX")"
TMP_WT="$STAGE/wt"
cleanup() {
  if [ -d "$TMP_WT" ] && git -C "$REPO_ROOT" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    git -C "$REPO_ROOT" worktree remove --force "$TMP_WT" >/dev/null 2>&1 || true
    git -C "$REPO_ROOT" worktree prune >/dev/null 2>&1 || true
  fi
  rm -rf "$STAGE" "$PERSIST_DIR"/*.tmp 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Prune transient OpenCode & /tmp .out/.log files so snapshots stay compact
for logdir in "$HOME/.local/share/opencode/log" "$HOME/.cache/opencode/log"; do
  if [ -d "$logdir" ]; then
    ls -1t "$logdir"/*.out "$logdir"/*.log 2>/dev/null | tail -n +"$((MAX_LOGS + 1))" | xargs -r rm -f || true
    find "$logdir" -type f -name '*.out' -size +5M -delete 2>/dev/null || true
  fi
done
find /tmp -maxdepth 1 -type f -name '*.out' -mtime +1 -delete 2>/dev/null || true

STAGE_HOME="$STAGE/home"
STAGE_ROOT="$STAGE/root"
SECRET_HOME="$STAGE/secrets/home"
mkdir -p "$STAGE_HOME" "$STAGE_ROOT" "$SECRET_HOME"

copy_nonempty_file() {
  local rel="$1"
  local dst_base="$2"
  local src="$HOME/$rel"
  if [ ! -f "$src" ] || [ ! -s "$src" ]; then return 0; fi
  mkdir -p "$dst_base/$(dirname "$rel")"
  cp -a "$src" "$dst_base/$rel" 2>/dev/null || true
}

# Build dynamic exclusion list ONLY for caches, Trash, sockets, temp files, .persist, raw WAL, and sensitive auth/SSH secrets
# IMPORTANT: Never exclude node_modules globally inside HOME so ~/.npm-global/lib/node_modules CLIs (codex, claude, gemini) survive!
EXCLUDES_FILE="$STAGE/home.excludes"
cat > "$EXCLUDES_FILE" <<'EXEOF'
.cache
.cache/*
.npm/_cacache
.npm/_logs
.local/share/Trash
.local/share/opencode/log
.cache/opencode/log
.local/share/opencode/opencode.db
.local/share/opencode/opencode.db-wal
.local/share/opencode/opencode.db-shm
.config/codespace-persist/key
.config/codespace-persist/.container-restored
.local/share/opencode/auth.json
.config/opencode/auth.json
.codex/auth.json
.gemini/oauth_creds.json
.gemini/google_accounts.json
.gemini/.env
.claude/.credentials.json
.claude.json
.config/gh/hosts.yml
.npmrc
.persist
*/.persist
*.sock
*.lock
*.tmp
*.part
EXEOF

if [ -d "$HOME" ]; then
  (
    cd "$HOME" && find . \( -name '*.log' -o -name '*.out' \) -size +5M 2>/dev/null | sed 's@^\./@@' >> "$EXCLUDES_FILE" || true
    cd "$HOME" && find . -type s 2>/dev/null | sed 's@^\./@@' >> "$EXCLUDES_FILE" || true
    if [ -d "$HOME/.ssh" ]; then
      for sf in "$HOME/.ssh"/*; do
        [ -f "$sf" ] || continue
        case "$(basename "$sf")" in
          *.pub|authorized_keys|config|known_hosts) ;;
          *) printf '.ssh/%s\n' "$(basename "$sf")" >> "$EXCLUDES_FILE" ;;
        esac
      done
    fi
  )
fi

# 1. Stage $HOME (preserves ~/.local/bin, ~/.opencode, ~/.npm-global + node_modules, ~/.nvm, ~/.cargo/bin, ~/.bun, user files, AI configs/sessions)
if [ -d "$HOME" ]; then
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --delete --max-size=95m --exclude-from="$EXCLUDES_FILE" "$HOME/" "$STAGE_HOME/" 2>/dev/null || true
  else
    tar --exclude-from="$EXCLUDES_FILE" -cf - -C "$HOME" . 2>/dev/null | tar -xf - -C "$STAGE_HOME" 2>/dev/null || true
  fi
fi

# 1b. Stage /root if readable (directly or via sudo -n) so root tools, configs, and scripts also persist
ROOT_CAPTURED="false"
if [ "$HOME" != "/root" ] && [ -d /root ]; then
  ROOT_EXCLUDES="$STAGE/root.excludes"
  cat > "$ROOT_EXCLUDES" <<'REXEOF'
.cache
.cache/*
.npm/_cacache
.npm/_logs
.local/share/Trash
*.sock
*.lock
*.tmp
*.part
.ssh/id_*
.ssh/*_key
REXEOF
  if [ -r /root ]; then
    if command -v rsync >/dev/null 2>&1; then
      rsync -a --max-size=95m --exclude-from="$ROOT_EXCLUDES" /root/ "$STAGE_ROOT/" 2>/dev/null || true
    else
      tar --exclude-from="$ROOT_EXCLUDES" -cf - -C /root . 2>/dev/null | tar -xf - -C "$STAGE_ROOT" 2>/dev/null || true
    fi
    [ -n "$(ls -A "$STAGE_ROOT" 2>/dev/null)" ] && ROOT_CAPTURED="true"
  elif command -v sudo >/dev/null 2>&1 && sudo -n test -r /root 2>/dev/null; then
    if sudo -n tar --exclude-from="$ROOT_EXCLUDES" -cf - -C /root . 2>/dev/null | tar -xf - -C "$STAGE_ROOT" 2>/dev/null; then
      [ -n "$(ls -A "$STAGE_ROOT" 2>/dev/null)" ] && ROOT_CAPTURED="true"
    fi
  fi
fi

# 2. Safe SQLite atomic backup + integrity verify for OpenCode DB
DB_SRC="$HOME/.local/share/opencode/opencode.db"
DB_DST="$STAGE_HOME/.local/share/opencode/opencode.db"
if [ -f "$DB_SRC" ] && [ -s "$DB_SRC" ]; then
  mkdir -p "$STAGE_HOME/.local/share/opencode"
  DB_TMP="$STAGE/opencode.db.tmp"
  if command -v sqlite3 >/dev/null 2>&1; then
    if sqlite3 "$DB_SRC" ".backup '$DB_TMP'" 2>/dev/null && \
       [ "$(sqlite3 "$DB_TMP" 'PRAGMA integrity_check;' 2>/dev/null | head -n1)" = "ok" ]; then
      mv -f "$DB_TMP" "$DB_DST"
    else
      rm -f "$DB_TMP" 2>/dev/null || true
    fi
  else
    cp -a "$DB_SRC" "$DB_DST" 2>/dev/null || true
  fi
fi

# Keep SSH public/authorized keys explicitly synchronized
if [ -d "$HOME/.ssh" ]; then
  mkdir -p "$STAGE_HOME/.ssh"
  for f in "$HOME/.ssh/authorized_keys" "$HOME/.ssh/config" "$HOME/.ssh/known_hosts" "$HOME/.ssh"/*.pub; do
    if [ -f "$f" ] && [ -s "$f" ]; then
      cp -a "$f" "$STAGE_HOME/.ssh/" 2>/dev/null || true
    fi
  done
fi

# 3. Record installed CLI tools so rebuilt containers restore missing CLIs cleanly
export PATH="$HOME/.opencode/bin:$HOME/.local/bin:$HOME/.npm-global/bin:$HOME/node_modules/.bin:$HOME/.cargo/bin:$HOME/.bun/bin:$PATH:/usr/local/bin:/usr/bin:/bin"
if [ -d "$HOME/.nvm/versions/node" ]; then
  for _d in "$HOME/.nvm/versions/node"/*/bin; do
    [ -d "$_d" ] && export PATH="$_d:$PATH"
  done
fi
CLI_MANIFEST_TMP="$PERSIST_DIR/cli-packages.txt.tmp"
: > "$CLI_MANIFEST_TMP"
for cli in opencode codex claude gemini; do
  if command -v "$cli" >/dev/null 2>&1; then
    printf '%s\n' "$cli" >> "$CLI_MANIFEST_TMP"
  fi
done
mv -f "$CLI_MANIFEST_TMP" "$PERSIST_DIR/cli-packages.txt"

# 3b. Diff-aware tree digest (tracked in .persist/.last-tree-digest across rebuilds)
DIGEST_FILE="$PERSIST_DIR/.last-tree-digest"
compute_stage_digest() {
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$STAGE_HOME" "$STAGE_ROOT" "$PERSIST_DIR/cli-packages.txt" "${PASSKEY:+1}" <<'PYEOF'
import hashlib, os, sys
home_root, sys_root, cli_path, has_key = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
h = hashlib.sha256()
for tag, root in (('home', home_root), ('root', sys_root)):
    if not os.path.isdir(root):
        continue
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames.sort()
        rel_dir = os.path.relpath(dirpath, root)
        for name in sorted(filenames):
            p = os.path.join(dirpath, name)
            rel = name if rel_dir == '.' else os.path.join(rel_dir, name)
            try:
                st = os.lstat(p)
                link = os.readlink(p) if os.path.islink(p) else ''
                h.update(f'{tag}:{rel}|{st.st_mode}|{st.st_size}|{st.st_mtime_ns}|{link}\n'.encode('utf-8', 'surrogateescape'))
            except OSError:
                pass
if os.path.isfile(cli_path):
    try:
        h.update(open(cli_path, 'rb').read())
    except OSError:
        pass
h.update(f'sec={has_key}'.encode())
print(h.hexdigest())
PYEOF
  else
    {
      (cd "$STAGE_HOME" && find . -type f -o -type l 2>/dev/null | LC_ALL=C sort | xargs -r ls -ln 2>/dev/null) || true
      (cd "$STAGE_ROOT" && find . -type f -o -type l 2>/dev/null | LC_ALL=C sort | xargs -r ls -ln 2>/dev/null) || true
      cat "$PERSIST_DIR/cli-packages.txt" 2>/dev/null || true
      printf 'sec=%s\n' "${PASSKEY:+1}"
    } | sha256sum | awk '{print $1}'
  fi
}

CUR_DIGEST="$(compute_stage_digest 2>/dev/null || echo '')"
PREV_DIGEST="$(cat "$DIGEST_FILE" 2>/dev/null || echo '')"
NEEDS_SNAPSHOT=1
if [ "$REASON" != "manual" ] && [ -n "$CUR_DIGEST" ] && [ "$CUR_DIGEST" = "$PREV_DIGEST" ] && \
   [ -s "$PERSIST_DIR/home.tar.gz" ] && [ -s "$PERSIST_DIR/manifest.json" ] && \
   { [ "$ROOT_CAPTURED" != "true" ] || [ -s "$PERSIST_DIR/root.tar.gz" ]; } && \
   { [ -z "$PASSKEY" ] || [ -s "$PERSIST_DIR/secrets.enc" ]; }; then
  NEEDS_SNAPSHOT=0
fi

SECRETS_INCLUDED="false"
ROOT_SHA=""
if [ "$NEEDS_SNAPSHOT" -eq 1 ]; then
  # 4. Package verified .persist/home.tar.gz atomically (deterministic gzip header)
  HOME_TAR_TMP="$PERSIST_DIR/home.tar.gz.tmp"
  GZIP=-n tar -czf "$HOME_TAR_TMP" -C "$STAGE" home
  tar -tzf "$HOME_TAR_TMP" >/dev/null
  mv -f "$HOME_TAR_TMP" "$PERSIST_DIR/home.tar.gz"
  HOME_SHA="$(sha256sum "$PERSIST_DIR/home.tar.gz" | awk '{print $1}')"

  # 4b. Package verified .persist/root.tar.gz when /root was captured
  if [ "$ROOT_CAPTURED" = "true" ]; then
    ROOT_TAR_TMP="$PERSIST_DIR/root.tar.gz.tmp"
    GZIP=-n tar -czf "$ROOT_TAR_TMP" -C "$STAGE" root
    tar -tzf "$ROOT_TAR_TMP" >/dev/null
    mv -f "$ROOT_TAR_TMP" "$PERSIST_DIR/root.tar.gz"
    ROOT_SHA="$(sha256sum "$PERSIST_DIR/root.tar.gz" | awk '{print $1}')"
  fi

  # Clean up legacy uncompressed mirror / core.tar.gz once verified home.tar.gz is written
  rm -f "$PERSIST_DIR/core.tar.gz" 2>/dev/null || true
  rm -rf "$PERSIST_DIR/home" 2>/dev/null || true

  # 5. Sensitive auth/SSH tier: AES-256 encrypted when CODESPACE_PERSIST_KEY is available
  SECRETS_SHA=""
  if [ -n "$PASSKEY" ] && command -v openssl >/dev/null 2>&1; then
    copy_nonempty_file ".local/share/opencode/auth.json" "$SECRET_HOME"
    copy_nonempty_file ".config/opencode/auth.json" "$SECRET_HOME"
    copy_nonempty_file ".codex/auth.json" "$SECRET_HOME"
    copy_nonempty_file ".gemini/oauth_creds.json" "$SECRET_HOME"
    copy_nonempty_file ".gemini/google_accounts.json" "$SECRET_HOME"
    copy_nonempty_file ".gemini/.env" "$SECRET_HOME"
    copy_nonempty_file ".claude/.credentials.json" "$SECRET_HOME"
    copy_nonempty_file ".claude.json" "$SECRET_HOME"
    copy_nonempty_file ".config/gh/hosts.yml" "$SECRET_HOME"
    copy_nonempty_file ".npmrc" "$SECRET_HOME"
    if [ -d "$HOME/.ssh" ]; then
      mkdir -p "$SECRET_HOME/.ssh"
      for f in "$HOME/.ssh"/*; do
        [ -f "$f" ] || continue
        case "$(basename "$f")" in
          *.pub|authorized_keys|config|known_hosts|agent*) continue ;;
          *) cp -a "$f" "$SECRET_HOME/.ssh/" 2>/dev/null || true ;;
        esac
      done
    fi

    SECRET_TAR="$STAGE/secrets.tar.gz"
    GZIP=-n tar -czf "$SECRET_TAR" -C "$STAGE/secrets" home
    SEC_TMP="$PERSIST_DIR/secrets.enc.tmp"
    export PERSIST_PASSKEY="$PASSKEY"
    openssl enc -aes-256-cbc -pbkdf2 -iter 100000 -salt -pass env:PERSIST_PASSKEY -in "$SECRET_TAR" -out "$SEC_TMP"
    unset PERSIST_PASSKEY
    if [ -s "$SEC_TMP" ]; then
      mv -f "$SEC_TMP" "$PERSIST_DIR/secrets.enc"
      SECRETS_INCLUDED="true"
      SECRETS_SHA="$(sha256sum "$PERSIST_DIR/secrets.enc" | awk '{print $1}')"
    fi
  else
    log "Notice: CODESPACE_PERSIST_KEY not set — skipping sensitive auth/SSH files so secrets are never exposed."
  fi

  # 6. Write atomic manifest.json
  MANIFEST_TMP="$PERSIST_DIR/manifest.json.tmp"
  cat > "$MANIFEST_TMP" <<EOF
{
  "version": 6,
  "updatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "reason": "$REASON",
  "host": "$(hostname 2>/dev/null || echo codespace)",
  "user": "$(id -un 2>/dev/null || echo codespace)",
  "repoPrivate": $REPO_PRIVATE,
  "homeSha256": "$HOME_SHA",
  "rootIncluded": $ROOT_CAPTURED,
  "rootSha256": "$ROOT_SHA",
  "secretsEncrypted": $SECRETS_INCLUDED,
  "secretsSha256": "$SECRETS_SHA"
}
EOF
  mv -f "$MANIFEST_TMP" "$PERSIST_DIR/manifest.json"
  [ -n "$CUR_DIGEST" ] && printf '%s' "$CUR_DIGEST" > "$DIGEST_FILE" 2>/dev/null || true
else
  [ -s "$PERSIST_DIR/secrets.enc" ] && SECRETS_INCLUDED="true"
fi

# 7. Commit and push ONLY .persist/ using an isolated temporary git worktree + GIT_INDEX_FILE
# This NEVER mutates the user's real .git/index or fails when the workspace has uncommitted edits!
cd "$REPO_ROOT"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  export GIT_TERMINAL_PROMPT=0
  export GCM_INTERACTIVE=never
  GIT_AUTH_TOKEN="${CODESPACE_GIT_TOKEN:-${GITHUB_TOKEN:-}}"
  if [ -z "$GIT_AUTH_TOKEN" ] && [ -r "$HOME/.config/codespace-persist/git-token" ]; then
    GIT_AUTH_TOKEN="$(tr -d '\r\n' < "$HOME/.config/codespace-persist/git-token" 2>/dev/null || true)"
  fi
  if [ -z "$GIT_AUTH_TOKEN" ]; then
    for _tf in /home/*/.config/codespace-persist/git-token /root/.config/codespace-persist/git-token; do
      if [ -r "$_tf" ]; then
        GIT_AUTH_TOKEN="$(tr -d '\r\n' < "$_tf" 2>/dev/null || true)"
        [ -n "$GIT_AUTH_TOKEN" ] && break
      fi
    done
  fi
  if [ -z "$GIT_AUTH_TOKEN" ] && command -v gh >/dev/null 2>&1; then
    GIT_AUTH_TOKEN="$(gh auth token 2>/dev/null || true)"
  fi

  run_git_net() {
    local _cred_args=()
    if [ -n "$GIT_AUTH_TOKEN" ]; then
      export _PERSIST_GIT_TOKEN="$GIT_AUTH_TOKEN"
      _cred_args=(-c credential.helper= -c credential.helper='!f() { echo "username=x-access-token"; echo "password=$_PERSIST_GIT_TOKEN"; }; f')
    fi
    if command -v timeout >/dev/null 2>&1; then
      GIT_TERMINAL_PROMPT=0 timeout 25 git "${_cred_args[@]}" "$@" </dev/null >/dev/null 2>&1
    else
      GIT_TERMINAL_PROMPT=0 git "${_cred_args[@]}" "$@" </dev/null >/dev/null 2>&1
    fi
  }

  CUR_BRANCH="$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo HEAD)"
  TARGET_BRANCH="$CUR_BRANCH"
  if [ "$TARGET_BRANCH" = "HEAD" ] || [ -z "$TARGET_BRANCH" ]; then
    TARGET_BRANCH="$(git symbolic-ref --short refs/remotes/origin/HEAD 2>/dev/null | sed 's@^origin/@@' || true)"
    [ -n "$TARGET_BRANCH" ] || TARGET_BRANCH="main"
  fi

  HAS_ORIGIN=0
  if git remote get-url origin >/dev/null 2>&1; then
    HAS_ORIGIN=1
    run_git_net fetch origin "$TARGET_BRANCH" || true
  fi

  choose_base_ref() {
    if [ "$HAS_ORIGIN" -eq 1 ] && git show-ref --verify --quiet "refs/remotes/origin/$TARGET_BRANCH"; then
      echo "refs/remotes/origin/$TARGET_BRANCH"
    elif git rev-parse --verify HEAD >/dev/null 2>&1; then
      echo "HEAD"
    elif git show-ref --verify --quiet refs/persist/latest; then
      echo "refs/persist/latest"
    else
      echo ""
    fi
  }

  build_persist_commit() {
    local base_ref="$1"
    local tmp_index="$STAGE/git.index"
    rm -f "$tmp_index" 2>/dev/null || true

    if [ -d "$TMP_WT" ]; then
      git -C "$REPO_ROOT" worktree remove --force "$TMP_WT" >/dev/null 2>&1 || true
      rm -rf "$TMP_WT" 2>/dev/null || true
    fi

    if [ -n "$base_ref" ]; then
      git -C "$REPO_ROOT" worktree add --detach --no-checkout "$TMP_WT" "$base_ref" >/dev/null 2>&1 || return 1
      GIT_INDEX_FILE="$tmp_index" git -C "$TMP_WT" read-tree "$base_ref" 2>/dev/null || return 1
    else
      mkdir -p "$TMP_WT"
      GIT_INDEX_FILE="$tmp_index" : > "$tmp_index"
    fi

    mkdir -p "$TMP_WT/.persist"
    for pf in \
      home.tar.gz \
      root.tar.gz \
      manifest.json \
      secrets.enc \
      .last-tree-digest \
      cli-packages.txt \
      .gitignore \
      README.md; do
      if [ -f "$PERSIST_DIR/$pf" ]; then
        cp -a "$PERSIST_DIR/$pf" "$TMP_WT/.persist/$pf"
      fi
    done

    local git_dir="$TMP_WT"
    if [ -n "$base_ref" ]; then
      GIT_INDEX_FILE="$tmp_index" git -C "$git_dir" rm -f -r --cached --ignore-unmatch \
        .persist/sync.sh .persist/auto-backup.sh .persist/sync.log .persist/core.tar.gz .persist/home >/dev/null 2>&1 || true
      for pf in home.tar.gz root.tar.gz manifest.json secrets.enc .last-tree-digest cli-packages.txt .gitignore README.md; do
        [ -f "$git_dir/.persist/$pf" ] && GIT_INDEX_FILE="$tmp_index" git -C "$git_dir" add -f -- ".persist/$pf" >/dev/null 2>&1 || true
      done
      if GIT_INDEX_FILE="$tmp_index" git -C "$git_dir" diff-index --cached --quiet "$base_ref" -- .persist; then
        echo ""
        return 0
      fi
      local new_tree
      new_tree="$(GIT_INDEX_FILE="$tmp_index" git -C "$git_dir" write-tree 2>/dev/null || true)"
      [ -n "$new_tree" ] || return 1
      git -C "$REPO_ROOT" -c user.name="Codespace Persist" -c user.email="persist@codespace.local" \
        commit-tree "$new_tree" -p "$base_ref" -m "chore(persist): sync snapshot ($REASON)" 2>/dev/null || return 1
    else
      for pf in home.tar.gz root.tar.gz manifest.json secrets.enc .last-tree-digest cli-packages.txt .gitignore README.md; do
        [ -f "$PERSIST_DIR/$pf" ] && GIT_INDEX_FILE="$tmp_index" git -C "$REPO_ROOT" add -f -- ".persist/$pf" >/dev/null 2>&1 || true
      done
      local new_tree
      new_tree="$(GIT_INDEX_FILE="$tmp_index" git -C "$REPO_ROOT" write-tree 2>/dev/null || true)"
      [ -n "$new_tree" ] || return 1
      git -C "$REPO_ROOT" -c user.name="Codespace Persist" -c user.email="persist@codespace.local" \
        commit-tree "$new_tree" -m "chore(persist): sync snapshot ($REASON)" 2>/dev/null || return 1
    fi
  }

  PUSHED=0
  if [ "$NEEDS_SNAPSHOT" -eq 1 ]; then
    BASE_REF="$(choose_base_ref)"
    COMMIT_SHA="$(build_persist_commit "$BASE_REF" || true)"
    if [ -n "$COMMIT_SHA" ]; then
      git -C "$REPO_ROOT" update-ref refs/persist/latest "$COMMIT_SHA" 2>/dev/null || true
      if [ "$HAS_ORIGIN" -eq 1 ]; then
        if run_git_net push origin "$COMMIT_SHA:refs/heads/$TARGET_BRANCH"; then
          git -C "$REPO_ROOT" update-ref "refs/remotes/origin/$TARGET_BRANCH" "$COMMIT_SHA" 2>/dev/null || true
          run_git_net push -f origin "$COMMIT_SHA:refs/persist/latest" || true
          PUSHED=1
        else
          # Remote moved concurrently; fetch latest origin target and replay cleanly in isolated worktree
          run_git_net fetch origin "$TARGET_BRANCH" || true
          RETRY_BASE="$(choose_base_ref)"
          RETRY_COMMIT="$(build_persist_commit "$RETRY_BASE" || true)"
          if [ -n "$RETRY_COMMIT" ]; then
            git -C "$REPO_ROOT" update-ref refs/persist/latest "$RETRY_COMMIT" 2>/dev/null || true
            if run_git_net push origin "$RETRY_COMMIT:refs/heads/$TARGET_BRANCH"; then
              git -C "$REPO_ROOT" update-ref "refs/remotes/origin/$TARGET_BRANCH" "$RETRY_COMMIT" 2>/dev/null || true
              run_git_net push -f origin "$RETRY_COMMIT:refs/persist/latest" || true
              PUSHED=1
            fi
          fi
          if [ "$PUSHED" -eq 0 ]; then
            run_git_net push -f origin "$COMMIT_SHA:refs/persist/latest" || true
            log "Offline or push deferred; snapshot saved in refs/persist/latest."
          fi
        fi
      fi
    fi
  elif [ "$HAS_ORIGIN" -eq 1 ] && git show-ref --verify --quiet refs/persist/latest && \
       git show-ref --verify --quiet "refs/remotes/origin/$TARGET_BRANCH"; then
    # Retry pushing a deferred offline snapshot if refs/persist/latest has newer content than origin
    LOCAL_PERSIST="$(git rev-parse refs/persist/latest 2>/dev/null || true)"
    REMOTE_HEAD="$(git rev-parse "refs/remotes/origin/$TARGET_BRANCH" 2>/dev/null || true)"
    if [ -n "$LOCAL_PERSIST" ] && [ -n "$REMOTE_HEAD" ] && \
       ! git merge-base --is-ancestor "$LOCAL_PERSIST" "$REMOTE_HEAD" 2>/dev/null; then
      REPLAY_COMMIT="$(build_persist_commit "$REMOTE_HEAD" || true)"
      if [ -n "$REPLAY_COMMIT" ] && run_git_net push origin "$REPLAY_COMMIT:refs/heads/$TARGET_BRANCH"; then
        git -C "$REPO_ROOT" update-ref refs/persist/latest "$REPLAY_COMMIT" 2>/dev/null || true
        git -C "$REPO_ROOT" update-ref "refs/remotes/origin/$TARGET_BRANCH" "$REPLAY_COMMIT" 2>/dev/null || true
        run_git_net push -f origin "$REPLAY_COMMIT:refs/persist/latest" || true
        PUSHED=1
      fi
    fi
  fi
fi

log "Backup complete (reason=$REASON, updated=$NEEDS_SNAPSHOT, secrets=$SECRETS_INCLUDED, root=$ROOT_CAPTURED, pushed=${PUSHED:-0})"
