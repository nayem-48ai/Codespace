package gh.codespace.ssh.persistence

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class RepoTemplateFile(
    val path: String,
    val content: String
)

object CodespacePersistenceTemplates {

    const val MARKER_VERSION = "2"
    private val prettyJson = Json { prettyPrint = true }

    fun buildTemplateFiles(
        existingDevcontainerJson: String?,
        isPrivateRepo: Boolean
    ): List<RepoTemplateFile> {
        return listOf(
            RepoTemplateFile(
                path = ".devcontainer/devcontainer.json",
                content = mergeDevcontainerJson(existingDevcontainerJson)
            ),
            RepoTemplateFile(
                path = ".devcontainer/.persist-config",
                content = buildPersistConfig(isPrivateRepo)
            ),
            RepoTemplateFile(
                path = ".devcontainer/post-start.sh",
                content = POST_START_SH
            ),
            RepoTemplateFile(
                path = ".devcontainer/backup.sh",
                content = BACKUP_SH
            ),
            RepoTemplateFile(
                path = ".devcontainer/restore.sh",
                content = RESTORE_SH
            ),
            RepoTemplateFile(
                path = ".devcontainer/shell-hook.sh",
                content = SHELL_HOOK_SH
            ),
            RepoTemplateFile(
                path = ".devcontainer/auto-backup-loop.sh",
                content = AUTO_BACKUP_LOOP_SH
            ),
            RepoTemplateFile(
                path = ".persist/.gitignore",
                content = PERSIST_GITIGNORE
            ),
            RepoTemplateFile(
                path = ".persist/README.md",
                content = buildPersistReadme(isPrivateRepo)
            )
        )
    }

