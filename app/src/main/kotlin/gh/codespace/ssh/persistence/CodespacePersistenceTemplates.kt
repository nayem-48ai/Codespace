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

    const val MARKER_VERSION = "7"
    private val prettyJson = Json { prettyPrint = true }

    internal const val FAST_PREBUILT_IMAGE = "mcr.microsoft.com/devcontainers/base:ubuntu-24.04"
    internal const val SSHD_FEATURE_ID = "ghcr.io/devcontainers/features/sshd:1"
    internal const val GH_CLI_FEATURE_ID = "ghcr.io/devcontainers/features/github-cli:1"
    internal const val NODE_FEATURE_ID = "ghcr.io/devcontainers/features/node:1"

    internal const val DOCKERFILE = """FROM mcr.microsoft.com/devcontainers/base:ubuntu-24.04

USER root
RUN apt-get update && \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      python3 \
      sqlite3 \
      openssh-server \
      ca-certificates \
      curl && \
    rm -rf /var/lib/apt/lists/*
USER vscode
"""

    internal const val LEGACY_V4_DOCKERFILE = """FROM mcr.microsoft.com/devcontainers/universal:2

USER root
RUN apt-get update && \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      openssh-server openssh-client sqlite3 rsync curl bash git ca-certificates && \
    mkdir -p /var/run/sshd && \
    (grep -q '^PubkeyAuthentication' /etc/ssh/sshd_config || echo 'PubkeyAuthentication yes' >> /etc/ssh/sshd_config) && \
    (grep -q '^AuthorizedKeysFile' /etc/ssh/sshd_config || echo 'AuthorizedKeysFile .ssh/authorized_keys .ssh/authorized_keys2' >> /etc/ssh/sshd_config) && \
    rm -rf /var/lib/apt/lists/*
USER codespace
"""

    fun buildTemplateFiles(
        existingDevcontainerJson: String?,
        isPrivateRepo: Boolean
    ): List<RepoTemplateFile> {
        val files = listOf(
            RepoTemplateFile(
                path = ".devcontainer/Dockerfile",
                content = DOCKERFILE
            ),
            RepoTemplateFile(
                path = ".devcontainer/devcontainer.json",
                content = mergeDevcontainerJson(existingDevcontainerJson)
            ),
            RepoTemplateFile(
                path = ".devcontainer/.persist-config",
                content = buildPersistConfig(isPrivateRepo)
            ),
            RepoTemplateFile(
                path = ".devcontainer/boot.sh",
                content = BOOT_SH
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

    private fun isGeneratedBuildObj(buildObj: JsonObject?): Boolean {
        if (buildObj == null) return false
        val dockerfile = (buildObj["dockerfile"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val context = (buildObj["context"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return dockerfile == "Dockerfile" &&
            (context.isEmpty() || context == ".") &&
            !buildObj.containsKey("args") &&
            !buildObj.containsKey("target")
    }

    internal fun mergeDevcontainerJson(existingJson: String?): String {
        val hookCmd = "bash .devcontainer/boot.sh"
        val defaultLatestFeature = buildJsonObject {
            put("version", "latest")
        }
        val defaultBuildObj = buildJsonObject {
            put("dockerfile", "Dockerfile")
            put("context", ".")
        }
        if (!existingJson.isNullOrBlank()) {
            val stripped = stripJsonLineComments(existingJson)
            val parsed = runCatching { Json.parseToJsonElement(stripped).jsonObject }.getOrNull()
            if (parsed != null) {
                val mutable = parsed.toMutableMap()
                val existingName = (mutable["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val existingImage = (mutable["image"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val existingBuild = runCatching { mutable["build"]?.jsonObject }.getOrNull()
                val existingRemoteUser = (mutable["remoteUser"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val rawStart = (mutable["postStartCommand"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val rawCreate = (mutable["postCreateCommand"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

                val hadAppGeneratedLegacy = existingName == "Codespace Persist" ||
                    existingName == "Codespace" ||
                    rawStart.contains(".devcontainer/post-start.sh") ||
                    rawStart.contains(".devcontainer/setup-ssh.sh") ||
                    rawStart.contains(".persist/sync.sh") ||
                    rawStart.contains(".devcontainer/boot.sh") ||
                    rawCreate.contains(".devcontainer/post-start.sh") ||
                    rawCreate.contains(".devcontainer/setup-ssh.sh") ||
                    rawCreate.contains("openssh-server")

                val shouldUseStandardDockerfile = when {
                    existingName == "Codespace Persist" && isGeneratedBuildObj(existingBuild) -> true
                    existingImage == FAST_PREBUILT_IMAGE && !mutable.containsKey("build") && !mutable.containsKey("dockerFile") -> true
                    existingImage == "mcr.microsoft.com/devcontainers/universal:2" && hadAppGeneratedLegacy -> true
                    !mutable.containsKey("image") && !mutable.containsKey("build") && !mutable.containsKey("dockerFile") -> true
                    else -> false
                }

                if (shouldUseStandardDockerfile) {
                    if (existingName == "Codespace Persist" || existingName.isEmpty()) {
                        mutable["name"] = JsonPrimitive("Codespace")
                    }
                    mutable.remove("image")
                    mutable["build"] = defaultBuildObj
                }

                val existingFeatures = runCatching { mutable["features"]?.jsonObject }.getOrNull()
                val mergedFeatures = (existingFeatures?.toMutableMap() ?: mutableMapOf()).apply {
                    if (!containsKey(SSHD_FEATURE_ID)) {
                        put(SSHD_FEATURE_ID, defaultLatestFeature)
                    }
                    if (!containsKey(GH_CLI_FEATURE_ID)) {
                        put(GH_CLI_FEATURE_ID, defaultLatestFeature)
                    }
                    if (!containsKey(NODE_FEATURE_ID)) {
                        put(NODE_FEATURE_ID, defaultLatestFeature)
                    }
                }
                mutable["features"] = JsonObject(mergedFeatures)

                if (existingRemoteUser.isEmpty() || existingRemoteUser == "codespace" || shouldUseStandardDockerfile) {
                    mutable["remoteUser"] = JsonPrimitive("vscode")
                }

                val existingStart = cleanLegacyHookChain(rawStart)
                mutable["postStartCommand"] = JsonPrimitive(
                    when {
                        existingStart.isEmpty() -> hookCmd
                        existingStart.contains(".devcontainer/boot.sh") -> existingStart
                        else -> "$existingStart && $hookCmd"
                    }
                )

                if (mutable.containsKey("postCreateCommand")) {
                    val cleanedCreate = cleanLegacyHookChain(rawCreate)
                    if (cleanedCreate.isEmpty()) {
                        mutable.remove("postCreateCommand")
                    } else {
                        mutable["postCreateCommand"] = JsonPrimitive(cleanedCreate)
                    }
                }
                return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(mutable)) + "\n"
            }
        }

        val fresh = buildJsonObject {
            put("name", "Codespace")
            put("build", defaultBuildObj)
            put(
                "features",
                buildJsonObject {
                    put(SSHD_FEATURE_ID, defaultLatestFeature)
                    put(GH_CLI_FEATURE_ID, defaultLatestFeature)
                    put(NODE_FEATURE_ID, defaultLatestFeature)
                }
            )
            put("remoteUser", "vscode")
            put("postStartCommand", hookCmd)
        }
        return prettyJson.encodeToString(JsonObject.serializer(), fresh) + "\n"
    }

    private fun cleanLegacyHookChain(command: String): String {
        if (command.isBlank()) return ""
        val hadLegacySshdInstall = command.contains("openssh-server")
        val parts = command.split("&&")
            .map { it.trim() }
            .filter { part ->
                part.isNotBlank() &&
                    !part.contains(".persist/sync.sh") &&
                    !part.contains(".persist/auto-backup.sh") &&
                    !part.contains(".devcontainer/post-start.sh") &&
                    !part.contains(".devcontainer/setup-ssh.sh") &&
                    !part.contains("openssh-server") &&
                    !part.contains("opencode.ai/install") &&
                    !(hadLegacySshdInstall && (part == "apt-get update" || part == "sudo apt-get update"))
            }
        return parts.joinToString(" && ")
    }

    private fun stripJsonLineComments(input: String): String {
        return input.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
    }

    private fun buildPersistConfig(isPrivateRepo: Boolean): String = buildString {
        appendLine("# Codespace Persist Configuration (v$MARKER_VERSION)")
        appendLine("PERSIST_REPO_PRIVATE=${if (isPrivateRepo) "true" else "false"}")
        appendLine("PERSIST_INTERVAL_SEC=300")
        appendLine("PERSIST_MAX_LOG_FILES=5")
    }

    private fun buildPersistReadme(isPrivateRepo: Boolean): String = buildString {
        appendLine("# Codespace Persistent State (`.persist/`)")
        appendLine()
        appendLine("- **Repository Visibility:** ${if (isPrivateRepo) "Private" else "Public (AES-256 secret protection enforced)"}")
        appendLine("- **DevContainer + Tools:** `.devcontainer/Dockerfile` (`ubuntu-24.04` with `python3`, `sqlite3`, `openssh-server`, `ca-certificates`, `curl`) + features `sshd:1`, `github-cli:1`, `node:1`, `" + "\"remoteUser\": \"vscode\"" + "`, and non-blocking `postStartCommand: \"bash .devcontainer/boot.sh\"`.")
        appendLine("- **Unified Persistence System:** Powered by `.devcontainer/boot.sh`, `restore.sh`, `backup.sh`, `shell-hook.sh`, and `auto-backup-loop.sh` (sync interval: 300s + detached boot, shell-exit, and manual sync).")
        appendLine("- **`.persist/home.tar.gz` & `root.tar.gz`:** Full verified archives of `\$HOME` (including `~/.local/bin`, `~/.opencode`, `~/.npm-global` + global npm `node_modules`, `~/.nvm`, `~/.cargo/bin`, `~/.bun`, OpenCode `opencode.db` via atomic `sqlite3 .backup`) and `/root`, excluding only caches, Trash, temp files, and sockets.")
        appendLine("- **`secrets.enc`:** AES-256-PBKDF2 encrypted auth tokens and private SSH keys (`CODESPACE_PERSIST_KEY`).")
        appendLine("- **Isolated Worktree Push:** `backup.sh` commits and pushes `.persist/` via a temporary git worktree + `GIT_INDEX_FILE` to both target branch and `refs/persist/latest` so dirty workspaces never block syncs.")
    }

    private const val PERSIST_GITIGNORE = """# Never commit staging, locks, or unencrypted secret temp files
.tmp/
.lock
*.tmp
*.part
raw-secrets/
sync.log
"""

    private const val BOOT_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"

chmod +x "${'$'}SCRIPT_DIR"/*.sh 2>/dev/null || true

resolve_active_home() {
  local _uid _uname _p_home
  _uid="${'$'}(id -u)"
  _uname="${'$'}(id -un 2>/dev/null || true)"
  if [ -n "${'$'}{HOME:-}" ] && [ "${'$'}HOME" != "/" ] && [ -d "${'$'}HOME" ]; then
    if [ "${'$'}_uid" -ne 0 ] || [ "${'$'}HOME" != "/root" ]; then
      printf '%s\n' "${'$'}HOME"
      return 0
    fi
  fi
  _p_home="${'$'}(getent passwd "${'$'}_uid" 2>/dev/null | cut -d: -f6 || true)"
  if [ -n "${'$'}_p_home" ] && [ -d "${'$'}_p_home" ] && { [ "${'$'}_uid" -ne 0 ] || [ "${'$'}_p_home" != "/root" ]; }; then
    printf '%s\n' "${'$'}_p_home"
    return 0
  fi
  for _u in "${'$'}{SUDO_USER:-}" "${'$'}{REMOTE_USER:-}" "${'$'}{GITHUB_USER:-}" "${'$'}_uname" vscode codespace node; do
    if [ -n "${'$'}_u" ] && [ "${'$'}_u" != "root" ] && [ -d "/home/${'$'}_u" ]; then
      printf '/home/%s\n' "${'$'}_u"
      return 0
    fi
  done
  for _hd in /home/*; do
    if [ -d "${'$'}_hd" ] && [ "${'$'}(basename "${'$'}_hd")" != "lost+found" ]; then
      printf '%s\n' "${'$'}_hd"
      return 0
    fi
  done
  printf '%s\n' "${'$'}{HOME:-/home/vscode}"
}

HOME="${'$'}(resolve_active_home)"
export HOME

# Retire legacy conflicting scripts/processes without touching system sshd
if command -v pkill >/dev/null 2>&1; then
  pkill -f "\.persist/(auto-backup|sync)\.sh" 2>/dev/null || true
fi
rm -f \
  "${'$'}REPO_ROOT/.persist/sync.sh" \
  "${'$'}REPO_ROOT/.persist/auto-backup.sh" \
  "${'$'}REPO_ROOT/.persist/sync.log" \
  "${'$'}SCRIPT_DIR/setup-ssh.sh" \
  "${'$'}SCRIPT_DIR/post-start.sh" 2>/dev/null || true

# Persist token env vars securely into user config when supplied by Codespaces secrets (never echoed)
PERSIST_CFG_DIR="${'$'}HOME/.config/codespace-persist"
umask 077
mkdir -p "${'$'}PERSIST_CFG_DIR" 2>/dev/null || true
if [ -n "${'$'}{CODESPACE_PERSIST_KEY:-}" ] && [ ! -s "${'$'}PERSIST_CFG_DIR/key" ]; then
  printf '%s' "${'$'}CODESPACE_PERSIST_KEY" > "${'$'}PERSIST_CFG_DIR/key" 2>/dev/null || true
  chmod 600 "${'$'}PERSIST_CFG_DIR/key" 2>/dev/null || true
fi
_ENV_GIT_TOKEN="${'$'}{CODESPACE_GIT_TOKEN:-${'$'}{GITHUB_TOKEN:-}}"
if [ -n "${'$'}_ENV_GIT_TOKEN" ] && [ ! -s "${'$'}PERSIST_CFG_DIR/git-token" ]; then
  printf '%s' "${'$'}_ENV_GIT_TOKEN" > "${'$'}PERSIST_CFG_DIR/git-token" 2>/dev/null || true
  chmod 600 "${'$'}PERSIST_CFG_DIR/git-token" 2>/dev/null || true
fi

# Configure non-interactive git credential helper via x-access-token (never logs raw tokens)
CRED_HELPER="${'$'}PERSIST_CFG_DIR/git-cred-helper.sh"
cat > "${'$'}CRED_HELPER" <<'CREDEOF' 2>/dev/null || true
#!/usr/bin/env bash
_tok="${'$'}{GITHUB_TOKEN:-${'$'}{CODESPACE_GIT_TOKEN:-}}"
if [ -z "${'$'}{_tok}" ] && [ -r "${'$'}{HOME}/.config/codespace-persist/git-token" ]; then
  _tok="$(tr -d '\r\n' < "${'$'}{HOME}/.config/codespace-persist/git-token" 2>/dev/null || true)"
fi
if [ -z "${'$'}{_tok}" ]; then
  for _tf in /home/*/.config/codespace-persist/git-token /root/.config/codespace-persist/git-token; do
    if [ -r "${'$'}{_tf}" ]; then
      _tok="$(tr -d '\r\n' < "${'$'}{_tf}" 2>/dev/null || true)"
      [ -n "${'$'}{_tok}" ] && break
    fi
  done
fi
if [ -n "${'$'}{_tok}" ]; then
  printf 'username=x-access-token\npassword=%s\n' "${'$'}{_tok}"
fi
CREDEOF
chmod 700 "${'$'}CRED_HELPER" 2>/dev/null || true

export GIT_TERMINAL_PROMPT=0
if command -v git >/dev/null 2>&1; then
  if [ -x "${'$'}CRED_HELPER" ]; then
    git config --global credential.helper "${'$'}CRED_HELPER" 2>/dev/null || true
  else
    git config --global credential.helper '!f() { _t="${'$'}{GITHUB_TOKEN:-${'$'}{CODESPACE_GIT_TOKEN:-}}"; [ -n "${'$'}_t" ] && { echo "username=x-access-token"; echo "password=${'$'}_t"; }; }; f' 2>/dev/null || true
  fi
fi

# Idempotently wire shell-hook.sh into .bashrc, .profile, and .zshrc
HOOK_MARKER="# >>> codespace-persist >>>"
HOOK_END="# <<< codespace-persist <<<"
HOOK_BLOCK="${'$'}(cat <<EOF
${'$'}HOOK_MARKER
export CODESPACE_PERSIST_REPO_ROOT="${'$'}REPO_ROOT"
if [ -f "${'$'}REPO_ROOT/.devcontainer/shell-hook.sh" ]; then
  . "${'$'}REPO_ROOT/.devcontainer/shell-hook.sh"
fi
${'$'}HOOK_END
EOF
)"

wire_rc_for_home() {
  local th="${'$'}1"
  [ -d "${'$'}th" ] && [ -w "${'$'}th" ] || return 0
  for rc_name in .bashrc .profile .zshrc; do
    local rc_file="${'$'}th/${'$'}rc_name"
    touch "${'$'}rc_file" 2>/dev/null || continue
    if grep -Eq '\.persist/(sync|auto-backup)\.sh' "${'$'}rc_file" 2>/dev/null; then
      grep -Ev '\.persist/(sync|auto-backup)\.sh' "${'$'}rc_file" > "${'$'}rc_file.tmp" 2>/dev/null && mv -f "${'$'}rc_file.tmp" "${'$'}rc_file" || true
    fi
    if ! grep -Fq "${'$'}HOOK_MARKER" "${'$'}rc_file" 2>/dev/null; then
      printf '\n%s\n' "${'$'}HOOK_BLOCK" >> "${'$'}rc_file" 2>/dev/null || true
    fi
  done
  if [ "${'$'}(id -u)" -eq 0 ] && [ "${'$'}th" != "/root" ]; then
    local tu="${'$'}(basename "${'$'}th")"
    id "${'$'}tu" >/dev/null 2>&1 && chown "${'$'}tu:${'$'}tu" "${'$'}th/.bashrc" "${'$'}th/.profile" "${'$'}th/.zshrc" 2>/dev/null || true
  fi
}

wire_rc_for_home "${'$'}{HOME:-}"
if [ "${'$'}(id -u)" -eq 0 ]; then
  for uh in /home/*; do
    [ -d "${'$'}uh" ] && [ "${'$'}uh" != "${'$'}{HOME:-}" ] && wire_rc_for_home "${'$'}uh"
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
  bash "${'$'}1/restore.sh" --startup
  bash "${'$'}1/backup.sh" --quiet --reason=post-start
' _ "${'$'}SCRIPT_DIR" </dev/null >>/tmp/codespace-persist.log 2>&1 &

# Ensure single periodic background auto-backup daemon (every 300s)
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

    private const val SHELL_HOOK_SH = """# Sourced automatically in Codespace bash/zsh/login shells
if [ -z "${'$'}{CODESPACE_PERSIST_REPO_ROOT:-}" ]; then
  if [ -n "${'$'}{BASH_SOURCE[0]:-}" ]; then
    export CODESPACE_PERSIST_REPO_ROOT="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")/.." && pwd)"
  elif [ -n "${'$'}{0:-}" ] && [ -f "${'$'}(dirname "${'$'}0")/restore.sh" ]; then
    export CODESPACE_PERSIST_REPO_ROOT="$(cd "${'$'}(dirname "${'$'}0")/.." && pwd)"
  fi
fi

# Ensure all user CLI tool binary directories are always on PATH
export PATH="${'$'}HOME/.opencode/bin:${'$'}HOME/.local/bin:${'$'}HOME/.npm-global/bin:${'$'}HOME/node_modules/.bin:${'$'}HOME/.cargo/bin:${'$'}HOME/.bun/bin:${'$'}PATH:/usr/local/bin:/usr/bin:/bin"
if [ -d "${'$'}HOME/.nvm/versions/node" ]; then
  for _nvm_bin in "${'$'}HOME/.nvm/versions/node"/*/bin; do
    [ -d "${'$'}_nvm_bin" ] && export PATH="${'$'}_nvm_bin:${'$'}PATH"
  done
fi

KEY_FILE="${'$'}HOME/.config/codespace-persist/key"
if [ -z "${'$'}{CODESPACE_PERSIST_KEY:-}" ] && [ -r "${'$'}KEY_FILE" ]; then
  export CODESPACE_PERSIST_KEY="${'$'}(tr -d '\r\n' < "${'$'}KEY_FILE")"
fi

_codespace_boot_marker_path() {
  local uid
  uid="$(id -u)"
  if [ -w /run ]; then
    printf '/run/codespace-persist.booted.%s\n' "${'$'}uid"
  elif [ -d /run/codespace-persist ] && [ -w /run/codespace-persist ]; then
    printf '/run/codespace-persist/booted.%s\n' "${'$'}uid"
  elif [ -d /run/lock ] && [ -w /run/lock ]; then
    printf '/run/lock/codespace-persist.booted.%s\n' "${'$'}uid"
  else
    printf '/tmp/codespace-persist.booted.%s\n' "${'$'}uid"
  fi
}

# Auto-trigger idempotent startup restore if tmpfs /run boot marker is absent for this container start
if [ -n "${'$'}{CODESPACE_PERSIST_REPO_ROOT:-}" ] && [ -f "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" ]; then
  _CS_STAMP="$(_codespace_boot_marker_path)"
  if [ ! -f "${'$'}_CS_STAMP" ] && [ ! -f "/run/codespace-persist.booted.${'$'}(id -u)" ] && [ ! -f "/run/codespace-persist.booted" ]; then
    nohup bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" --startup </dev/null >>/tmp/codespace-persist.log 2>&1 &
  fi
fi

persist-backup() {
  bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --reason=manual "${'$'}@"
}

persist-restore() {
  bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" --force "${'$'}@"
}

persist-status() {
  local _pid_file="/tmp/codespace-persist-daemon.pid"
  local _daemon="stopped"
  if [ -f "${'$'}_pid_file" ]; then
    local _pid
    _pid="$(cat "${'$'}_pid_file" 2>/dev/null || true)"
    if [ -n "${'$'}_pid" ] && kill -0 "${'$'}_pid" 2>/dev/null; then
      _daemon="running (pid=${'$'}_pid)"
    fi
  fi
  local _stamp
  _stamp="$(_codespace_boot_marker_path)"
  local _restored="no"
  if [ -f "${'$'}_stamp" ]; then
    _restored="yes (${'$'}(cat "${'$'}_stamp" 2>/dev/null || true))"
  elif [ -f "/run/codespace-persist.booted" ]; then
    _restored="yes (${'$'}(cat /run/codespace-persist.booted 2>/dev/null || true))"
  fi
  printf 'daemon: %s\n' "${'$'}_daemon"
  printf 'restored: %s\n' "${'$'}_restored"
  if [ -n "${'$'}{CODESPACE_PERSIST_REPO_ROOT:-}" ] && [ -f "${'$'}CODESPACE_PERSIST_REPO_ROOT/.persist/manifest.json" ]; then
    printf 'manifest:\n'
    cat "${'$'}CODESPACE_PERSIST_REPO_ROOT/.persist/manifest.json"
  fi
  if [ -f /tmp/codespace-persist.log ]; then
    printf 'recent log:\n'
    tail -n 10 /tmp/codespace-persist.log
  fi
}

case "${'$'}-" in
  *i*)
    _codespace_persist_on_exit() {
      if [ -f "${'$'}{CODESPACE_PERSIST_REPO_ROOT:-}/.devcontainer/backup.sh" ]; then
        nohup bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/backup.sh" --quiet --reason=shell-exit </dev/null >>/tmp/codespace-persist.log 2>&1 &
      fi
    }
    trap _codespace_persist_on_exit EXIT SIGHUP
    ;;
esac
"""

    private const val AUTO_BACKUP_LOOP_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
INTERVAL=300
if [ -f "${'$'}SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "${'$'}SCRIPT_DIR/.persist-config" || true
  INTERVAL="${'$'}{PERSIST_INTERVAL_SEC:-300}"
fi

while true; do
  sleep "${'$'}INTERVAL"
  bash "${'$'}SCRIPT_DIR/backup.sh" --quiet --reason=periodic >>/tmp/codespace-persist.log 2>&1 || true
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
mkdir -p "${'$'}PERSIST_DIR/.tmp"

# Resolve active Codespace user's real HOME dynamically (never hardcode usernames)
if [ -z "${'$'}{HOME:-}" ] || [ "${'$'}HOME" = "/" ]; then
  HOME="$(getent passwd "${'$'}(id -u 2>/dev/null || echo 1000)" 2>/dev/null | cut -d: -f6 || echo /home/vscode)"
  export HOME
fi
if [ "${'$'}(id -u)" -eq 0 ]; then
  _FOUND_HOME=""
  for _u in "${'$'}{SUDO_USER:-}" "${'$'}{REMOTE_USER:-}" "${'$'}{GITHUB_USER:-}" vscode codespace node; do
    if [ -n "${'$'}_u" ] && [ "${'$'}_u" != "root" ] && [ -d "/home/${'$'}_u" ]; then
      _FOUND_HOME="/home/${'$'}_u"
      break
    fi
  done
  if [ -z "${'$'}_FOUND_HOME" ]; then
    for _hd in /home/*; do
      if [ -d "${'$'}_hd" ] && [ "${'$'}(basename "${'$'}_hd")" != "lost+found" ]; then
        _FOUND_HOME="${'$'}_hd"
        break
      fi
    done
  fi
  if [ -n "${'$'}_FOUND_HOME" ]; then
    HOME="${'$'}_FOUND_HOME"
    export HOME
  fi
fi

# Retire any conflicting legacy .persist scripts
rm -f "${'$'}PERSIST_DIR/sync.sh" "${'$'}PERSIST_DIR/auto-backup.sh" "${'$'}PERSIST_DIR/sync.log" 2>/dev/null || true

REPO_PRIVATE="false"
MAX_LOGS="5"
if [ -f "${'$'}SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "${'$'}SCRIPT_DIR/.persist-config" || true
  REPO_PRIVATE="${'$'}{PERSIST_REPO_PRIVATE:-false}"
  MAX_LOGS="${'$'}{PERSIST_MAX_LOG_FILES:-5}"
fi

KEY_FILE="${'$'}HOME/.config/codespace-persist/key"
PASSKEY="${'$'}{CODESPACE_PERSIST_KEY:-}"
if [ -z "${'$'}PASSKEY" ] && [ -r "${'$'}KEY_FILE" ]; then
  PASSKEY="${'$'}(tr -d '\r\n' < "${'$'}KEY_FILE")"
fi
if [ -z "${'$'}PASSKEY" ]; then
  for _kf in /home/*/.config/codespace-persist/key /root/.config/codespace-persist/key; do
    if [ -r "${'$'}_kf" ]; then
      PASSKEY="${'$'}(tr -d '\r\n' < "${'$'}_kf")"
      break
    fi
  done
fi

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -n 9; then
  log "Another backup/restore sync is active; skipping."
  exit 0
fi

STAGE="$(mktemp -d "${'$'}PERSIST_DIR/.tmp/stage.XXXXXX")"
TMP_WT="${'$'}STAGE/wt"
cleanup() {
  if [ -d "${'$'}TMP_WT" ] && git -C "${'$'}REPO_ROOT" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    git -C "${'$'}REPO_ROOT" worktree remove --force "${'$'}TMP_WT" >/dev/null 2>&1 || true
    git -C "${'$'}REPO_ROOT" worktree prune >/dev/null 2>&1 || true
  fi
  rm -rf "${'$'}STAGE" "${'$'}PERSIST_DIR"/*.tmp 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Prune transient OpenCode & /tmp .out/.log files so snapshots stay compact
for logdir in "${'$'}HOME/.local/share/opencode/log" "${'$'}HOME/.cache/opencode/log"; do
  if [ -d "${'$'}logdir" ]; then
    ls -1t "${'$'}logdir"/*.out "${'$'}logdir"/*.log 2>/dev/null | tail -n +"${'$'}((MAX_LOGS + 1))" | xargs -r rm -f || true
    find "${'$'}logdir" -type f -name '*.out' -size +5M -delete 2>/dev/null || true
  fi
done
find /tmp -maxdepth 1 -type f -name '*.out' -mtime +1 -delete 2>/dev/null || true

STAGE_HOME="${'$'}STAGE/home"
STAGE_ROOT="${'$'}STAGE/root"
SECRET_HOME="${'$'}STAGE/secrets/home"
mkdir -p "${'$'}STAGE_HOME" "${'$'}STAGE_ROOT" "${'$'}SECRET_HOME"

copy_nonempty_file() {
  local rel="${'$'}1"
  local dst_base="${'$'}2"
  local src="${'$'}HOME/${'$'}rel"
  if [ ! -f "${'$'}src" ] || [ ! -s "${'$'}src" ]; then return 0; fi
  mkdir -p "${'$'}dst_base/${'$'}(dirname "${'$'}rel")"
  cp -a "${'$'}src" "${'$'}dst_base/${'$'}rel" 2>/dev/null || true
}

# Build dynamic exclusion list ONLY for caches, Trash, sockets, temp files, .persist, raw WAL, and sensitive auth/SSH secrets
# IMPORTANT: Never exclude node_modules globally inside HOME so ~/.npm-global/lib/node_modules CLIs (codex, claude, gemini) survive!
EXCLUDES_FILE="${'$'}STAGE/home.excludes"
cat > "${'$'}EXCLUDES_FILE" <<'EXEOF'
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

if [ -d "${'$'}HOME" ]; then
  (
    cd "${'$'}HOME" && find . \( -name '*.log' -o -name '*.out' \) -size +5M 2>/dev/null | sed 's@^\./@@' >> "${'$'}EXCLUDES_FILE" || true
    cd "${'$'}HOME" && find . -type s 2>/dev/null | sed 's@^\./@@' >> "${'$'}EXCLUDES_FILE" || true
    if [ -d "${'$'}HOME/.ssh" ]; then
      for sf in "${'$'}HOME/.ssh"/*; do
        [ -f "${'$'}sf" ] || continue
        case "${'$'}(basename "${'$'}sf")" in
          *.pub|authorized_keys|config|known_hosts) ;;
          *) printf '.ssh/%s\n' "${'$'}(basename "${'$'}sf")" >> "${'$'}EXCLUDES_FILE" ;;
        esac
      done
    fi
  )
fi

# 1. Stage ${'$'}HOME (preserves ~/.local/bin, ~/.opencode, ~/.npm-global + node_modules, ~/.nvm, ~/.cargo/bin, ~/.bun, user files, AI configs/sessions)
if [ -d "${'$'}HOME" ]; then
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --delete --max-size=95m --exclude-from="${'$'}EXCLUDES_FILE" "${'$'}HOME/" "${'$'}STAGE_HOME/" 2>/dev/null || true
  else
    tar --exclude-from="${'$'}EXCLUDES_FILE" -cf - -C "${'$'}HOME" . 2>/dev/null | tar -xf - -C "${'$'}STAGE_HOME" 2>/dev/null || true
  fi
fi

# 1b. Stage /root if readable (directly or via sudo -n) so root tools, configs, and scripts also persist
ROOT_CAPTURED="false"
if [ "${'$'}HOME" != "/root" ] && [ -d /root ]; then
  ROOT_EXCLUDES="${'$'}STAGE/root.excludes"
  cat > "${'$'}ROOT_EXCLUDES" <<'REXEOF'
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
      rsync -a --max-size=95m --exclude-from="${'$'}ROOT_EXCLUDES" /root/ "${'$'}STAGE_ROOT/" 2>/dev/null || true
    else
      tar --exclude-from="${'$'}ROOT_EXCLUDES" -cf - -C /root . 2>/dev/null | tar -xf - -C "${'$'}STAGE_ROOT" 2>/dev/null || true
    fi
    [ -n "${'$'}(ls -A "${'$'}STAGE_ROOT" 2>/dev/null)" ] && ROOT_CAPTURED="true"
  elif command -v sudo >/dev/null 2>&1 && sudo -n test -r /root 2>/dev/null; then
    if sudo -n tar --exclude-from="${'$'}ROOT_EXCLUDES" -cf - -C /root . 2>/dev/null | tar -xf - -C "${'$'}STAGE_ROOT" 2>/dev/null; then
      [ -n "${'$'}(ls -A "${'$'}STAGE_ROOT" 2>/dev/null)" ] && ROOT_CAPTURED="true"
    fi
  fi
fi

# 2. Safe SQLite atomic backup + integrity verify for OpenCode DB
DB_SRC="${'$'}HOME/.local/share/opencode/opencode.db"
DB_DST="${'$'}STAGE_HOME/.local/share/opencode/opencode.db"
if [ -f "${'$'}DB_SRC" ] && [ -s "${'$'}DB_SRC" ]; then
  mkdir -p "${'$'}STAGE_HOME/.local/share/opencode"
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

# Keep SSH public/authorized keys explicitly synchronized
if [ -d "${'$'}HOME/.ssh" ]; then
  mkdir -p "${'$'}STAGE_HOME/.ssh"
  for f in "${'$'}HOME/.ssh/authorized_keys" "${'$'}HOME/.ssh/config" "${'$'}HOME/.ssh/known_hosts" "${'$'}HOME/.ssh"/*.pub; do
    if [ -f "${'$'}f" ] && [ -s "${'$'}f" ]; then
      cp -a "${'$'}f" "${'$'}STAGE_HOME/.ssh/" 2>/dev/null || true
    fi
  done
fi

# 3. Record installed CLI tools so rebuilt containers restore missing CLIs cleanly
export PATH="${'$'}HOME/.opencode/bin:${'$'}HOME/.local/bin:${'$'}HOME/.npm-global/bin:${'$'}HOME/node_modules/.bin:${'$'}HOME/.cargo/bin:${'$'}HOME/.bun/bin:${'$'}PATH:/usr/local/bin:/usr/bin:/bin"
if [ -d "${'$'}HOME/.nvm/versions/node" ]; then
  for _d in "${'$'}HOME/.nvm/versions/node"/*/bin; do
    [ -d "${'$'}_d" ] && export PATH="${'$'}_d:${'$'}PATH"
  done
fi
CLI_MANIFEST_TMP="${'$'}PERSIST_DIR/cli-packages.txt.tmp"
: > "${'$'}CLI_MANIFEST_TMP"
for cli in opencode codex claude gemini; do
  if command -v "${'$'}cli" >/dev/null 2>&1; then
    printf '%s\n' "${'$'}cli" >> "${'$'}CLI_MANIFEST_TMP"
  fi
done
mv -f "${'$'}CLI_MANIFEST_TMP" "${'$'}PERSIST_DIR/cli-packages.txt"

# 3b. Diff-aware tree digest (tracked in .persist/.last-tree-digest across rebuilds)
DIGEST_FILE="${'$'}PERSIST_DIR/.last-tree-digest"
compute_stage_digest() {
  if command -v python3 >/dev/null 2>&1; then
    python3 - "${'$'}STAGE_HOME" "${'$'}STAGE_ROOT" "${'$'}PERSIST_DIR/cli-packages.txt" "${'$'}{PASSKEY:+1}" <<'PYEOF'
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
      (cd "${'$'}STAGE_HOME" && find . -type f -o -type l 2>/dev/null | LC_ALL=C sort | xargs -r ls -ln 2>/dev/null) || true
      (cd "${'$'}STAGE_ROOT" && find . -type f -o -type l 2>/dev/null | LC_ALL=C sort | xargs -r ls -ln 2>/dev/null) || true
      cat "${'$'}PERSIST_DIR/cli-packages.txt" 2>/dev/null || true
      printf 'sec=%s\n' "${'$'}{PASSKEY:+1}"
    } | sha256sum | awk '{print ${'$'}1}'
  fi
}

CUR_DIGEST="$(compute_stage_digest 2>/dev/null || echo '')"
PREV_DIGEST="$(cat "${'$'}DIGEST_FILE" 2>/dev/null || echo '')"
NEEDS_SNAPSHOT=1
if [ "${'$'}REASON" != "manual" ] && [ -n "${'$'}CUR_DIGEST" ] && [ "${'$'}CUR_DIGEST" = "${'$'}PREV_DIGEST" ] && \
   [ -s "${'$'}PERSIST_DIR/home.tar.gz" ] && [ -s "${'$'}PERSIST_DIR/manifest.json" ] && \
   { [ "${'$'}ROOT_CAPTURED" != "true" ] || [ -s "${'$'}PERSIST_DIR/root.tar.gz" ]; } && \
   { [ -z "${'$'}PASSKEY" ] || [ -s "${'$'}PERSIST_DIR/secrets.enc" ]; }; then
  NEEDS_SNAPSHOT=0
fi

SECRETS_INCLUDED="false"
ROOT_SHA=""
if [ "${'$'}NEEDS_SNAPSHOT" -eq 1 ]; then
  # 4. Package verified .persist/home.tar.gz atomically (deterministic gzip header)
  HOME_TAR_TMP="${'$'}PERSIST_DIR/home.tar.gz.tmp"
  GZIP=-n tar -czf "${'$'}HOME_TAR_TMP" -C "${'$'}STAGE" home
  tar -tzf "${'$'}HOME_TAR_TMP" >/dev/null
  mv -f "${'$'}HOME_TAR_TMP" "${'$'}PERSIST_DIR/home.tar.gz"
  HOME_SHA="${'$'}(sha256sum "${'$'}PERSIST_DIR/home.tar.gz" | awk '{print ${'$'}1}')"

  # 4b. Package verified .persist/root.tar.gz when /root was captured
  if [ "${'$'}ROOT_CAPTURED" = "true" ]; then
    ROOT_TAR_TMP="${'$'}PERSIST_DIR/root.tar.gz.tmp"
    GZIP=-n tar -czf "${'$'}ROOT_TAR_TMP" -C "${'$'}STAGE" root
    tar -tzf "${'$'}ROOT_TAR_TMP" >/dev/null
    mv -f "${'$'}ROOT_TAR_TMP" "${'$'}PERSIST_DIR/root.tar.gz"
    ROOT_SHA="${'$'}(sha256sum "${'$'}PERSIST_DIR/root.tar.gz" | awk '{print ${'$'}1}')"
  fi

  # Clean up legacy uncompressed mirror / core.tar.gz once verified home.tar.gz is written
  rm -f "${'$'}PERSIST_DIR/core.tar.gz" 2>/dev/null || true
  rm -rf "${'$'}PERSIST_DIR/home" 2>/dev/null || true

  # 5. Sensitive auth/SSH tier: AES-256 encrypted when CODESPACE_PERSIST_KEY is available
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
    GZIP=-n tar -czf "${'$'}SECRET_TAR" -C "${'$'}STAGE/secrets" home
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

  # 6. Write atomic manifest.json
  MANIFEST_TMP="${'$'}PERSIST_DIR/manifest.json.tmp"
  cat > "${'$'}MANIFEST_TMP" <<EOF
{
  "version": 6,
  "updatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "reason": "${'$'}REASON",
  "host": "$(hostname 2>/dev/null || echo codespace)",
  "user": "$(id -un 2>/dev/null || echo codespace)",
  "repoPrivate": ${'$'}REPO_PRIVATE,
  "homeSha256": "${'$'}HOME_SHA",
  "rootIncluded": ${'$'}ROOT_CAPTURED,
  "rootSha256": "${'$'}ROOT_SHA",
  "secretsEncrypted": ${'$'}SECRETS_INCLUDED,
  "secretsSha256": "${'$'}SECRETS_SHA"
}
EOF
  mv -f "${'$'}MANIFEST_TMP" "${'$'}PERSIST_DIR/manifest.json"
  [ -n "${'$'}CUR_DIGEST" ] && printf '%s' "${'$'}CUR_DIGEST" > "${'$'}DIGEST_FILE" 2>/dev/null || true
else
  [ -s "${'$'}PERSIST_DIR/secrets.enc" ] && SECRETS_INCLUDED="true"
fi

# 7. Commit and push ONLY .persist/ using an isolated temporary git worktree + GIT_INDEX_FILE
# This NEVER mutates the user's real .git/index or fails when the workspace has uncommitted edits!
cd "${'$'}REPO_ROOT"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  export GIT_TERMINAL_PROMPT=0
  export GCM_INTERACTIVE=never
  GIT_AUTH_TOKEN="${'$'}{CODESPACE_GIT_TOKEN:-${'$'}{GITHUB_TOKEN:-}}"
  if [ -z "${'$'}GIT_AUTH_TOKEN" ] && [ -r "${'$'}HOME/.config/codespace-persist/git-token" ]; then
    GIT_AUTH_TOKEN="$(tr -d '\r\n' < "${'$'}HOME/.config/codespace-persist/git-token" 2>/dev/null || true)"
  fi
  if [ -z "${'$'}GIT_AUTH_TOKEN" ]; then
    for _tf in /home/*/.config/codespace-persist/git-token /root/.config/codespace-persist/git-token; do
      if [ -r "${'$'}_tf" ]; then
        GIT_AUTH_TOKEN="$(tr -d '\r\n' < "${'$'}_tf" 2>/dev/null || true)"
        [ -n "${'$'}GIT_AUTH_TOKEN" ] && break
      fi
    done
  fi
  if [ -z "${'$'}GIT_AUTH_TOKEN" ] && command -v gh >/dev/null 2>&1; then
    GIT_AUTH_TOKEN="$(gh auth token 2>/dev/null || true)"
  fi

  run_git_net() {
    local _cred_args=()
    if [ -n "${'$'}GIT_AUTH_TOKEN" ]; then
      export _PERSIST_GIT_TOKEN="${'$'}GIT_AUTH_TOKEN"
      _cred_args=(-c credential.helper= -c credential.helper='!f() { echo "username=x-access-token"; echo "password=${'$'}_PERSIST_GIT_TOKEN"; }; f')
    fi
    if command -v timeout >/dev/null 2>&1; then
      GIT_TERMINAL_PROMPT=0 timeout 25 git "${'$'}{_cred_args[@]}" "${'$'}@" </dev/null >/dev/null 2>&1
    else
      GIT_TERMINAL_PROMPT=0 git "${'$'}{_cred_args[@]}" "${'$'}@" </dev/null >/dev/null 2>&1
    fi
  }

  CUR_BRANCH="$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo HEAD)"
  TARGET_BRANCH="${'$'}CUR_BRANCH"
  if [ "${'$'}TARGET_BRANCH" = "HEAD" ] || [ -z "${'$'}TARGET_BRANCH" ]; then
    TARGET_BRANCH="$(git symbolic-ref --short refs/remotes/origin/HEAD 2>/dev/null | sed 's@^origin/@@' || true)"
    [ -n "${'$'}TARGET_BRANCH" ] || TARGET_BRANCH="main"
  fi

  HAS_ORIGIN=0
  if git remote get-url origin >/dev/null 2>&1; then
    HAS_ORIGIN=1
    run_git_net fetch origin "${'$'}TARGET_BRANCH" || true
  fi

  choose_base_ref() {
    if [ "${'$'}HAS_ORIGIN" -eq 1 ] && git show-ref --verify --quiet "refs/remotes/origin/${'$'}TARGET_BRANCH"; then
      echo "refs/remotes/origin/${'$'}TARGET_BRANCH"
    elif git rev-parse --verify HEAD >/dev/null 2>&1; then
      echo "HEAD"
    elif git show-ref --verify --quiet refs/persist/latest; then
      echo "refs/persist/latest"
    else
      echo ""
    fi
  }

  build_persist_commit() {
    local base_ref="${'$'}1"
    local tmp_index="${'$'}STAGE/git.index"
    rm -f "${'$'}tmp_index" 2>/dev/null || true

    if [ -d "${'$'}TMP_WT" ]; then
      git -C "${'$'}REPO_ROOT" worktree remove --force "${'$'}TMP_WT" >/dev/null 2>&1 || true
      rm -rf "${'$'}TMP_WT" 2>/dev/null || true
    fi

    if [ -n "${'$'}base_ref" ]; then
      git -C "${'$'}REPO_ROOT" worktree add --detach --no-checkout "${'$'}TMP_WT" "${'$'}base_ref" >/dev/null 2>&1 || return 1
      GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}TMP_WT" read-tree "${'$'}base_ref" 2>/dev/null || return 1
    else
      mkdir -p "${'$'}TMP_WT"
      GIT_INDEX_FILE="${'$'}tmp_index" : > "${'$'}tmp_index"
    fi

    mkdir -p "${'$'}TMP_WT/.persist"
    for pf in \
      home.tar.gz \
      root.tar.gz \
      manifest.json \
      secrets.enc \
      .last-tree-digest \
      cli-packages.txt \
      .gitignore \
      README.md; do
      if [ -f "${'$'}PERSIST_DIR/${'$'}pf" ]; then
        cp -a "${'$'}PERSIST_DIR/${'$'}pf" "${'$'}TMP_WT/.persist/${'$'}pf"
      fi
    done

    local git_dir="${'$'}TMP_WT"
    if [ -n "${'$'}base_ref" ]; then
      GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}git_dir" rm -f -r --cached --ignore-unmatch \
        .persist/sync.sh .persist/auto-backup.sh .persist/sync.log .persist/core.tar.gz .persist/home >/dev/null 2>&1 || true
      for pf in home.tar.gz root.tar.gz manifest.json secrets.enc .last-tree-digest cli-packages.txt .gitignore README.md; do
        [ -f "${'$'}git_dir/.persist/${'$'}pf" ] && GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}git_dir" add -f -- ".persist/${'$'}pf" >/dev/null 2>&1 || true
      done
      if GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}git_dir" diff-index --cached --quiet "${'$'}base_ref" -- .persist; then
        echo ""
        return 0
      fi
      local new_tree
      new_tree="$(GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}git_dir" write-tree 2>/dev/null || true)"
      [ -n "${'$'}new_tree" ] || return 1
      git -C "${'$'}REPO_ROOT" -c user.name="Codespace Persist" -c user.email="persist@codespace.local" \
        commit-tree "${'$'}new_tree" -p "${'$'}base_ref" -m "chore(persist): sync snapshot (${'$'}REASON)" 2>/dev/null || return 1
    else
      for pf in home.tar.gz root.tar.gz manifest.json secrets.enc .last-tree-digest cli-packages.txt .gitignore README.md; do
        [ -f "${'$'}PERSIST_DIR/${'$'}pf" ] && GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}REPO_ROOT" add -f -- ".persist/${'$'}pf" >/dev/null 2>&1 || true
      done
      local new_tree
      new_tree="$(GIT_INDEX_FILE="${'$'}tmp_index" git -C "${'$'}REPO_ROOT" write-tree 2>/dev/null || true)"
      [ -n "${'$'}new_tree" ] || return 1
      git -C "${'$'}REPO_ROOT" -c user.name="Codespace Persist" -c user.email="persist@codespace.local" \
        commit-tree "${'$'}new_tree" -m "chore(persist): sync snapshot (${'$'}REASON)" 2>/dev/null || return 1
    fi
  }

  PUSHED=0
  if [ "${'$'}NEEDS_SNAPSHOT" -eq 1 ]; then
    BASE_REF="$(choose_base_ref)"
    COMMIT_SHA="$(build_persist_commit "${'$'}BASE_REF" || true)"
    if [ -n "${'$'}COMMIT_SHA" ]; then
      git -C "${'$'}REPO_ROOT" update-ref refs/persist/latest "${'$'}COMMIT_SHA" 2>/dev/null || true
      if [ "${'$'}HAS_ORIGIN" -eq 1 ]; then
        if run_git_net push origin "${'$'}COMMIT_SHA:refs/heads/${'$'}TARGET_BRANCH"; then
          git -C "${'$'}REPO_ROOT" update-ref "refs/remotes/origin/${'$'}TARGET_BRANCH" "${'$'}COMMIT_SHA" 2>/dev/null || true
          run_git_net push -f origin "${'$'}COMMIT_SHA:refs/persist/latest" || true
          PUSHED=1
        else
          # Remote moved concurrently; fetch latest origin target and replay cleanly in isolated worktree
          run_git_net fetch origin "${'$'}TARGET_BRANCH" || true
          RETRY_BASE="$(choose_base_ref)"
          RETRY_COMMIT="$(build_persist_commit "${'$'}RETRY_BASE" || true)"
          if [ -n "${'$'}RETRY_COMMIT" ]; then
            git -C "${'$'}REPO_ROOT" update-ref refs/persist/latest "${'$'}RETRY_COMMIT" 2>/dev/null || true
            if run_git_net push origin "${'$'}RETRY_COMMIT:refs/heads/${'$'}TARGET_BRANCH"; then
              git -C "${'$'}REPO_ROOT" update-ref "refs/remotes/origin/${'$'}TARGET_BRANCH" "${'$'}RETRY_COMMIT" 2>/dev/null || true
              run_git_net push -f origin "${'$'}RETRY_COMMIT:refs/persist/latest" || true
              PUSHED=1
            fi
          fi
          if [ "${'$'}PUSHED" -eq 0 ]; then
            run_git_net push -f origin "${'$'}COMMIT_SHA:refs/persist/latest" || true
            log "Offline or push deferred; snapshot saved in refs/persist/latest."
          fi
        fi
      fi
    fi
  elif [ "${'$'}HAS_ORIGIN" -eq 1 ] && git show-ref --verify --quiet refs/persist/latest && \
       git show-ref --verify --quiet "refs/remotes/origin/${'$'}TARGET_BRANCH"; then
    # Retry pushing a deferred offline snapshot if refs/persist/latest has newer content than origin
    LOCAL_PERSIST="$(git rev-parse refs/persist/latest 2>/dev/null || true)"
    REMOTE_HEAD="$(git rev-parse "refs/remotes/origin/${'$'}TARGET_BRANCH" 2>/dev/null || true)"
    if [ -n "${'$'}LOCAL_PERSIST" ] && [ -n "${'$'}REMOTE_HEAD" ] && \
       ! git merge-base --is-ancestor "${'$'}LOCAL_PERSIST" "${'$'}REMOTE_HEAD" 2>/dev/null; then
      REPLAY_COMMIT="$(build_persist_commit "${'$'}REMOTE_HEAD" || true)"
      if [ -n "${'$'}REPLAY_COMMIT" ] && run_git_net push origin "${'$'}REPLAY_COMMIT:refs/heads/${'$'}TARGET_BRANCH"; then
        git -C "${'$'}REPO_ROOT" update-ref refs/persist/latest "${'$'}REPLAY_COMMIT" 2>/dev/null || true
        git -C "${'$'}REPO_ROOT" update-ref "refs/remotes/origin/${'$'}TARGET_BRANCH" "${'$'}REPLAY_COMMIT" 2>/dev/null || true
        run_git_net push -f origin "${'$'}REPLAY_COMMIT:refs/persist/latest" || true
        PUSHED=1
      fi
    fi
  fi
fi

log "Backup complete (reason=${'$'}REASON, updated=${'$'}NEEDS_SNAPSHOT, secrets=${'$'}SECRETS_INCLUDED, root=${'$'}ROOT_CAPTURED, pushed=${'$'}{PUSHED:-0})"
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
OPENCODE_BACKUP_DIR="${'$'}REPO_ROOT/opencode-backup"

# Resolve active Codespace user HOME dynamically
if [ -z "${'$'}{HOME:-}" ] || [ "${'$'}HOME" = "/" ]; then
  HOME="$(getent passwd "${'$'}(id -u 2>/dev/null || echo 1000)" 2>/dev/null | cut -d: -f6 || echo /home/vscode)"
  export HOME
fi

# Retire any conflicting legacy .persist scripts
rm -f "${'$'}PERSIST_DIR/sync.sh" "${'$'}PERSIST_DIR/auto-backup.sh" "${'$'}PERSIST_DIR/sync.log" 2>/dev/null || true

# Container boot marker in ephemeral tmpfs /run (resets cleanly on every container start/recreate)
resolve_boot_marker() {
  local uid
  uid="$(id -u)"
  if [ -w /run ]; then
    printf '/run/codespace-persist.booted.%s\n' "${'$'}uid"
    return 0
  fi
  if command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
    sudo -n mkdir -p /run/codespace-persist >/dev/null 2>&1 || true
    sudo -n chmod 1777 /run/codespace-persist >/dev/null 2>&1 || true
    if [ -w /run/codespace-persist ]; then
      printf '/run/codespace-persist/booted.%s\n' "${'$'}uid"
      return 0
    fi
  fi
  if [ -d /run/lock ] && [ -w /run/lock ]; then
    printf '/run/lock/codespace-persist.booted.%s\n' "${'$'}uid"
    return 0
  fi
  printf '/tmp/codespace-persist.booted.%s\n' "${'$'}uid"
}

STAMP_FILE="$(resolve_boot_marker)"
BOOT_SIG="$(hostname 2>/dev/null || echo 'cs'):$(date -u +%Y%m%dT%H%M%SZ)"

HAS_PERSIST=0
if [ -f "${'$'}PERSIST_DIR/home.tar.gz" ] || [ -f "${'$'}PERSIST_DIR/root.tar.gz" ] || \
   [ -f "${'$'}PERSIST_DIR/core.tar.gz" ] || [ -d "${'$'}PERSIST_HOME" ] || \
   [ -f "${'$'}PERSIST_DIR/secrets.enc" ] || [ -d "${'$'}PERSIST_DIR/workspace" ] || \
   [ -d "${'$'}PERSIST_DIR/config/opencode" ] || [ -d "${'$'}PERSIST_DIR/opencode" ]; then
  HAS_PERSIST=1
fi
HAS_OPENCODE_BACKUP=0
if [ -d "${'$'}OPENCODE_BACKUP_DIR" ]; then
  HAS_OPENCODE_BACKUP=1
fi

if [ "${'$'}HAS_PERSIST" -eq 0 ] && [ "${'$'}HAS_OPENCODE_BACKUP" -eq 0 ]; then
  printf '%s' "${'$'}BOOT_SIG" > "${'$'}STAMP_FILE" 2>/dev/null || true
  log "No backup found yet in ${'$'}PERSIST_DIR or ${'$'}OPENCODE_BACKUP_DIR (skipping)."
  exit 0
fi

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -w 8 9; then
  log "Another backup/restore sync is active; skipping restore."
  exit 0
fi

if [ "${'$'}STARTUP" -eq 1 ] && [ "${'$'}FORCE" -eq 0 ] && [ -f "${'$'}STAMP_FILE" ]; then
  exit 0
fi

STAGE="$(mktemp -d /tmp/codespace-persist-restore.XXXXXX)"
cleanup() {
  rm -rf "${'$'}STAGE" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

IS_FRESH_BOOT=0
if [ ! -d "/tmp/persist-pre-restore.bak" ]; then
  IS_FRESH_BOOT=1
  mkdir -p /tmp/persist-pre-restore.bak
  cp -a "${'$'}HOME/.bashrc" "${'$'}HOME/.profile" "${'$'}HOME/.zshrc" /tmp/persist-pre-restore.bak/ 2>/dev/null || true
fi

verify_tar_and_extract() {
  local tar_path="${'$'}1"
  local sha_key="${'$'}2"
  local extract_dir="${'$'}3"
  local expected_sub="${'$'}4"
  [ -f "${'$'}tar_path" ] && [ -s "${'$'}tar_path" ] || return 1
  tar -tzf "${'$'}tar_path" >/dev/null 2>&1 || return 1
  if [ -n "${'$'}sha_key" ] && [ -f "${'$'}PERSIST_DIR/manifest.json" ] && command -v python3 >/dev/null 2>&1; then
    local expected_sha actual_sha
    expected_sha="$(python3 -c "import json,sys; print(json.load(open(sys.argv[1])).get(sys.argv[2],''))" "${'$'}PERSIST_DIR/manifest.json" "${'$'}sha_key" 2>/dev/null || true)"
    actual_sha="$(sha256sum "${'$'}tar_path" | awk '{print ${'$'}1}')"
    if [ -n "${'$'}expected_sha" ] && [ "${'$'}expected_sha" != "${'$'}actual_sha" ]; then
      log "Warning: SHA-256 mismatch on ${'$'}(basename "${'$'}tar_path")."
      return 1
    fi
  fi
  mkdir -p "${'$'}extract_dir"
  tar -xzf "${'$'}tar_path" -C "${'$'}extract_dir" 2>/dev/null || return 1
  [ -d "${'$'}extract_dir/${'$'}expected_sub" ]
}

SRC_HOME=""
# Prioritize verified .persist/home.tar.gz, then legacy core.tar.gz, then uncompressed .persist/home
if verify_tar_and_extract "${'$'}PERSIST_DIR/home.tar.gz" "homeSha256" "${'$'}STAGE/home_pkg" "home"; then
  SRC_HOME="${'$'}STAGE/home_pkg/home"
elif verify_tar_and_extract "${'$'}PERSIST_DIR/core.tar.gz" "coreSha256" "${'$'}STAGE/core_pkg" "home"; then
  SRC_HOME="${'$'}STAGE/core_pkg/home"
elif [ -d "${'$'}PERSIST_HOME" ] && [ -n "${'$'}(ls -A "${'$'}PERSIST_HOME" 2>/dev/null)" ]; then
  SRC_HOME="${'$'}PERSIST_HOME"
fi

SRC_ROOT=""
if verify_tar_and_extract "${'$'}PERSIST_DIR/root.tar.gz" "rootSha256" "${'$'}STAGE/root_pkg" "root"; then
  SRC_ROOT="${'$'}STAGE/root_pkg/root"
fi

OVERWRITE_OLDER=0

merge_tree() {
  local src="${'$'}1"
  local dst="${'$'}2"
  local force_override="${'$'}{3:-${'$'}OVERWRITE_OLDER}"
  [ -d "${'$'}src" ] || return 0
  mkdir -p "${'$'}dst"
  if command -v rsync >/dev/null 2>&1; then
    if [ "${'$'}FORCE" -eq 1 ] || [ "${'$'}force_override" -eq 1 ]; then
      rsync -a --min-size=1 "${'$'}src/" "${'$'}dst/" 2>/dev/null || true
    else
      rsync -a --update --min-size=1 "${'$'}src/" "${'$'}dst/" 2>/dev/null || true
    fi
  else
    if [ "${'$'}FORCE" -eq 1 ] || [ "${'$'}force_override" -eq 1 ]; then
      cp -a "${'$'}src/." "${'$'}dst/" 2>/dev/null || true
    else
      cp -au "${'$'}src/." "${'$'}dst/" 2>/dev/null || cp -a "${'$'}src/." "${'$'}dst/" 2>/dev/null || true
    fi
  fi
}

copy_file_safe() {
  local src="${'$'}1"
  local dst="${'$'}2"
  [ -f "${'$'}src" ] && [ -s "${'$'}src" ] || return 0
  mkdir -p "${'$'}(dirname "${'$'}dst")"
  if [ "${'$'}FORCE" -eq 1 ] || [ "${'$'}OVERWRITE_OLDER" -eq 1 ] || [ ! -f "${'$'}dst" ] || [ ! -s "${'$'}dst" ] || [ "${'$'}src" -nt "${'$'}dst" ]; then
    cp -a "${'$'}src" "${'$'}dst" 2>/dev/null || true
  fi
}

migrate_legacy_persist_to_home() {
  local target_home="${'$'}1"
  if [ -d "${'$'}PERSIST_DIR/config/opencode" ]; then
    merge_tree "${'$'}PERSIST_DIR/config/opencode" "${'$'}target_home/.config/opencode"
  fi
  if [ -d "${'$'}PERSIST_DIR/opencode" ]; then
    merge_tree "${'$'}PERSIST_DIR/opencode" "${'$'}target_home/.local/share/opencode"
  fi
  if [ -d "${'$'}PERSIST_DIR/share/opencode" ]; then
    merge_tree "${'$'}PERSIST_DIR/share/opencode" "${'$'}target_home/.local/share/opencode"
  fi
}

restore_opencode_backup_to_home() {
  local target_home="${'$'}1"
  [ -d "${'$'}OPENCODE_BACKUP_DIR" ] || return 0
  local oc_share="${'$'}target_home/.local/share/opencode"
  local oc_cfg="${'$'}target_home/.config/opencode"
  mkdir -p "${'$'}oc_share" "${'$'}oc_cfg" "${'$'}target_home/.local/state/opencode"

  if [ -d "${'$'}OPENCODE_BACKUP_DIR/config" ]; then
    merge_tree "${'$'}OPENCODE_BACKUP_DIR/config" "${'$'}oc_cfg"
  fi
  for f in opencode.json tui.json cli.json service.json config.json; do
    copy_file_safe "${'$'}OPENCODE_BACKUP_DIR/${'$'}f" "${'$'}oc_cfg/${'$'}f"
  done
  if [ -f "${'$'}OPENCODE_BACKUP_DIR/auth.json" ] && [ -s "${'$'}OPENCODE_BACKUP_DIR/auth.json" ]; then
    copy_file_safe "${'$'}OPENCODE_BACKUP_DIR/auth.json" "${'$'}oc_share/auth.json"
    copy_file_safe "${'$'}OPENCODE_BACKUP_DIR/auth.json" "${'$'}oc_cfg/auth.json"
    chmod 600 "${'$'}oc_share/auth.json" "${'$'}oc_cfg/auth.json" 2>/dev/null || true
  fi
  if [ -f "${'$'}OPENCODE_BACKUP_DIR/opencode.db" ] && [ -s "${'$'}OPENCODE_BACKUP_DIR/opencode.db" ]; then
    if [ "${'$'}FORCE" -eq 1 ] || [ "${'$'}OVERWRITE_OLDER" -eq 1 ] || [ ! -f "${'$'}oc_share/opencode.db" ] || [ ! -s "${'$'}oc_share/opencode.db" ] || [ "${'$'}OPENCODE_BACKUP_DIR/opencode.db" -nt "${'$'}oc_share/opencode.db" ]; then
      rm -f "${'$'}oc_share/opencode.db-wal" "${'$'}oc_share/opencode.db-shm" 2>/dev/null || true
      copy_file_safe "${'$'}OPENCODE_BACKUP_DIR/opencode.db" "${'$'}oc_share/opencode.db"
    fi
  fi
  for sub in storage snapshot project shell; do
    if [ -d "${'$'}OPENCODE_BACKUP_DIR/${'$'}sub" ]; then
      merge_tree "${'$'}OPENCODE_BACKUP_DIR/${'$'}sub" "${'$'}oc_share/${'$'}sub"
    fi
  done
  for extra in sessions.json session_messages.jsonl WORK_HISTORY.md; do
    copy_file_safe "${'$'}OPENCODE_BACKUP_DIR/${'$'}extra" "${'$'}oc_share/${'$'}extra"
  done
  copy_file_safe "${'$'}OPENCODE_BACKUP_DIR/WORK_HISTORY.md" "${'$'}target_home/WORK_HISTORY.md"

  if [ -f "${'$'}OPENCODE_BACKUP_DIR/restore-opencode.sh" ]; then
    if [ "${'$'}FORCE" -eq 1 ] || [ ! -s "${'$'}oc_share/opencode.db" ]; then
      chmod +x "${'$'}OPENCODE_BACKUP_DIR/restore-opencode.sh" 2>/dev/null || true
      HOME="${'$'}target_home" CODESPACE_PERSIST_REPO_ROOT="${'$'}REPO_ROOT" OPENCODE_BACKUP_DIR="${'$'}OPENCODE_BACKUP_DIR" \
        bash "${'$'}OPENCODE_BACKUP_DIR/restore-opencode.sh" </dev/null >/tmp/persist-opencode-restore.log 2>&1 || true
    fi
  fi
}

# Decrypt secrets into staging if CODESPACE_PERSIST_KEY is configured
KEY_FILE="${'$'}HOME/.config/codespace-persist/key"
PASSKEY="${'$'}{CODESPACE_PERSIST_KEY:-}"
if [ -z "${'$'}PASSKEY" ] && [ -r "${'$'}KEY_FILE" ]; then
  PASSKEY="${'$'}(tr -d '\r\n' < "${'$'}KEY_FILE")"
fi
if [ -z "${'$'}PASSKEY" ]; then
  for _kf in /home/*/.config/codespace-persist/key /root/.config/codespace-persist/key; do
    if [ -r "${'$'}_kf" ]; then
      PASSKEY="${'$'}(tr -d '\r\n' < "${'$'}_kf")"
      break
    fi
  done
fi

SECRETS_RESTORED="false"
SECRET_STAGE_HOME=""
if [ -f "${'$'}PERSIST_DIR/secrets.enc" ]; then
  if [ -n "${'$'}PASSKEY" ] && command -v openssl >/dev/null 2>&1; then
    mkdir -p "${'$'}STAGE/secrets"
    export PERSIST_PASSKEY="${'$'}PASSKEY"
    if openssl enc -d -aes-256-cbc -pbkdf2 -iter 100000 -pass env:PERSIST_PASSKEY -in "${'$'}PERSIST_DIR/secrets.enc" -out "${'$'}STAGE/secrets.tar.gz" 2>/dev/null && \
       tar -tzf "${'$'}STAGE/secrets.tar.gz" >/dev/null 2>&1; then
      tar -xzf "${'$'}STAGE/secrets.tar.gz" -C "${'$'}STAGE/secrets"
      if [ -d "${'$'}STAGE/secrets/home" ]; then
        SECRET_STAGE_HOME="${'$'}STAGE/secrets/home"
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

if [ -d "${'$'}PERSIST_DIR/workspace" ]; then
  merge_tree "${'$'}PERSIST_DIR/workspace" "${'$'}REPO_ROOT" 0
fi

TARGET_HOMES=("${'$'}HOME")
if [ "${'$'}(id -u)" -eq 0 ]; then
  for uh in /home/*; do
    if [ -d "${'$'}uh" ] && [ "${'$'}uh" != "${'$'}HOME" ]; then
      TARGET_HOMES+=("${'$'}uh")
    fi
  done
fi

HOOK_MARKER="# >>> codespace-persist >>>"
HOOK_END="# <<< codespace-persist <<<"
HOOK_BLOCK="${'$'}(cat <<EOF
${'$'}HOOK_MARKER
export CODESPACE_PERSIST_REPO_ROOT="${'$'}REPO_ROOT"
if [ -f "${'$'}REPO_ROOT/.devcontainer/shell-hook.sh" ]; then
  . "${'$'}REPO_ROOT/.devcontainer/shell-hook.sh"
fi
${'$'}HOOK_END
EOF
)"

for target_home in "${'$'}{TARGET_HOMES[@]}"; do
  [ -d "${'$'}target_home" ] || continue
  [ -w "${'$'}target_home" ] || continue

  CONTAINER_MARKER="${'$'}target_home/.config/codespace-persist/.container-restored"
  if [ ! -f "${'$'}CONTAINER_MARKER" ]; then
    OVERWRITE_OLDER=1
  else
    OVERWRITE_OLDER=0
  fi

  if [ -n "${'$'}SRC_HOME" ]; then
    if [ -f "${'$'}SRC_HOME/.local/share/opencode/opencode.db" ] && [ -s "${'$'}SRC_HOME/.local/share/opencode/opencode.db" ]; then
      if [ "${'$'}FORCE" -eq 1 ] || [ "${'$'}OVERWRITE_OLDER" -eq 1 ] || [ ! -f "${'$'}target_home/.local/share/opencode/opencode.db" ] || [ "${'$'}SRC_HOME/.local/share/opencode/opencode.db" -nt "${'$'}target_home/.local/share/opencode/opencode.db" ]; then
        rm -f "${'$'}target_home/.local/share/opencode/opencode.db-wal" "${'$'}target_home/.local/share/opencode/opencode.db-shm" 2>/dev/null || true
      fi
    fi
    if [ "${'$'}IS_FRESH_BOOT" -eq 1 ] || [ "${'$'}OVERWRITE_OLDER" -eq 1 ]; then
      for rc_dot in .bashrc .profile .zshrc .bash_profile .gitconfig .tmux.conf; do
        if [ -f "${'$'}SRC_HOME/${'$'}rc_dot" ] && [ -s "${'$'}SRC_HOME/${'$'}rc_dot" ]; then
          if [ "${'$'}OVERWRITE_OLDER" -eq 1 ] || [ ! -f "${'$'}target_home/${'$'}rc_dot" ] || ! grep -Fq "${'$'}HOOK_MARKER" "${'$'}target_home/${'$'}rc_dot" 2>/dev/null; then
            cp -a "${'$'}SRC_HOME/${'$'}rc_dot" "${'$'}target_home/${'$'}rc_dot" 2>/dev/null || true
          fi
        fi
      done
    fi
    merge_tree "${'$'}SRC_HOME" "${'$'}target_home" "${'$'}OVERWRITE_OLDER"
  fi

  migrate_legacy_persist_to_home "${'$'}target_home"

  if [ -n "${'$'}SECRET_STAGE_HOME" ]; then
    merge_tree "${'$'}SECRET_STAGE_HOME" "${'$'}target_home" "${'$'}OVERWRITE_OLDER"
  fi

  restore_opencode_backup_to_home "${'$'}target_home"

  # Ensure restored user CLI binaries & npm global bin symlinks are executable
  for bdir in "${'$'}target_home/.local/bin" "${'$'}target_home/.opencode/bin" "${'$'}target_home/.npm-global/bin" "${'$'}target_home/.cargo/bin" "${'$'}target_home/.bun/bin"; do
    if [ -d "${'$'}bdir" ]; then
      chmod +x "${'$'}bdir"/* 2>/dev/null || true
    fi
  done
  if [ -d "${'$'}target_home/.nvm/versions/node" ]; then
    chmod +x "${'$'}target_home/.nvm/versions/node"/*/bin/* 2>/dev/null || true
  fi

  # Strip legacy .persist/sync hooks and ensure unified shell hook sourcing across .bashrc, .profile, .zshrc
  for rc_file in "${'$'}target_home/.bashrc" "${'$'}target_home/.profile" "${'$'}target_home/.zshrc"; do
    touch "${'$'}rc_file"
    if grep -Eq '\.persist/(sync|auto-backup)\.sh' "${'$'}rc_file" 2>/dev/null; then
      grep -Ev '\.persist/(sync|auto-backup)\.sh' "${'$'}rc_file" > "${'$'}rc_file.tmp" 2>/dev/null && mv -f "${'$'}rc_file.tmp" "${'$'}rc_file" || true
    fi
    if ! grep -Fq "${'$'}HOOK_MARKER" "${'$'}rc_file" 2>/dev/null; then
      printf '\n%s\n' "${'$'}HOOK_BLOCK" >> "${'$'}rc_file"
    fi
  done

  if [ -d "${'$'}target_home/.ssh" ]; then
    chmod go-w "${'$'}target_home" 2>/dev/null || true
    chmod 700 "${'$'}target_home/.ssh" 2>/dev/null || true
    for f in "${'$'}target_home/.ssh"/*; do
      [ -f "${'$'}f" ] || continue
      case "${'$'}(basename "${'$'}f")" in
        *.pub|known_hosts) chmod 644 "${'$'}f" 2>/dev/null || true ;;
        *) chmod 600 "${'$'}f" 2>/dev/null || true ;;
      esac
    done
  fi

  for authfile in \
    "${'$'}target_home/.local/share/opencode/auth.json" \
    "${'$'}target_home/.config/opencode/auth.json" \
    "${'$'}target_home/.codex/auth.json" \
    "${'$'}target_home/.gemini/oauth_creds.json" \
    "${'$'}target_home/.claude/.credentials.json" \
    "${'$'}target_home/.claude.json" \
    "${'$'}target_home/.config/gh/hosts.yml"; do
    [ -f "${'$'}authfile" ] && chmod 600 "${'$'}authfile" 2>/dev/null || true
  done

  mkdir -p "${'$'}target_home/.config/codespace-persist" 2>/dev/null || true
  printf '%s\n' "${'$'}BOOT_SIG" > "${'$'}CONTAINER_MARKER" 2>/dev/null || true

  if [ "${'$'}(id -u)" -eq 0 ] && [ "${'$'}target_home" != "/root" ]; then
    target_user="${'$'}(basename "${'$'}target_home")"
    if id "${'$'}target_user" >/dev/null 2>&1; then
      chown -R "${'$'}target_user:${'$'}target_user" "${'$'}target_home" 2>/dev/null || true
    fi
  fi
done

# Restore /root archive when present (directly if root or via sudo -n)
ROOT_RESTORED="false"
if [ -n "${'$'}SRC_ROOT" ]; then
  if [ "${'$'}(id -u)" -eq 0 ]; then
    merge_tree "${'$'}SRC_ROOT" "/root" 1
    ROOT_RESTORED="true"
  elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
    if sudo -n mkdir -p /root 2>/dev/null && tar -cf - -C "${'$'}SRC_ROOT" . 2>/dev/null | sudo -n tar -xf - -C /root 2>/dev/null; then
      ROOT_RESTORED="true"
    fi
  fi
fi

# Reinstall recorded CLI packages detached if missing after container rebuild
if [ -f "${'$'}PERSIST_DIR/cli-packages.txt" ] && [ -s "${'$'}PERSIST_DIR/cli-packages.txt" ]; then
  export PATH="${'$'}HOME/.opencode/bin:${'$'}HOME/.local/bin:${'$'}HOME/.npm-global/bin:${'$'}HOME/node_modules/.bin:${'$'}HOME/.cargo/bin:${'$'}HOME/.bun/bin:${'$'}PATH:/usr/local/bin:/usr/bin:/bin"
  if [ -d "${'$'}HOME/.nvm/versions/node" ]; then
    for _d in "${'$'}HOME/.nvm/versions/node"/*/bin; do
      [ -d "${'$'}_d" ] && export PATH="${'$'}_d:${'$'}PATH"
    done
  fi
  MISSING_CLIS=""
  while IFS= read -r cli_name || [ -n "${'$'}cli_name" ]; do
    [ -n "${'$'}cli_name" ] || continue
    if ! command -v "${'$'}cli_name" >/dev/null 2>&1; then
      MISSING_CLIS="${'$'}MISSING_CLIS ${'$'}cli_name"
    fi
  done < "${'$'}PERSIST_DIR/cli-packages.txt"
  if [ -n "${'$'}MISSING_CLIS" ]; then
    nohup bash -c '
      export PATH="${'$'}HOME/.opencode/bin:${'$'}HOME/.local/bin:${'$'}HOME/.npm-global/bin:${'$'}HOME/.cargo/bin:${'$'}HOME/.bun/bin:${'$'}PATH:/usr/local/bin:/usr/bin:/bin"
      if [ -d "${'$'}HOME/.nvm/versions/node" ]; then
        for _d in "${'$'}HOME/.nvm/versions/node"/*/bin; do
          [ -d "${'$'}_d" ] && export PATH="${'$'}_d:${'$'}PATH"
        done
      fi
      if command -v npm >/dev/null 2>&1; then
        _NP=$(npm config get prefix 2>/dev/null || echo /usr/local)
        if [ ! -w "${'$'}_NP" ]; then
          mkdir -p "${'$'}HOME/.npm-global/bin" && npm config set prefix "${'$'}HOME/.npm-global" >/dev/null 2>&1 || true
          export PATH="${'$'}HOME/.npm-global/bin:${'$'}PATH"
        fi
      fi
      for c in '"${'$'}MISSING_CLIS"'; do
        case "${'$'}c" in
          opencode) (curl -fsSL https://opencode.ai/install | bash) || npm install -g opencode-ai || true ;;
          codex) npm install -g @openai/codex || true ;;
          claude) npm install -g @anthropic-ai/claude-code || true ;;
          gemini) npm install -g @google/gemini-cli || true ;;
        esac
      done
    ' </dev/null >/tmp/persist-cli-install.log 2>&1 &
  fi
fi

printf '%s' "${'$'}BOOT_SIG" > "${'$'}STAMP_FILE" 2>/dev/null || true
log "Restore complete (persist=${'$'}HAS_PERSIST, root=${'$'}ROOT_RESTORED, opencodeBackup=${'$'}HAS_OPENCODE_BACKUP, secrets=${'$'}SECRETS_RESTORED)"
"""
}
