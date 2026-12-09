package gh.codespace.ssh.persistence

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class RepoTemplateFile(
    val path: String,
    val content: String
)

object CodespacePersistenceTemplates {

    const val MARKER_VERSION = "3"
    private val prettyJson = Json { prettyPrint = true }

    fun buildTemplateFiles(
        existingDevcontainerJson: String?,
        isPrivateRepo: Boolean
    ): List<RepoTemplateFile> {
        val files = listOf(
            RepoTemplateFile(
                path = ".devcontainer/devcontainer.json",
                content = mergeDevcontainerJson(existingDevcontainerJson)
            ),
            RepoTemplateFile(
                path = ".devcontainer/.persist-config",
                content = buildPersistConfig(isPrivateRepo)
            ),
            RepoTemplateFile(
                path = ".devcontainer/setup-ssh.sh",
                content = SETUP_SSH_SH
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
        files.forEach { file ->
            require(file.content.isNotBlank()) { "Persistence template ${file.path} must not be blank" }
        }
        return files
    }

    internal const val FAST_PREBUILT_IMAGE = "mcr.microsoft.com/devcontainers/universal:2"

    internal fun isLegacyGeneratedDevcontainerJson(existingJson: String?): Boolean {
        if (existingJson.isNullOrBlank()) return false
        val parsed = runCatching {
            Json.parseToJsonElement(stripJsonLineComments(existingJson)).jsonObject
        }.getOrNull() ?: return false
        val name = (parsed["name"] as? JsonPrimitive)?.contentOrNull
        val buildDockerfile = (parsed["build"] as? JsonObject)
            ?.let { it["dockerfile"] as? JsonPrimitive }
            ?.contentOrNull
        return name == "Codespace Persistent Workspace" &&
            buildDockerfile == "Dockerfile" &&
            !parsed.containsKey("image")
    }

    internal fun isLegacyGeneratedDockerfile(content: String?): Boolean {
        if (content.isNullOrBlank()) return false
        return content.contains("FROM mcr.microsoft.com/devcontainers/universal:2") &&
            content.contains("openssh-server") &&
            content.contains("/var/run/sshd")
    }

    internal fun mergeDevcontainerJson(existingJson: String?): String {
        val hookCmd = "bash .devcontainer/post-start.sh"
        if (!existingJson.isNullOrBlank()) {
            val stripped = stripJsonLineComments(existingJson)
            val parsed = runCatching { Json.parseToJsonElement(stripped).jsonObject }.getOrNull()
            if (parsed != null) {
                val mutable = parsed.toMutableMap()
                if (isLegacyGeneratedDevcontainerJson(existingJson)) {
                    mutable["name"] = JsonPrimitive("Codespace Persist")
                    mutable.remove("build")
                    mutable["image"] = JsonPrimitive(FAST_PREBUILT_IMAGE)
                }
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
            put("name", "Codespace Persist")
            put("image", FAST_PREBUILT_IMAGE)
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
        appendLine("PERSIST_INTERVAL_SEC=180")
        appendLine("PERSIST_MAX_LOG_FILES=5")
    }

    private fun buildPersistReadme(isPrivateRepo: Boolean): String = buildString {
        appendLine("# Codespace Persistent State (`.persist/`)")
        appendLine()
        appendLine("- **Repository Visibility:** ${if (isPrivateRepo) "Private" else "Public (AES-256 secret protection enforced)"}")
        appendLine("- **`.persist/home/`:** Atomic `rsync`-staged snapshot of shell dotfiles (`.bashrc`, `.profile`, `.bash_history`), SSH public/authorized keys, OpenCode (`opencode.db` via `sqlite3 .backup`, `storage/`, `snapshot/`, `shell/`, `opencode.json`, `tui.json`, `cli.json`, `service.json`, `skills/`), Codex CLI, Gemini CLI, Claude CLI, and `gh` config.")
        appendLine("- **`secrets.enc`:** AES-256-PBKDF2 encrypted auth tokens and private keys (`auth.json`, `~/.ssh/` private keys, `~/.codex/auth.json`, `~/.gemini/oauth_creds.json`, `~/.claude/.credentials.json`, `~/.claude.json`, `~/.config/gh/hosts.yml`).")
        appendLine("- **`manifest.json`:** Integrity SHA-256 checksums and sync metadata.")
    }

    private const val PERSIST_GITIGNORE = """# Never commit staging, locks, or unencrypted secret temp files
.tmp/
.lock
*.tmp
*.part
raw-secrets/
"""

    private const val SETUP_SSH_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"
PERSIST_SSH="${'$'}REPO_ROOT/.persist/home/.ssh"

append_key_to_file() {
  local line="${'$'}1"
  local auth_file="${'$'}2"
  [ -n "${'$'}line" ] || return 0
  case "${'$'}line" in
    ssh-ed25519*|ssh-rsa*|ecdsa-sha2-*)
      grep -Fqx "${'$'}line" "${'$'}auth_file" 2>/dev/null || printf '%s\n' "${'$'}line" >> "${'$'}auth_file"
      ;;
  esac
}

COLLECTED_KEYS=""
collect_key_line() {
  local line="${'$'}1"
  [ -n "${'$'}line" ] || return 0
  case "${'$'}line" in
    ssh-ed25519*|ssh-rsa*|ecdsa-sha2-*)
      COLLECTED_KEYS="${'$'}COLLECTED_KEYS${'$'}line"$'\n'
      ;;
  esac
}

# 1. Environment-provided public key(s) if configured in Secrets
if [ -n "${'$'}{CODESPACE_SSH_PUBLIC_KEY:-}" ]; then
  while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
    collect_key_line "${'$'}keyline"
  done <<< "${'$'}CODESPACE_SSH_PUBLIC_KEY"
fi

# 2. Keys stored in .persist/home/.ssh
if [ -f "${'$'}PERSIST_SSH/authorized_keys" ] && [ -s "${'$'}PERSIST_SSH/authorized_keys" ]; then
  while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
    collect_key_line "${'$'}keyline"
  done < "${'$'}PERSIST_SSH/authorized_keys"
fi

for pubfile in "${'$'}PERSIST_SSH"/*.pub; do
  [ -f "${'$'}pubfile" ] || continue
  while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
    collect_key_line "${'$'}keyline"
  done < "${'$'}pubfile"
done

# 3. Registered GitHub SSH public keys (public .keys endpoint always works regardless of token scope)
if command -v curl >/dev/null 2>&1; then
  for gh_login in "${'$'}{GITHUB_USER:-}" "${'$'}{GITHUB_REPOSITORY_OWNER:-}"; do
    [ -n "${'$'}gh_login" ] || continue
    while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
      collect_key_line "${'$'}keyline"
    done < <(curl -fsSL --max-time 4 "https://github.com/${'$'}gh_login.keys" 2>/dev/null || true)
  done
  if [ -n "${'$'}{GITHUB_TOKEN:-}" ] && command -v python3 >/dev/null 2>&1; then
    GH_KEYS_JSON="$(curl -fsSL --max-time 4 -H "Authorization: Bearer ${'$'}GITHUB_TOKEN" -H "Accept: application/vnd.github+json" https://api.github.com/user/keys 2>/dev/null || true)"
    if [ -n "${'$'}GH_KEYS_JSON" ]; then
      while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
        collect_key_line "${'$'}keyline"
      done < <(printf '%s' "${'$'}GH_KEYS_JSON" | python3 -c "import sys,json; data=json.load(sys.stdin); print('\n'.join(k.get('key','') for k in data if isinstance(k,dict)))" 2>/dev/null || true)
    fi
  fi
fi

# 4. Write keys and enforce StrictModes permissions for HOME and standard container user homes
for target_home in "${'$'}HOME" /home/codespace /home/vscode /home/node /root; do
  [ -d "${'$'}target_home" ] || continue
  [ -w "${'$'}target_home" ] || continue
  chmod go-w "${'$'}target_home" 2>/dev/null || true
  mkdir -p "${'$'}target_home/.ssh" 2>/dev/null || continue
  chmod 700 "${'$'}target_home/.ssh" 2>/dev/null || true
  AUTH_FILE="${'$'}target_home/.ssh/authorized_keys"
  touch "${'$'}AUTH_FILE" 2>/dev/null || continue
  while IFS= read -r keyline; do
    [ -n "${'$'}keyline" ] && append_key_to_file "${'$'}keyline" "${'$'}AUTH_FILE"
  done <<< "${'$'}COLLECTED_KEYS"
  chmod 600 "${'$'}AUTH_FILE" 2>/dev/null || true
done

# Ensure SSH server config allows publickey auth and sshd is running
if [ -f /etc/ssh/sshd_config ] && [ -w /etc/ssh/sshd_config ]; then
  grep -q '^PubkeyAuthentication' /etc/ssh/sshd_config || echo 'PubkeyAuthentication yes' >> /etc/ssh/sshd_config
  grep -q '^AuthorizedKeysFile' /etc/ssh/sshd_config || echo 'AuthorizedKeysFile .ssh/authorized_keys .ssh/authorized_keys2' >> /etc/ssh/sshd_config
fi

if command -v sshd >/dev/null 2>&1 || [ -x /usr/sbin/sshd ]; then
  if ! pgrep -x sshd >/dev/null 2>&1; then
    mkdir -p /var/run/sshd 2>/dev/null || sudo mkdir -p /var/run/sshd 2>/dev/null || true
    /usr/sbin/sshd 2>/dev/null || sudo /usr/sbin/sshd 2>/dev/null || service ssh start 2>/dev/null || sudo service ssh start 2>/dev/null || true
  fi
fi
"""

    private const val POST_START_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"

chmod +x "${'$'}SCRIPT_DIR"/*.sh 2>/dev/null || true

# 1. Start SSH daemon & authorized_keys immediately (<100ms, never blocks container readiness)
bash "${'$'}SCRIPT_DIR/setup-ssh.sh" >/dev/null 2>&1 || true

# 1b. Configure non-interactive git credential helper using GITHUB_TOKEN so background backups never prompt
export GIT_TERMINAL_PROMPT=0
if command -v git >/dev/null 2>&1; then
  git config --global credential.helper '!f() { [ -n "${'$'}{GITHUB_TOKEN:-}" ] && { echo "username=x-access-token"; echo "password=${'$'}{GITHUB_TOKEN}"; }; }; f' 2>/dev/null || true
fi

# 2. Wire interactive shell exit, PROMPT_COMMAND & CLI aliases idempotently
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

# 3. Restore persisted state detached in background so slow restores/network never block SSH
nohup bash "${'$'}SCRIPT_DIR/restore.sh" --startup </dev/null >/tmp/persist-boot.log 2>&1 &

# 4. Ensure single periodic background auto-backup daemon is running
PID_FILE="/tmp/codespace-persist-daemon.pid"
if [ -f "${'$'}PID_FILE" ]; then
  OLD_PID="${'$'}(cat "${'$'}PID_FILE" 2>/dev/null || true)"
  if [ -n "${'$'}OLD_PID" ] && kill -0 "${'$'}OLD_PID" 2>/dev/null; then
    exit 0
  fi
fi

nohup bash "${'$'}SCRIPT_DIR/auto-backup-loop.sh" </dev/null >/tmp/codespace-persist-daemon.log 2>&1 &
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
    _CODESPACE_LAST_PROMPT_BACKUP=0
    _codespace_persist_prompt_hook() {
      local now
      now="${'$'}(date +%s 2>/dev/null || echo 0)"
      if [ "${'$'}((now - _CODESPACE_LAST_PROMPT_BACKUP))" -ge 45 ]; then
        _CODESPACE_LAST_PROMPT_BACKUP="${'$'}now"
        if [ -f "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" ]; then
          (nohup bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --quiet --reason=prompt >/dev/null 2>&1 &)
        fi
      fi
    }

    case "${'$'}{PROMPT_COMMAND:-}" in
      *_codespace_persist_prompt_hook*) ;;
      "") PROMPT_COMMAND="_codespace_persist_prompt_hook" ;;
      *) PROMPT_COMMAND="_codespace_persist_prompt_hook; ${'$'}PROMPT_COMMAND" ;;
    esac

    _codespace_persist_on_exit() {
      if [ -f "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" ]; then
        bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --quiet --reason=shell-exit >/dev/null 2>&1 || true
      fi
    }
    trap _codespace_persist_on_exit EXIT SIGHUP
    ;;
esac
"""

    private const val AUTO_BACKUP_LOOP_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
INTERVAL=180
if [ -f "${'$'}SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "${'$'}SCRIPT_DIR/.persist-config" || true
  INTERVAL="${'$'}{PERSIST_INTERVAL_SEC:-180}"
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
PERSIST_HOME="${'$'}PERSIST_DIR/home"
mkdir -p "${'$'}PERSIST_DIR/.tmp" "${'$'}PERSIST_HOME"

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

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -n 9; then
  log "Another backup/restore sync is active; skipping."
  exit 0
fi

STAGE="$(mktemp -d "${'$'}PERSIST_DIR/.tmp/stage.XXXXXX")"
cleanup() {
  rm -rf "${'$'}STAGE" "${'$'}PERSIST_DIR"/*.tmp 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Prune transient OpenCode & /tmp .out/.log files so backups stay compact
for logdir in "${'$'}HOME/.local/share/opencode/log" "${'$'}HOME/.cache/opencode/log"; do
  if [ -d "${'$'}logdir" ]; then
    ls -1t "${'$'}logdir"/*.out "${'$'}logdir"/*.log 2>/dev/null | tail -n +"${'$'}((MAX_LOGS + 1))" | xargs -r rm -f || true
    find "${'$'}logdir" -type f -name '*.out' -size +5M -delete 2>/dev/null || true
  fi
done
find /tmp -maxdepth 1 -type f -name '*.out' -mtime +1 -delete 2>/dev/null || true

STAGE_HOME="${'$'}STAGE/home"
SECRET_HOME="${'$'}STAGE/secrets/home"
mkdir -p "${'$'}STAGE_HOME" "${'$'}SECRET_HOME"

# Seed staging from existing .persist/home so missing/empty sources never erase prior state
if [ -d "${'$'}PERSIST_HOME" ]; then
  if command -v rsync >/dev/null 2>&1; then
    rsync -a "${'$'}PERSIST_HOME/" "${'$'}STAGE_HOME/" 2>/dev/null || true
  else
    cp -a "${'$'}PERSIST_HOME/." "${'$'}STAGE_HOME/" 2>/dev/null || true
  fi
fi

copy_nonempty_file() {
  local rel="${'$'}1"
  local dst_base="${'$'}2"
  local src="${'$'}HOME/${'$'}rel"
  if [ ! -f "${'$'}src" ] || [ ! -s "${'$'}src" ]; then return 0; fi
  mkdir -p "${'$'}dst_base/${'$'}(dirname "${'$'}rel")"
  cp -a "${'$'}src" "${'$'}dst_base/${'$'}rel" 2>/dev/null || true
}

sync_nonempty_dir() {
  local rel="${'$'}1"
  local dst_base="${'$'}2"
  local src="${'$'}HOME/${'$'}rel"
  if [ ! -d "${'$'}src" ]; then return 0; fi
  if [ -z "${'$'}(ls -A "${'$'}src" 2>/dev/null)" ]; then return 0; fi
  mkdir -p "${'$'}dst_base/${'$'}rel"
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --delete "${'$'}src/" "${'$'}dst_base/${'$'}rel/" 2>/dev/null || true
  else
    cp -a "${'$'}src/." "${'$'}dst_base/${'$'}rel/" 2>/dev/null || true
  fi
}

# 1. Shell & Git user environment (non-secret)
for f in .bashrc .bash_profile .profile .bash_history .zshrc .zsh_history .tmux.conf .gitconfig; do
  copy_nonempty_file "${'$'}f" "${'$'}STAGE_HOME"
done

if [ -d "${'$'}HOME/.ssh" ]; then
  mkdir -p "${'$'}STAGE_HOME/.ssh"
  for f in "${'$'}HOME/.ssh/authorized_keys" "${'$'}HOME/.ssh/config" "${'$'}HOME/.ssh/known_hosts" "${'$'}HOME/.ssh"/*.pub; do
    if [ -f "${'$'}f" ] && [ -s "${'$'}f" ]; then
      cp -a "${'$'}f" "${'$'}STAGE_HOME/.ssh/" 2>/dev/null || true
    fi
  done
fi

# 2. OpenCode: atomic SQLite db backup + integrity verify + storage/snapshot/shell + configs + skills
if [ -d "${'$'}HOME/.local/share/opencode" ]; then
  mkdir -p "${'$'}STAGE_HOME/.local/share/opencode"
  DB_SRC="${'$'}HOME/.local/share/opencode/opencode.db"
  DB_DST="${'$'}STAGE_HOME/.local/share/opencode/opencode.db"
  if [ -f "${'$'}DB_SRC" ] && [ -s "${'$'}DB_SRC" ]; then
    DB_TMP="${'$'}STAGE/opencode.db.tmp"
    if command -v sqlite3 >/dev/null 2>&1; then
      if sqlite3 "${'$'}DB_SRC" ".backup '${'$'}DB_TMP'" 2>/dev/null && \
         [ "$(sqlite3 "${'$'}DB_TMP" 'PRAGMA integrity_check;' 2>/dev/null | head -n1)" = "ok" ]; then
        mv -f "${'$'}DB_TMP" "${'$'}DB_DST"
      else
        rm -f "${'$'}DB_TMP" 2>/dev/null || true
      fi
    else
      cp -a "${'$'}DB_SRC" "${'$'}DB_DST" 2>/dev/null || true
    fi
  fi
  for sub in storage snapshot project shell; do
    sync_nonempty_dir ".local/share/opencode/${'$'}sub" "${'$'}STAGE_HOME"
  done
fi

if [ -d "${'$'}HOME/.config/opencode" ]; then
  mkdir -p "${'$'}STAGE_HOME/.config/opencode"
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --exclude='auth.json' "${'$'}HOME/.config/opencode/" "${'$'}STAGE_HOME/.config/opencode/" 2>/dev/null || true
  else
    cp -a "${'$'}HOME/.config/opencode/." "${'$'}STAGE_HOME/.config/opencode/" 2>/dev/null || true
    rm -f "${'$'}STAGE_HOME/.config/opencode/auth.json" 2>/dev/null || true
  fi
fi
sync_nonempty_dir ".agents/skills" "${'$'}STAGE_HOME"

# 3. Codex CLI (config, history, sessions, skills; auth.json goes to encrypted secrets)
if [ -d "${'$'}HOME/.codex" ]; then
  for f in .codex/config.toml .codex/config.json .codex/history.jsonl .codex/instructions.md; do
    copy_nonempty_file "${'$'}f" "${'$'}STAGE_HOME"
  done
  for sub in sessions skills; do
    sync_nonempty_dir ".codex/${'$'}sub" "${'$'}STAGE_HOME"
  done
fi

# 4. Gemini CLI (settings, history, chats, skills; oauth/accounts/.env go to secrets)
if [ -d "${'$'}HOME/.gemini" ]; then
  for f in .gemini/settings.json .gemini/GEMINI.md; do
    copy_nonempty_file "${'$'}f" "${'$'}STAGE_HOME"
  done
  for sub in history skills commands; do
    sync_nonempty_dir ".gemini/${'$'}sub" "${'$'}STAGE_HOME"
  done
  if [ -d "${'$'}HOME/.gemini/tmp" ] && [ -n "${'$'}(ls -A "${'$'}HOME/.gemini/tmp" 2>/dev/null)" ]; then
    mkdir -p "${'$'}STAGE_HOME/.gemini"
    (cd "${'$'}HOME/.gemini" && find tmp -maxdepth 4 \( -name 'chats' -o -name '*.json' \) -exec cp --parents -a {} "${'$'}STAGE_HOME/.gemini/" \; 2>/dev/null) || true
  fi
fi

# 5. Claude CLI (settings, projects, history, commands, skills; credentials go to secrets)
if [ -d "${'$'}HOME/.claude" ]; then
  for f in .claude/settings.json .claude/settings.local.json .claude/history.jsonl; do
    copy_nonempty_file "${'$'}f" "${'$'}STAGE_HOME"
  done
  for sub in projects commands skills; do
    sync_nonempty_dir ".claude/${'$'}sub" "${'$'}STAGE_HOME"
  done
fi

# 6. GitHub CLI non-secret config
copy_nonempty_file ".config/gh/config.yml" "${'$'}STAGE_HOME"

# Atomically promote staged snapshot into .persist/home/ via rsync
if command -v rsync >/dev/null 2>&1; then
  rsync -a --delete "${'$'}STAGE_HOME/" "${'$'}PERSIST_HOME/"
else
  rm -rf "${'$'}PERSIST_HOME"
  mv "${'$'}STAGE_HOME" "${'$'}PERSIST_HOME"
fi

# Package verified core.tar.gz fallback archive atomically as well
CORE_TMP="${'$'}PERSIST_DIR/core.tar.gz.tmp"
tar -czf "${'$'}CORE_TMP" -C "${'$'}PERSIST_DIR" home
tar -tzf "${'$'}CORE_TMP" >/dev/null
mv -f "${'$'}CORE_TMP" "${'$'}PERSIST_DIR/core.tar.gz"
CORE_SHA="${'$'}(sha256sum "${'$'}PERSIST_DIR/core.tar.gz" | awk '{print ${'$'}1}')"

# 7. Sensitive auth/SSH tier: ONLY stored AES-256 encrypted when PASSKEY is available
SECRETS_INCLUDED="false"
SECRETS_SHA=""
if [ -n "${'$'}PASSKEY" ] && command -v openssl >/dev/null 2>&1; then
  copy_nonempty_file ".local/share/opencode/auth.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".config/opencode/auth.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".codex/auth.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".gemini/oauth_creds.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".gemini/google_accounts.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".gemini/.env" "${'$'}SECRET_HOME"
  copy_nonempty_file ".claude/.credentials.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".claude.json" "${'$'}SECRET_HOME"
  copy_nonempty_file ".config/gh/hosts.yml" "${'$'}SECRET_HOME"
  copy_nonempty_file ".npmrc" "${'$'}SECRET_HOME"
  if [ -d "${'$'}HOME/.ssh" ]; then
    mkdir -p "${'$'}SECRET_HOME/.ssh"
    for f in "${'$'}HOME/.ssh"/*; do
      [ -f "${'$'}f" ] || continue
      case "${'$'}(basename "${'$'}f")" in
        *.pub|authorized_keys|config|known_hosts|agent*) continue ;;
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
  "version": 3,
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

# 9. Commit & push safely to remote if inside a git repo (never abort, prompt, or wipe on offline error)
cd "${'$'}REPO_ROOT"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  export GIT_TERMINAL_PROMPT=0
  export GCM_INTERACTIVE=never
  if [ -n "${'$'}{GITHUB_TOKEN:-}" ]; then
    git config --global credential.helper '!f() { [ -n "${'$'}{GITHUB_TOKEN:-}" ] && { echo "username=x-access-token"; echo "password=${'$'}{GITHUB_TOKEN}"; }; }; f' 2>/dev/null || true
  fi
  git add -f .persist/home .persist/core.tar.gz .persist/manifest.json .persist/.gitignore .persist/README.md 2>/dev/null || true
  if [ -f ".persist/secrets.enc" ]; then
    git add -f .persist/secrets.enc 2>/dev/null || true
  fi
  if [ "${'$'}SYNC_WORKSPACE" = "1" ]; then
    git add -A -- ':!node_modules' ':!*/node_modules' ':!.gradle' ':!build' ':!*/build' ':!dist' ':!.next' ':!target' ':!.persist/.tmp' ':!.persist/raw-secrets' 2>/dev/null || true
  fi
  if ! git diff --cached --quiet; then
    git -c user.name="Codespace Persist" -c user.email="persist@codespace.local" commit -m "chore(persist): sync snapshot (${'$'}REASON)" --no-verify </dev/null >/dev/null 2>&1 || true
  fi
  if git remote get-url origin >/dev/null 2>&1; then
    run_git_net() {
      if command -v timeout >/dev/null 2>&1; then
        GIT_TERMINAL_PROMPT=0 timeout 25 git -c credential.helper='!f() { [ -n "${'$'}{GITHUB_TOKEN:-}" ] && { echo "username=x-access-token"; echo "password=${'$'}{GITHUB_TOKEN}"; }; }; f' "${'$'}@" </dev/null >/dev/null 2>&1
      else
        GIT_TERMINAL_PROMPT=0 git -c credential.helper='!f() { [ -n "${'$'}{GITHUB_TOKEN:-}" ] && { echo "username=x-access-token"; echo "password=${'$'}{GITHUB_TOKEN}"; }; }; f' "${'$'}@" </dev/null >/dev/null 2>&1
      fi
    }
    if ! run_git_net push origin HEAD; then
      run_git_net pull --rebase --autostash origin "$(git rev-parse --abbrev-ref HEAD)" || true
      run_git_net push origin HEAD || log "Offline or push deferred; local .persist snapshot safely preserved."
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
PERSIST_HOME="${'$'}PERSIST_DIR/home"

# 0. Immediately restore SSH authorized_keys & start sshd so Android SSH tunnel never hangs
bash "${'$'}SCRIPT_DIR/setup-ssh.sh" >/dev/null 2>&1 || true

if [ ! -d "${'$'}PERSIST_HOME" ] && [ ! -f "${'$'}PERSIST_DIR/core.tar.gz" ]; then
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

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -n 9; then
  log "Another backup/restore sync is active; skipping restore."
  exit 0
fi

STAGE="$(mktemp -d /tmp/codespace-persist-restore.XXXXXX)"
cleanup() {
  rm -rf "${'$'}STAGE" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Keep one safety copy of container default shell configs per boot
if [ ! -d "/tmp/persist-pre-restore.bak" ]; then
  mkdir -p /tmp/persist-pre-restore.bak
  cp -a "${'$'}HOME/.bashrc" "${'$'}HOME/.profile" /tmp/persist-pre-restore.bak/ 2>/dev/null || true
fi

SRC_HOME=""
if [ -d "${'$'}PERSIST_HOME" ] && [ -n "${'$'}(ls -A "${'$'}PERSIST_HOME" 2>/dev/null)" ]; then
  SRC_HOME="${'$'}PERSIST_HOME"
elif [ -f "${'$'}PERSIST_DIR/core.tar.gz" ]; then
  if ! tar -tzf "${'$'}PERSIST_DIR/core.tar.gz" >/dev/null 2>&1; then
    log "ERROR: core.tar.gz failed integrity check; aborting restore."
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
  mkdir -p "${'$'}STAGE/core"
  tar -xzf "${'$'}PERSIST_DIR/core.tar.gz" -C "${'$'}STAGE/core"
  [ -d "${'$'}STAGE/core/home" ] && SRC_HOME="${'$'}STAGE/core/home"
fi

merge_tree() {
  local src="${'$'}1"
  local dst="${'$'}2"
  [ -d "${'$'}src" ] || return 0
  mkdir -p "${'$'}dst"
  if command -v rsync >/dev/null 2>&1; then
    # Ignore vanishing files & never overwrite non-empty target files with 0-byte placeholders
    rsync -a --min-size=1 "${'$'}src/" "${'$'}dst/" 2>/dev/null || true
  else
    cp -a "${'$'}src/." "${'$'}dst/" 2>/dev/null || true
  fi
}

if [ -n "${'$'}SRC_HOME" ]; then
  # Clean SQLite WAL/SHM before replacing opencode.db from clean snapshot
  if [ -f "${'$'}SRC_HOME/.local/share/opencode/opencode.db" ] && [ -s "${'$'}SRC_HOME/.local/share/opencode/opencode.db" ]; then
    rm -f "${'$'}HOME/.local/share/opencode/opencode.db-wal" "${'$'}HOME/.local/share/opencode/opencode.db-shm" 2>/dev/null || true
  fi
  merge_tree "${'$'}SRC_HOME" "${'$'}HOME"
fi

# Decrypt and restore secrets if CODESPACE_PERSIST_KEY is configured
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
        merge_tree "${'$'}STAGE/secrets/home" "${'$'}HOME"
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

# Re-ensure shell hook sourcing even after restoring .bashrc / .profile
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

if [ -d "${'$'}HOME/.ssh" ]; then
  chmod go-w "${'$'}HOME" 2>/dev/null || true
  chmod 700 "${'$'}HOME/.ssh" 2>/dev/null || true
  for f in "${'$'}HOME/.ssh"/*; do
    [ -f "${'$'}f" ] || continue
    case "${'$'}(basename "${'$'}f")" in
      *.pub|known_hosts) chmod 644 "${'$'}f" 2>/dev/null || true ;;
      *) chmod 600 "${'$'}f" 2>/dev/null || true ;;
    esac
  done
  bash "${'$'}SCRIPT_DIR/setup-ssh.sh" >/dev/null 2>&1 || true
fi

for authfile in \
  "${'$'}HOME/.local/share/opencode/auth.json" \
  "${'$'}HOME/.config/opencode/auth.json" \
  "${'$'}HOME/.codex/auth.json" \
  "${'$'}HOME/.gemini/oauth_creds.json" \
  "${'$'}HOME/.claude/.credentials.json" \
  "${'$'}HOME/.claude.json" \
  "${'$'}HOME/.config/gh/hosts.yml"; do
  [ -f "${'$'}authfile" ] && chmod 600 "${'$'}authfile" 2>/dev/null || true
done

mkdir -p "${'$'}STAMP_DIR"
printf '%s' "${'$'}BOOT_ID" > "${'$'}STAMP_FILE"
log "Restore complete (secrets=${'$'}SECRETS_RESTORED)"
"""
}