    internal fun mergeDevcontainerJson(existingJson: String?): String {
        val hookCmd = "bash .devcontainer/post-start.sh"
        if (!existingJson.isNullOrBlank()) {
            val stripped = stripJsonLineComments(existingJson)
            val parsed = runCatching { Json.parseToJsonElement(stripped).jsonObject }.getOrNull()
            if (parsed != null) {
                val mutable = parsed.toMutableMap()
                val existingStart = (mutable["postStartCommand"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.trim()
                    .orEmpty()
                if (!existingStart.contains(".devcontainer/post-start.sh")) {
                    val combined = if (existingStart.isEmpty()) {
                        hookCmd
                    } else {
                        "$existingStart && $hookCmd"
                    }
                    mutable["postStartCommand"] = JsonPrimitive(combined)
                }
                if (!mutable.containsKey("postCreateCommand")) {
                    mutable["postCreateCommand"] = JsonPrimitive(hookCmd)
                }
                return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(mutable)) + "\n"
            }
        }

        val fresh = buildJsonObject {
            put("name", "Codespace Persistent Workspace")
            put("image", "mcr.microsoft.com/devcontainers/universal:2")
            put("postCreateCommand", hookCmd)
            put("postStartCommand", hookCmd)
        }
        return prettyJson.encodeToString(JsonObject.serializer(), fresh) + "\n"
    }

    private fun stripJsonLineComments(input: String): String {
        return input.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
    }

    private fun buildPersistConfig(isPrivateRepo: Boolean): String = buildString {
        appendLine("# Codespace Persist Configuration (v$MARKER_VERSION)")
        appendLine("PERSIST_REPO_PRIVATE=${if (isPrivateRepo) "true" else "false"}")
        appendLine("PERSIST_SYNC_WORKSPACE=1")
        appendLine("PERSIST_INTERVAL_SEC=600")
        appendLine("PERSIST_MAX_LOG_FILES=5")
    }

    private fun buildPersistReadme(isPrivateRepo: Boolean): String = buildString {
        appendLine("# Codespace Persistent State (`.persist/`)")
        appendLine()
        appendLine("- **Repository Visibility:** ${if (isPrivateRepo) "Private" else "Public (secret protection enforced)"}")
        appendLine("- **`core.tar.gz`:** Atomic snapshot of shell dotfiles, OpenCode (`opencode.db`, `opencode.json`, `tui.json`, `cli.json`, `service.json`, `skills/`), Codex CLI, Gemini CLI, and Claude CLI non-secret state/history.")
        appendLine("- **`secrets.enc`:** AES-256-PBKDF2 encrypted credentials (`auth.json`, `~/.ssh/` private keys, `~/.codex/auth.json`, `~/.gemini/oauth_creds.json`, `~/.claude/.credentials.json`, `~/.config/gh/hosts.yml`). Sensitive files are NEVER stored in plaintext; if `CODESPACE_PERSIST_KEY` is unset, sensitive files are skipped automatically.")
        appendLine("- **`manifest.json`:** Integrity SHA-256 checksums and sync metadata.")
    }

    private const val PERSIST_GITIGNORE = """# Never commit staging, locks, or unencrypted secret temp files
.tmp/
.lock
*.tmp
*.part
raw-secrets/
"""

    private const val POST_START_SH = """#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"

chmod +x "${'$'}SCRIPT_DIR"/*.sh 2>/dev/null || true

# 1. Restore persisted state atomically on startup if available
bash "${'$'}SCRIPT_DIR/restore.sh" --startup || true

# 2. Wire interactive shell exit & convenience commands idempotently
HOOK_MARKER="# >>> codespace-persist >>>"
HOOK_END="# <<< codespace-persist <<<"
HOOK_BLOCK="${'$'}(cat <<EOF
${'$'}HOOK_MARKER
if [ -f "${'$'}REPO_ROOT/.devcontainer/shell-hook.sh" ]; then
  source "${'$'}REPO_ROOT/.devcontainer/shell-hook.sh"
fi
${'$'}HOOK_END
EOF
)"

for rc_file in "${'$'}HOME/.bashrc" "${'$'}HOME/.profile"; do
  touch "${'$'}rc_file"
  if ! grep -Fq "${'$'}HOOK_MARKER" "${'$'}rc_file" 2>/dev/null; then
    printf '\n%s\n' "${'$'}HOOK_BLOCK" >> "${'$'}rc_file"
  fi
done

# 3. Ensure single periodic background auto-backup daemon is running
PID_FILE="/tmp/codespace-persist-daemon.pid"
if [ -f "${'$'}PID_FILE" ]; then
  OLD_PID="${'$'}(cat "${'$'}PID_FILE" 2>/dev/null || true)"
  if [ -n "${'$'}OLD_PID" ] && kill -0 "${'$'}OLD_PID" 2>/dev/null; then
    exit 0
  fi
fi

nohup bash "${'$'}SCRIPT_DIR/auto-backup-loop.sh" >/tmp/codespace-persist-daemon.log 2>&1 &
echo "${'$'}!" > "${'$'}PID_FILE"
"""

    private const val SHELL_HOOK_SH = """# Sourced automatically in Codespace interactive shells
export CODESPACE_PERSIST_REPO_ROOT="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")/.." && pwd)"
KEY_FILE="${'$'}HOME/.config/codespace-persist/key"
if [ -z "${'$'}{CODESPACE_PERSIST_KEY:-}" ] && [ -r "${'$'}KEY_FILE" ]; then
  export CODESPACE_PERSIST_KEY="${'$'}(tr -d '\r\n' < "${'$'}KEY_FILE")"
fi

persist-backup() {
  bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --reason=manual "${'$'}@"
}

persist-restore() {
  bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" --force "${'$'}@"
}

case "${'$'}-" in
  *i*)
    _codespace_persist_on_exit() {
      if [ -f "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" ]; then
        bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --quiet --reason=shell-exit >/dev/null 2>&1 || true
      fi
    }
    trap _codespace_persist_on_exit EXIT
    ;;
esac
"""

    private const val AUTO_BACKUP_LOOP_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
INTERVAL=600
if [ -f "${'$'}SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "${'$'}SCRIPT_DIR/.persist-config" || true
  INTERVAL="${'$'}{PERSIST_INTERVAL_SEC:-600}"
fi

while true; do
  sleep "${'$'}INTERVAL"
  bash "${'$'}SCRIPT_DIR/backup.sh" --quiet --reason=periodic >/dev/null 2>&1 || true
done
"""

    private const val BACKUP_SH = """#!/usr/bin/env bash
set -euo pipefail

QUIET=0
REASON="manual"
for arg in "${'$'}@"; do
  case "${'$'}arg" in
    --quiet) QUIET=1 ;;
    --reason=*) REASON="${'$'}{arg#--reason=}" ;;
  esac
done

log() {
  if [ "${'$'}QUIET" -eq 0 ]; then
    printf '[persist:backup] %s\n' "${'$'}*"
  fi
}

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"
PERSIST_DIR="${'$'}REPO_ROOT/.persist"
mkdir -p "${'$'}PERSIST_DIR"

REPO_PRIVATE="false"
SYNC_WORKSPACE="1"
MAX_LOGS="5"
if [ -f "${'$'}SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "${'$'}SCRIPT_DIR/.persist-config" || true
  REPO_PRIVATE="${'$'}{PERSIST_REPO_PRIVATE:-false}"
  SYNC_WORKSPACE="${'$'}{PERSIST_SYNC_WORKSPACE:-1}"
  MAX_LOGS="${'$'}{PERSIST_MAX_LOG_FILES:-5}"
fi

KEY_FILE="${'$'}HOME/.config/codespace-persist/key"
PASSKEY="${'$'}{CODESPACE_PERSIST_KEY:-}"
if [ -z "${'$'}PASSKEY" ] && [ -r "${'$'}KEY_FILE" ]; then
  PASSKEY="${'$'}(tr -d '\r\n' < "${'$'}KEY_FILE")"
fi

LOCK_FILE="/tmp/codespace-persist.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -n 9; then
  log "Another sync is already running; skipping."
  exit 0
fi

STAGE="$(mktemp -d /tmp/codespace-persist-stage.XXXXXX)"
cleanup() {
  rm -rf "${'$'}STAGE" "${'$'}PERSIST_DIR"/*.tmp 2>/dev/null || true
}
trap cleanup EXIT

# Prune transient OpenCode & /tmp .out/.log files so backups stay compact
for logdir in "${'$'}HOME/.local/share/opencode/log" "${'$'}HOME/.cache/opencode/log"; do
  if [ -d "${'$'}logdir" ]; then
    ls -1t "${'$'}logdir"/*.out "${'$'}logdir"/*.log 2>/dev/null | tail -n +"${'$'}((MAX_LOGS + 1))" | xargs -r rm -f || true
    find "${'$'}logdir" -type f -name '*.out' -size +5M -delete 2>/dev/null || true
  fi
done
find /tmp -maxdepth 1 -type f -name '*.out' -mtime +1 -delete 2>/dev/null || true

CORE_HOME="${'$'}STAGE/core/home"
SECRET_HOME="${'$'}STAGE/secrets/home"
mkdir -p "${'$'}CORE_HOME" "${'$'}SECRET_HOME"

copy_rel() {
  local src="${'$'}HOME/${'$'}1"
  local dst_base="${'$'}2"
  if [ ! -e "${'$'}src" ]; then return 0; fi
  mkdir -p "${'$'}dst_base/${'$'}(dirname "${'$'}1")"
  cp -a "${'$'}src" "${'$'}dst_base/${'$'}1" 2>/dev/null || true
}

# 1. Shell & Git user environment (non-secret)
for f in .bashrc .bash_profile .profile .bash_history .zshrc .zsh_history .tmux.conf .gitconfig; do
  copy_rel "${'$'}f" "${'$'}CORE_HOME"
done

if [ -d "${'$'}HOME/.ssh" ]; then
  mkdir -p "${'$'}CORE_HOME/.ssh"
  for f in "${'$'}HOME/.ssh/config" "${'$'}HOME/.ssh/known_hosts" "${'$'}HOME/.ssh"/*.pub; do
    [ -e "${'$'}f" ] && cp -a "${'$'}f" "${'$'}CORE_HOME/.ssh/" 2>/dev/null || true
  done
fi

# 2. OpenCode: atomic SQLite db backup + storage/snapshot + configs + custom skills
if [ -d "${'$'}HOME/.local/share/opencode" ]; then
  mkdir -p "${'$'}CORE_HOME/.local/share/opencode"
  if [ -f "${'$'}HOME/.local/share/opencode/opencode.db" ]; then
    if command -v sqlite3 >/dev/null 2>&1; then
      sqlite3 "${'$'}HOME/.local/share/opencode/opencode.db" ".backup '${'$'}CORE_HOME/.local/share/opencode/opencode.db'" 2>/dev/null || \
        cp -a "${'$'}HOME/.local/share/opencode/opencode.db"* "${'$'}CORE_HOME/.local/share/opencode/" 2>/dev/null || true
    else
      cp -a "${'$'}HOME/.local/share/opencode/opencode.db"* "${'$'}CORE_HOME/.local/share/opencode/" 2>/dev/null || true
    fi
  fi
  for sub in storage snapshot project; do
    [ -d "${'$'}HOME/.local/share/opencode/${'$'}sub" ] && cp -a "${'$'}HOME/.local/share/opencode/${'$'}sub" "${'$'}CORE_HOME/.local/share/opencode/" 2>/dev/null || true
  done
fi

if [ -d "${'$'}HOME/.config/opencode" ]; then
  mkdir -p "${'$'}CORE_HOME/.config/opencode"
  cp -a "${'$'}HOME/.config/opencode/." "${'$'}CORE_HOME/.config/opencode/" 2>/dev/null || true
  rm -f "${'$'}CORE_HOME/.config/opencode/auth.json" 2>/dev/null || true
fi
copy_rel ".agents/skills" "${'$'}CORE_HOME"

# 3. Codex CLI (config, history, sessions, skills; auth.json goes to encrypted secrets)
if [ -d "${'$'}HOME/.codex" ]; then
  mkdir -p "${'$'}CORE_HOME/.codex"
  for item in config.toml config.json history.jsonl sessions skills instructions.md; do
    [ -e "${'$'}HOME/.codex/${'$'}item" ] && cp -a "${'$'}HOME/.codex/${'$'}item" "${'$'}CORE_HOME/.codex/" 2>/dev/null || true
  done
fi

# 4. Gemini CLI (settings, history, chats, skills; oauth_creds/google_accounts/.env go to secrets)
if [ -d "${'$'}HOME/.gemini" ]; then
  mkdir -p "${'$'}CORE_HOME/.gemini"
  for item in settings.json GEMINI.md history skills commands; do
    [ -e "${'$'}HOME/.gemini/${'$'}item" ] && cp -a "${'$'}HOME/.gemini/${'$'}item" "${'$'}CORE_HOME/.gemini/" 2>/dev/null || true
  done
  if [ -d "${'$'}HOME/.gemini/tmp" ]; then
    (cd "${'$'}HOME/.gemini" && find tmp -maxdepth 3 \( -name 'chats' -o -name '*.json' \) -exec cp --parents -a {} "${'$'}CORE_HOME/.gemini/" \; 2>/dev/null) || true
  fi
fi

# 5. Claude CLI (settings, projects, history, commands, skills; credentials go to secrets)
if [ -d "${'$'}HOME/.claude" ]; then
  mkdir -p "${'$'}CORE_HOME/.claude"
  for item in settings.json settings.local.json history.jsonl projects commands skills; do
    [ -e "${'$'}HOME/.claude/${'$'}item" ] && cp -a "${'$'}HOME/.claude/${'$'}item" "${'$'}CORE_HOME/.claude/" 2>/dev/null || true
  done
fi

# 6. Other CLI non-secret configs (gh config.yml)
if [ -f "${'$'}HOME/.config/gh/config.yml" ]; then
  copy_rel ".config/gh/config.yml" "${'$'}CORE_HOME"
fi

# Package core archive and verify BEFORE replacing existing backup
CORE_TMP="${'$'}PERSIST_DIR/core.tar.gz.tmp"
tar -czf "${'$'}CORE_TMP" -C "${'$'}STAGE/core" home
tar -tzf "${'$'}CORE_TMP" >/dev/null
mv -f "${'$'}CORE_TMP" "${'$'}PERSIST_DIR/core.tar.gz"
CORE_SHA="${'$'}(sha256sum "${'$'}PERSIST_DIR/core.tar.gz" | awk '{print ${'$'}1}')"

# 7. Sensitive auth/SSH tier: ONLY stored AES-256 encrypted when PASSKEY is available
SECRETS_INCLUDED="false"
SECRETS_SHA=""
if [ -n "${'$'}PASSKEY" ] && command -v openssl >/dev/null 2>&1; then
  copy_rel ".local/share/opencode/auth.json" "${'$'}SECRET_HOME"
  copy_rel ".config/opencode/auth.json" "${'$'}SECRET_HOME"
  copy_rel ".codex/auth.json" "${'$'}SECRET_HOME"
  copy_rel ".gemini/oauth_creds.json" "${'$'}SECRET_HOME"
  copy_rel ".gemini/google_accounts.json" "${'$'}SECRET_HOME"
  copy_rel ".gemini/.env" "${'$'}SECRET_HOME"
  copy_rel ".claude/.credentials.json" "${'$'}SECRET_HOME"
  copy_rel ".claude.json" "${'$'}SECRET_HOME"
  copy_rel ".config/gh/hosts.yml" "${'$'}SECRET_HOME"
  copy_rel ".npmrc" "${'$'}SECRET_HOME"
  if [ -d "${'$'}HOME/.ssh" ]; then
    mkdir -p "${'$'}SECRET_HOME/.ssh"
    for f in "${'$'}HOME/.ssh"/*; do
      [ -f "${'$'}f" ] || continue
      case "${'$'}(basename "${'$'}f")" in
        *.pub|config|known_hosts|agent*) continue ;;
        *) cp -a "${'$'}f" "${'$'}SECRET_HOME/.ssh/" 2>/dev/null || true ;;
      esac
    done
  fi

  SECRET_TAR="${'$'}STAGE/secrets.tar.gz"
  tar -czf "${'$'}SECRET_TAR" -C "${'$'}STAGE/secrets" home
  SEC_TMP="${'$'}PERSIST_DIR/secrets.enc.tmp"
  export PERSIST_PASSKEY="${'$'}PASSKEY"
  openssl enc -aes-256-cbc -pbkdf2 -iter 100000 -salt -pass env:PERSIST_PASSKEY -in "${'$'}SECRET_TAR" -out "${'$'}SEC_TMP"
  unset PERSIST_PASSKEY
  if [ -s "${'$'}SEC_TMP" ]; then
    mv -f "${'$'}SEC_TMP" "${'$'}PERSIST_DIR/secrets.enc"
    SECRETS_INCLUDED="true"
    SECRETS_SHA="${'$'}(sha256sum "${'$'}PERSIST_DIR/secrets.enc" | awk '{print ${'$'}1}')"
  fi
else
  log "Notice: CODESPACE_PERSIST_KEY not set — skipping sensitive auth/SSH files so secrets are never exposed."
fi

# 8. Write atomic manifest.json
MANIFEST_TMP="${'$'}PERSIST_DIR/manifest.json.tmp"
cat > "${'$'}MANIFEST_TMP" <<EOF
{
  "version": 2,
  "updatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "reason": "${'$'}REASON",
  "host": "$(hostname 2>/dev/null || echo codespace)",
  "repoPrivate": ${'$'}REPO_PRIVATE,
  "coreSha256": "${'$'}CORE_SHA",
  "secretsEncrypted": ${'$'}SECRETS_INCLUDED,
  "secretsSha256": "${'$'}SECRETS_SHA"
}
EOF
mv -f "${'$'}MANIFEST_TMP" "${'$'}PERSIST_DIR/manifest.json"

# 9. Commit & push safely to remote if inside a git repo (never abort or wipe on offline error)
cd "${'$'}REPO_ROOT"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  git add -f .persist/core.tar.gz .persist/manifest.json .persist/.gitignore .persist/README.md 2>/dev/null || true
  if [ -f ".persist/secrets.enc" ]; then
    git add -f .persist/secrets.enc 2>/dev/null || true
  fi
  if [ "${'$'}SYNC_WORKSPACE" = "1" ]; then
    git add -A -- ':!node_modules' ':!*/node_modules' ':!.gradle' ':!build' ':!*/build' ':!dist' ':!.next' ':!target' ':!.persist/.tmp' ':!.persist/raw-secrets' 2>/dev/null || true
  fi
  if ! git diff --cached --quiet; then
    git -c user.name="Codespace Persist" -c user.email="persist@codespace.local" commit -m "chore(persist): sync snapshot (${'$'}REASON)" --no-verify >/dev/null 2>&1 || true
  fi
  if git remote get-url origin >/dev/null 2>&1; then
    if ! git push origin HEAD >/dev/null 2>&1; then
      git pull --rebase --autostash origin "$(git rev-parse --abbrev-ref HEAD)" >/dev/null 2>&1 || true
      git push origin HEAD >/dev/null 2>&1 || log "Offline or push deferred; local .persist snapshot safely preserved."
    fi
  fi
fi

log "Backup complete (reason=${'$'}REASON, secrets=${'$'}SECRETS_INCLUDED)"
"""

    private const val RESTORE_SH = """#!/usr/bin/env bash
set -euo pipefail

STARTUP=0
FORCE=0
for arg in "${'$'}@"; do
  case "${'$'}arg" in
    --startup) STARTUP=1 ;;
    --force) FORCE=1 ;;
  esac
done

log() {
  printf '[persist:restore] %s\n' "${'$'}*"
}

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"
PERSIST_DIR="${'$'}REPO_ROOT/.persist"

if [ ! -f "${'$'}PERSIST_DIR/core.tar.gz" ]; then
  log "No backup found yet in ${'$'}PERSIST_DIR (skipping)."
  exit 0
fi

BOOT_ID="$(cat /proc/sys/kernel/random/boot_id 2>/dev/null || echo 'boot')"
STAMP_DIR="${'$'}HOME/.cache"
STAMP_FILE="${'$'}STAMP_DIR/codespace-persist-restored"
if [ "${'$'}STARTUP" -eq 1 ] && [ "${'$'}FORCE" -eq 0 ] && [ -f "${'$'}STAMP_FILE" ]; then
  if [ "$(cat "${'$'}STAMP_FILE" 2>/dev/null || true)" = "${'$'}BOOT_ID" ]; then
    exit 0
  fi
fi

LOCK_FILE="/tmp/codespace-persist.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -n 9; then
  log "Another sync is already running; skipping restore."
  exit 0
fi

STAGE="$(mktemp -d /tmp/codespace-persist-restore.XXXXXX)"
cleanup() {
  rm -rf "${'$'}STAGE" 2>/dev/null || true
}
trap cleanup EXIT

# Verify archive integrity before touching HOME
if ! tar -tzf "${'$'}PERSIST_DIR/core.tar.gz" >/dev/null 2>&1; then
  log "ERROR: core.tar.gz failed integrity check; aborting restore without modifying HOME."
  exit 1
fi

if [ -f "${'$'}PERSIST_DIR/manifest.json" ] && command -v python3 >/dev/null 2>&1; then
  EXPECTED_SHA="$(python3 -c "import json; print(json.load(open('${'$'}PERSIST_DIR/manifest.json')).get('coreSha256',''))" 2>/dev/null || true)"
  ACTUAL_SHA="$(sha256sum "${'$'}PERSIST_DIR/core.tar.gz" | awk '{print ${'$'}1}')"
  if [ -n "${'$'}EXPECTED_SHA" ] && [ "${'$'}EXPECTED_SHA" != "${'$'}ACTUAL_SHA" ]; then
    log "ERROR: core.tar.gz SHA-256 mismatch; aborting restore."
    exit 1
  fi
fi

# Keep safety copy of pre-restore configs once per boot
if [ ! -d "/tmp/persist-pre-restore.bak" ]; then
  mkdir -p /tmp/persist-pre-restore.bak
  cp -a "${'$'}HOME/.bashrc" "${'$'}HOME/.profile" /tmp/persist-pre-restore.bak/ 2>/dev/null || true
fi

mkdir -p "${'$'}STAGE/core"
tar -xzf "${'$'}PERSIST_DIR/core.tar.gz" -C "${'$'}STAGE/core"
if [ -d "${'$'}STAGE/core/home" ]; then
  cp -a "${'$'}STAGE/core/home/." "${'$'}HOME/"
fi

# Decrypt and restore secrets if key is configured
KEY_FILE="${'$'}HOME/.config/codespace-persist/key"
PASSKEY="${'$'}{CODESPACE_PERSIST_KEY:-}"
if [ -z "${'$'}PASSKEY" ] && [ -r "${'$'}KEY_FILE" ]; then
  PASSKEY="${'$'}(tr -d '\r\n' < "${'$'}KEY_FILE")"
fi

SECRETS_RESTORED="false"
if [ -f "${'$'}PERSIST_DIR/secrets.enc" ]; then
  if [ -n "${'$'}PASSKEY" ] && command -v openssl >/dev/null 2>&1; then
    mkdir -p "${'$'}STAGE/secrets"
    export PERSIST_PASSKEY="${'$'}PASSKEY"
    if openssl enc -d -aes-256-cbc -pbkdf2 -iter 100000 -pass env:PERSIST_PASSKEY -in "${'$'}PERSIST_DIR/secrets.enc" -out "${'$'}STAGE/secrets.tar.gz" 2>/dev/null && \
       tar -tzf "${'$'}STAGE/secrets.tar.gz" >/dev/null 2>&1; then
      tar -xzf "${'$'}STAGE/secrets.tar.gz" -C "${'$'}STAGE/secrets"
      if [ -d "${'$'}STAGE/secrets/home" ]; then
        cp -a "${'$'}STAGE/secrets/home/." "${'$'}HOME/"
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

if [ -d "${'$'}HOME/.ssh" ]; then
  chmod 700 "${'$'}HOME/.ssh" 2>/dev/null || true
  for f in "${'$'}HOME/.ssh"/*; do
    [ -f "${'$'}f" ] || continue
    case "${'$'}(basename "${'$'}f")" in
      *.pub|known_hosts) chmod 644 "${'$'}f" 2>/dev/null || true ;;
      *) chmod 600 "${'$'}f" 2>/dev/null || true ;;
    esac
  done
fi

for authfile in \
  "${'$'}HOME/.local/share/opencode/auth.json" \
  "${'$'}HOME/.codex/auth.json" \
  "${'$'}HOME/.gemini/oauth_creds.json" \
  "${'$'}HOME/.claude/.credentials.json" \
  "${'$'}HOME/.config/gh/hosts.yml"; do
  [ -f "${'$'}authfile" ] && chmod 600 "${'$'}authfile" 2>/dev/null || true
done

mkdir -p "${'$'}STAMP_DIR"
printf '%s' "${'$'}BOOT_ID" > "${'$'}STAMP_FILE"
log "Restore complete (secrets=${'$'}SECRETS_RESTORED)"
"""
}
