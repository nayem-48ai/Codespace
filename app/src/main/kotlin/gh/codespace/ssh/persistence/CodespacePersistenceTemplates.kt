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

    const val MARKER_VERSION = "4"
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

    private fun isGeneratedLegacyBuildObj(buildObj: JsonObject?): Boolean {
        if (buildObj == null) return false
        val dockerfile = (buildObj["dockerfile"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val context = (buildObj["context"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return dockerfile == "Dockerfile" &&
            (context.isEmpty() || context == ".") &&
            !buildObj.containsKey("args") &&
            !buildObj.containsKey("target")
    }

    internal fun mergeDevcontainerJson(existingJson: String?): String {
        val hookCmd = "bash .devcontainer/post-start.sh"
        if (!existingJson.isNullOrBlank()) {
            val stripped = stripJsonLineComments(existingJson)
            val parsed = runCatching { Json.parseToJsonElement(stripped).jsonObject }.getOrNull()
            if (parsed != null) {
                val mutable = parsed.toMutableMap()
                val existingName = (mutable["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val existingBuild = runCatching { mutable["build"]?.jsonObject }.getOrNull()
                if (existingName == "Codespace Persist" && isGeneratedLegacyBuildObj(existingBuild)) {
                    mutable.remove("build")
                    mutable["image"] = JsonPrimitive(FAST_PREBUILT_IMAGE)
                } else if (!mutable.containsKey("image") &&
                    !mutable.containsKey("build") &&
                    !mutable.containsKey("dockerFile")
                ) {
                    mutable["image"] = JsonPrimitive(FAST_PREBUILT_IMAGE)
                }

                val existingStart = cleanLegacyHookChain(
                    (mutable["postStartCommand"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                )
                mutable["postStartCommand"] = JsonPrimitive(
                    when {
                        existingStart.isEmpty() -> hookCmd
                        existingStart.contains(".devcontainer/post-start.sh") -> existingStart
                        else -> "$existingStart && $hookCmd"
                    }
                )

                val existingCreate = cleanLegacyHookChain(
                    (mutable["postCreateCommand"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                )
                val cleanedCreate = if (
                    existingCreate.isEmpty() ||
                    (existingCreate.contains("openssh-server") && existingCreate.contains(".devcontainer/post-start.sh"))
                ) {
                    hookCmd
                } else {
                    existingCreate
                }
                mutable["postCreateCommand"] = JsonPrimitive(cleanedCreate)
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

    private fun cleanLegacyHookChain(command: String): String {
        if (command.isBlank()) return ""
        val parts = command.split("&&")
            .map { it.trim() }
            .filter { part ->
                part.isNotBlank() &&
                    !part.contains(".persist/sync.sh") &&
                    !part.contains(".persist/auto-backup.sh") &&
                    !part.contains("opencode.ai/install")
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
        appendLine("PERSIST_INTERVAL_SEC=180")
        appendLine("PERSIST_MAX_LOG_FILES=5")
    }

    private fun buildPersistReadme(isPrivateRepo: Boolean): String = buildString {
        appendLine("# Codespace Persistent State (`.persist/`)")
        appendLine()
        appendLine("- **Repository Visibility:** ${if (isPrivateRepo) "Private" else "Public (AES-256 secret protection enforced)"}")
        appendLine("- **Unified System:** Powered exclusively by `.devcontainer/post-start.sh`, `restore.sh`, `backup.sh`, `shell-hook.sh`, and `auto-backup-loop.sh` (sync interval: 180s + immediate boot/exit/manual sync).")
        appendLine("- **`.persist/home/` & `core.tar.gz`:** Full `rsync`/`tar` snapshot of `\$HOME` (all user files, CLI binaries & runtimes in `~/.local/bin`, `~/.opencode`, `~/.npm-global`, `~/.nvm`, `~/.cargo/bin`, `~/.bun`, plus OpenCode `opencode.db` via `sqlite3 .backup`, Codex, Gemini, Claude, and `gh` configs), excluding only transient caches/sockets/temp files.")
        appendLine("- **`secrets.enc`:** AES-256-PBKDF2 encrypted auth tokens and private SSH keys (`CODESPACE_PERSIST_KEY`).")
        appendLine("- **`manifest.json`:** Integrity SHA-256 checksums and sync metadata.")
    }

    private const val PERSIST_GITIGNORE = """# Never commit staging, locks, or unencrypted secret temp files
.tmp/
.lock
.last-tree-digest
*.tmp
*.part
raw-secrets/
sync.log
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

# 1. Environment-provided public key(s) if configured in Secrets (instant, offline)
if [ -n "${'$'}{CODESPACE_SSH_PUBLIC_KEY:-}" ]; then
  while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
    collect_key_line "${'$'}keyline"
  done <<< "${'$'}CODESPACE_SSH_PUBLIC_KEY"
fi

# 2. Keys stored in .persist/home/.ssh (instant, offline)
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

# 3. Dynamically detect active Codespace user homes and enforce StrictModes permissions immediately
CANDIDATE_HOMES=()
add_home_candidate() {
  local h="${'$'}1"
  [ -n "${'$'}h" ] && [ -d "${'$'}h" ] || return 0
  for existing in "${'$'}{CANDIDATE_HOMES[@]:-}"; do
    [ "${'$'}existing" = "${'$'}h" ] && return 0
  done
  CANDIDATE_HOMES+=("${'$'}h")
}

add_home_candidate "${'$'}{HOME:-}"
for env_u in "${'$'}{USER:-}" "${'$'}{SUDO_USER:-}" "${'$'}{GITHUB_USER:-}" codespace vscode node; do
  [ -n "${'$'}env_u" ] || continue
  add_home_candidate "/home/${'$'}env_u"
done
for hd in /home/*; do
  [ -d "${'$'}hd" ] && add_home_candidate "${'$'}hd"
done
add_home_candidate "/root"

apply_keys_to_candidate_homes() {
  local keys_blob="${'$'}1"
  for target_home in "${'$'}{CANDIDATE_HOMES[@]}"; do
    [ -d "${'$'}target_home" ] || continue
    [ -w "${'$'}target_home" ] || continue
    chmod go-w "${'$'}target_home" 2>/dev/null || true
    mkdir -p "${'$'}target_home/.ssh" 2>/dev/null || continue
    chmod 700 "${'$'}target_home/.ssh" 2>/dev/null || true
    AUTH_FILE="${'$'}target_home/.ssh/authorized_keys"
    touch "${'$'}AUTH_FILE" 2>/dev/null || continue
    while IFS= read -r keyline; do
      [ -n "${'$'}keyline" ] && append_key_to_file "${'$'}keyline" "${'$'}AUTH_FILE"
    done <<< "${'$'}keys_blob"
    chmod 600 "${'$'}AUTH_FILE" 2>/dev/null || true
    if [ "${'$'}(id -u)" -eq 0 ] && [ "${'$'}target_home" != "/root" ]; then
      tu="${'$'}(basename "${'$'}target_home")"
      id "${'$'}tu" >/dev/null 2>&1 && chown -R "${'$'}tu:${'$'}tu" "${'$'}target_home/.ssh" 2>/dev/null || true
    fi
  done
}

apply_keys_to_candidate_homes "${'$'}COLLECTED_KEYS"

# 4. Ensure seamless passwordless sudo/doas and safe /root traversal (keeping /root/.ssh 0700 StrictModes intact)
configure_root_helper() {
  local detected_users=("codespace" "vscode" "node" "${'$'}(id -un 2>/dev/null || true)" "${'$'}{SUDO_USER:-}" "${'$'}{USER:-}")
  if [ -d /etc/sudoers.d ]; then
    for u in "${'$'}{detected_users[@]}"; do
      [ -n "${'$'}u" ] && [ "${'$'}u" != "root" ] && id "${'$'}u" >/dev/null 2>&1 || continue
      SUDO_DROPIN="/etc/sudoers.d/99-codespace-nopasswd"
      if [ ! -f "${'$'}SUDO_DROPIN" ] || ! grep -Fq "${'$'}u ALL=(ALL) NOPASSWD:ALL" "${'$'}SUDO_DROPIN" 2>/dev/null; then
        printf '%s ALL=(ALL) NOPASSWD:ALL\n' "${'$'}u" >> "${'$'}SUDO_DROPIN" 2>/dev/null || true
        chmod 440 "${'$'}SUDO_DROPIN" 2>/dev/null || true
      fi
    done
  fi
  if [ -d /etc/doas.d ] || [ -f /etc/doas.conf ]; then
    for u in "${'$'}{detected_users[@]}"; do
      [ -n "${'$'}u" ] && [ "${'$'}u" != "root" ] && id "${'$'}u" >/dev/null 2>&1 || continue
      if [ -d /etc/doas.d ]; then
        grep -Fq "permit nopass ${'$'}u" /etc/doas.d/*.conf 2>/dev/null || printf 'permit nopass %s\n' "${'$'}u" >> /etc/doas.d/codespace.conf 2>/dev/null || true
      elif [ -w /etc/doas.conf ]; then
        grep -Fq "permit nopass ${'$'}u" /etc/doas.conf 2>/dev/null || printf 'permit nopass %s\n' "${'$'}u" >> /etc/doas.conf 2>/dev/null || true
      fi
    done
  fi
  if [ -d /root ]; then
    chmod 755 /root 2>/dev/null || true
    if [ -d /root/.ssh ]; then
      chmod 700 /root/.ssh 2>/dev/null || true
      [ -f /root/.ssh/authorized_keys ] && chmod 600 /root/.ssh/authorized_keys 2>/dev/null || true
    fi
  fi
}

if [ "${'$'}(id -u)" -eq 0 ]; then
  configure_root_helper
elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
  sudo -n chmod 755 /root 2>/dev/null || true
  sudo -n chmod 700 /root/.ssh 2>/dev/null || true
elif command -v doas >/dev/null 2>&1 && doas true >/dev/null 2>&1; then
  doas chmod 755 /root 2>/dev/null || true
  doas chmod 700 /root/.ssh 2>/dev/null || true
fi

# 5. Start SSH daemon immediately (<50ms) before any network calls so port 22 is ready right away
SSHD_CFG_CHANGED=0
if [ -f /etc/ssh/sshd_config ]; then
  if ! grep -q '^PubkeyAuthentication' /etc/ssh/sshd_config 2>/dev/null || ! grep -q '^AuthorizedKeysFile' /etc/ssh/sshd_config 2>/dev/null; then
    SSHD_CFG_CHANGED=1
  fi
  if [ -w /etc/ssh/sshd_config ]; then
    grep -q '^PubkeyAuthentication' /etc/ssh/sshd_config || echo 'PubkeyAuthentication yes' >> /etc/ssh/sshd_config
    grep -q '^AuthorizedKeysFile' /etc/ssh/sshd_config || echo 'AuthorizedKeysFile .ssh/authorized_keys .ssh/authorized_keys2' >> /etc/ssh/sshd_config
  elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then
    sudo -n sh -c "grep -q '^PubkeyAuthentication' /etc/ssh/sshd_config || echo 'PubkeyAuthentication yes' >> /etc/ssh/sshd_config; grep -q '^AuthorizedKeysFile' /etc/ssh/sshd_config || echo 'AuthorizedKeysFile .ssh/authorized_keys .ssh/authorized_keys2' >> /etc/ssh/sshd_config" 2>/dev/null || true
  fi
fi

if command -v sshd >/dev/null 2>&1 || [ -x /usr/sbin/sshd ]; then
  if ! pgrep -x sshd >/dev/null 2>&1; then
    mkdir -p /var/run/sshd 2>/dev/null || sudo -n mkdir -p /var/run/sshd 2>/dev/null || true
    ls /etc/ssh/ssh_host_*_key >/dev/null 2>&1 || ssh-keygen -A 2>/dev/null || sudo -n ssh-keygen -A 2>/dev/null || true
    /usr/sbin/sshd 2>/dev/null || sudo -n /usr/sbin/sshd 2>/dev/null || service ssh start 2>/dev/null || sudo -n service ssh start 2>/dev/null || true
  elif [ "${'$'}SSHD_CFG_CHANGED" -eq 1 ]; then
    pkill -HUP sshd 2>/dev/null || sudo -n pkill -HUP sshd 2>/dev/null || true
  fi
fi

# 6. Fetch GitHub registered SSH public keys asynchronously so slow/offline networks never delay sshd
if command -v curl >/dev/null 2>&1; then
  (
    GH_EXTRA_KEYS=""
    for gh_login in "${'$'}{GITHUB_USER:-}" "${'$'}{GITHUB_REPOSITORY_OWNER:-}"; do
      [ -n "${'$'}gh_login" ] || continue
      while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
        case "${'$'}keyline" in
          ssh-ed25519*|ssh-rsa*|ecdsa-sha2-*)
            GH_EXTRA_KEYS="${'$'}GH_EXTRA_KEYS${'$'}keyline"$'\n'
            ;;
        esac
      done < <(curl -fsSL --max-time 3 "https://github.com/${'$'}gh_login.keys" 2>/dev/null || true)
    done
    if [ -n "${'$'}{GITHUB_TOKEN:-}" ] && command -v python3 >/dev/null 2>&1; then
      GH_KEYS_JSON="$(curl -fsSL --max-time 3 -H "Authorization: Bearer ${'$'}GITHUB_TOKEN" -H "Accept: application/vnd.github+json" https://api.github.com/user/keys 2>/dev/null || true)"
      if [ -n "${'$'}GH_KEYS_JSON" ]; then
        while IFS= read -r keyline || [ -n "${'$'}keyline" ]; do
          case "${'$'}keyline" in
            ssh-ed25519*|ssh-rsa*|ecdsa-sha2-*)
              GH_EXTRA_KEYS="${'$'}GH_EXTRA_KEYS${'$'}keyline"$'\n'
              ;;
          esac
        done < <(printf '%s' "${'$'}GH_KEYS_JSON" | python3 -c "import sys,json; data=json.load(sys.stdin); print('\n'.join(k.get('key','') for k in data if isinstance(k,dict)))" 2>/dev/null || true)
      fi
    fi
    if [ -n "${'$'}GH_EXTRA_KEYS" ]; then
      for target_home in "${'$'}{CANDIDATE_HOMES[@]}"; do
        [ -d "${'$'}target_home" ] && [ -w "${'$'}target_home" ] || continue
        AUTH_FILE="${'$'}target_home/.ssh/authorized_keys"
        [ -f "${'$'}AUTH_FILE" ] || continue
        while IFS= read -r keyline; do
          [ -n "${'$'}keyline" ] && { grep -Fqx "${'$'}keyline" "${'$'}AUTH_FILE" 2>/dev/null || printf '%s\n' "${'$'}keyline" >> "${'$'}AUTH_FILE"; }
        done <<< "${'$'}GH_EXTRA_KEYS"
        chmod 600 "${'$'}AUTH_FILE" 2>/dev/null || true
      done
    fi
  ) </dev/null >/dev/null 2>&1 &
fi
"""

    private const val POST_START_SH = """#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${'$'}{BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${'$'}SCRIPT_DIR/.." && pwd)"

chmod +x "${'$'}SCRIPT_DIR"/*.sh 2>/dev/null || true

# 0. Retire legacy conflicting .persist scripts/daemons so ONLY .devcontainer/ persistence runs
if command -v pkill >/dev/null 2>&1; then
  pkill -f "\.persist/auto-backup\.sh" 2>/dev/null || true
  pkill -f "\.persist/sync\.sh" 2>/dev/null || true
fi
rm -f "${'$'}REPO_ROOT/.persist/sync.sh" "${'$'}REPO_ROOT/.persist/auto-backup.sh" "${'$'}REPO_ROOT/.persist/sync.log" 2>/dev/null || true

# 1. Start SSH daemon & authorized_keys immediately (<100ms, never blocks container readiness)
bash "${'$'}SCRIPT_DIR/setup-ssh.sh" >/dev/null 2>&1 || true

# 1b. Configure non-interactive git credential helper using GITHUB_TOKEN so background backups never prompt
export GIT_TERMINAL_PROMPT=0
if command -v git >/dev/null 2>&1; then
  git config --global credential.helper '!f() { [ -n "${'$'}{GITHUB_TOKEN:-}" ] && { echo "username=x-access-token"; echo "password=${'$'}{GITHUB_TOKEN}"; }; }; f' 2>/dev/null || true
fi

# 2. Wire interactive shell startup & exit hooks (.bashrc, .profile, .zshrc) for active user homes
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
    # Strip any legacy .persist/sync.sh or .persist/auto-backup.sh lines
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

wire_rc_for_home "${'$'}HOME"
if [ "${'$'}(id -u)" -eq 0 ]; then
  for uh in /home/*; do
    [ -d "${'$'}uh" ] && [ "${'$'}uh" != "${'$'}HOME" ] && wire_rc_for_home "${'$'}uh"
  done
fi

# 3. Install any missing base tools only on minimal custom images, then restore & capture initial boot snapshot (detached)
nohup bash -c '
  if ! command -v sqlite3 >/dev/null 2>&1 || ! command -v rsync >/dev/null 2>&1 || (! command -v sshd >/dev/null 2>&1 && [ ! -x /usr/sbin/sshd ]); then
    if command -v apt-get >/dev/null 2>&1; then
      _APT_CMD="DEBIAN_FRONTEND=noninteractive apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends openssh-server sqlite3 rsync"
      if [ "$(id -u)" -eq 0 ]; then sh -c "${'$'}_APT_CMD"; elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then sudo -n sh -c "${'$'}_APT_CMD"; fi
    elif command -v apk >/dev/null 2>&1; then
      if [ "$(id -u)" -eq 0 ]; then apk add --no-cache openssh sqlite rsync; elif command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1; then sudo -n apk add --no-cache openssh sqlite rsync; fi
    fi
    bash "${'$'}1/setup-ssh.sh" >/dev/null 2>&1 || true
  fi
  bash "${'$'}1/restore.sh" --startup
  bash "${'$'}1/backup.sh" --quiet --reason=boot
' _ "${'$'}SCRIPT_DIR" </dev/null >/tmp/persist-boot.log 2>&1 &

# 4. Ensure single periodic background auto-backup daemon is running (every 180s)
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

# Auto-trigger idempotent startup restore if this container boot has not yet restored for this user
if [ -n "${'$'}{CODESPACE_PERSIST_REPO_ROOT:-}" ] && [ -f "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" ]; then
  _CS_BOOT_SIG="$(hostname 2>/dev/null || echo 'cs'):$(stat -c '%Y' /proc/1 2>/dev/null || echo '0')"
  _CS_STAMP="/tmp/codespace-persist-restored.${'$'}(id -u)"
  if [ ! -f "${'$'}_CS_STAMP" ] || [ "$(cat "${'$'}_CS_STAMP" 2>/dev/null || true)" != "${'$'}_CS_BOOT_SIG" ]; then
    nohup bash "${'$'}CODESPACE_PERSIST_REPO_ROOT/.devcontainer/restore.sh" --startup </dev/null >/tmp/persist-boot.log 2>&1 &
  fi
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
      if [ -f "${'$'}{CODESPACE_PERSIST_REPO_ROOT:-}/.devcontainer/backup.sh" ]; then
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

# Resolve active Codespace user's real HOME dynamically (never hardcode user names)
if [ -z "${'$'}{HOME:-}" ] || [ "${'$'}HOME" = "/" ]; then
  HOME="$(getent passwd "${'$'}(id -un 2>/dev/null || echo codespace)" 2>/dev/null | cut -d: -f6 || echo /home/codespace)"
  export HOME
fi
# If invoked as root in devcontainer, target primary non-root devcontainer user home when present
if [ "${'$'}(id -u)" -eq 0 ]; then
  _FOUND_HOME=""
  for _u in "${'$'}{SUDO_USER:-}" "${'$'}{GITHUB_USER:-}" codespace vscode node; do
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

copy_nonempty_file() {
  local rel="${'$'}1"
  local dst_base="${'$'}2"
  local src="${'$'}HOME/${'$'}rel"
  if [ ! -f "${'$'}src" ] || [ ! -s "${'$'}src" ]; then return 0; fi
  mkdir -p "${'$'}dst_base/${'$'}(dirname "${'$'}rel")"
  cp -a "${'$'}src" "${'$'}dst_base/${'$'}rel" 2>/dev/null || true
}

# Build dynamic exclusion list for transient caches/sockets/temp files & huge logs (>5M)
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
    # Keep private SSH keys out of unencrypted snapshot (they are stored encrypted in secrets.enc)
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

# 1. Full ${'$'}HOME backup (preserves user files/folders, ~/.local/bin, ~/.opencode, ~/.npm-global, ~/.nvm, ~/.cargo/bin, ~/.bun, AI configs/sessions)
if [ -d "${'$'}HOME" ]; then
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --delete --max-size=95m --exclude-from="${'$'}EXCLUDES_FILE" "${'$'}HOME/" "${'$'}STAGE_HOME/" 2>/dev/null || true
  else
    tar --exclude-from="${'$'}EXCLUDES_FILE" -cf - -C "${'$'}HOME" . 2>/dev/null | tar -xf - -C "${'$'}STAGE_HOME" 2>/dev/null || true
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

# Also keep SSH public/authorized keys explicitly synchronized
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

# 3b. Diff-aware tree digest so periodic ticks do NOT produce redundant commits when nothing changed
DIGEST_FILE="${'$'}PERSIST_DIR/.last-tree-digest"
compute_stage_digest() {
  if command -v python3 >/dev/null 2>&1; then
    python3 - "${'$'}STAGE_HOME" "${'$'}PERSIST_DIR/cli-packages.txt" "${'$'}{PASSKEY:+1}" <<'PYEOF'
import hashlib, os, sys
root, cli_path, has_key = sys.argv[1], sys.argv[2], sys.argv[3]
h = hashlib.sha256()
for dirpath, dirnames, filenames in os.walk(root):
    dirnames.sort()
    rel_dir = os.path.relpath(dirpath, root)
    for name in sorted(filenames):
        p = os.path.join(dirpath, name)
        rel = name if rel_dir == '.' else os.path.join(rel_dir, name)
        try:
            st = os.lstat(p)
            link = os.readlink(p) if os.path.islink(p) else ''
            h.update(f'{rel}|{st.st_mode}|{st.st_size}|{st.st_mtime_ns}|{link}\n'.encode('utf-8', 'surrogateescape'))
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
      cat "${'$'}PERSIST_DIR/cli-packages.txt" 2>/dev/null || true
      printf 'sec=%s\n' "${'$'}{PASSKEY:+1}"
    } | sha256sum | awk '{print ${'$'}1}'
  fi
}

CUR_DIGEST="$(compute_stage_digest 2>/dev/null || echo '')"
PREV_DIGEST="$(cat "${'$'}DIGEST_FILE" 2>/dev/null || echo '')"
NEEDS_SNAPSHOT=1
if [ "${'$'}REASON" != "manual" ] && [ -n "${'$'}CUR_DIGEST" ] && [ "${'$'}CUR_DIGEST" = "${'$'}PREV_DIGEST" ] && \
   [ -s "${'$'}PERSIST_DIR/core.tar.gz" ] && [ -s "${'$'}PERSIST_DIR/manifest.json" ] && \
   { [ -z "${'$'}PASSKEY" ] || [ -s "${'$'}PERSIST_DIR/secrets.enc" ]; }; then
  NEEDS_SNAPSHOT=0
fi

SECRETS_INCLUDED="false"
if [ "${'$'}NEEDS_SNAPSHOT" -eq 1 ]; then
  # 4. Atomically promote staged full-${'$'}HOME snapshot into .persist/home/ via rsync
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --delete "${'$'}STAGE_HOME/" "${'$'}PERSIST_HOME/"
  else
    rm -rf "${'$'}PERSIST_HOME"
    mv "${'$'}STAGE_HOME" "${'$'}PERSIST_HOME"
  fi

  # 5. Package verified core.tar.gz archive atomically as well (deterministic gzip header)
  CORE_TMP="${'$'}PERSIST_DIR/core.tar.gz.tmp"
  GZIP=-n tar -czf "${'$'}CORE_TMP" -C "${'$'}PERSIST_DIR" home
  tar -tzf "${'$'}CORE_TMP" >/dev/null
  mv -f "${'$'}CORE_TMP" "${'$'}PERSIST_DIR/core.tar.gz"
  CORE_SHA="${'$'}(sha256sum "${'$'}PERSIST_DIR/core.tar.gz" | awk '{print ${'$'}1}')"

  # 6. Sensitive auth/SSH tier: stored AES-256 encrypted when PASSKEY is available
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

  # 7. Write atomic manifest.json
  MANIFEST_TMP="${'$'}PERSIST_DIR/manifest.json.tmp"
  cat > "${'$'}MANIFEST_TMP" <<EOF
{
  "version": 4,
  "updatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "reason": "${'$'}REASON",
  "host": "$(hostname 2>/dev/null || echo codespace)",
  "user": "$(id -un 2>/dev/null || echo codespace)",
  "repoPrivate": ${'$'}REPO_PRIVATE,
  "coreSha256": "${'$'}CORE_SHA",
  "secretsEncrypted": ${'$'}SECRETS_INCLUDED,
  "secretsSha256": "${'$'}SECRETS_SHA"
}
EOF
  mv -f "${'$'}MANIFEST_TMP" "${'$'}PERSIST_DIR/manifest.json"
  [ -n "${'$'}CUR_DIGEST" ] && printf '%s' "${'$'}CUR_DIGEST" > "${'$'}DIGEST_FILE" 2>/dev/null || true
else
  [ -s "${'$'}PERSIST_DIR/secrets.enc" ] && SECRETS_INCLUDED="true"
fi

# 8. Commit & push safely to remote (pathspec-scoped to .persist/, handles detached HEAD & preserves existing credential helpers)
cd "${'$'}REPO_ROOT"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  export GIT_TERMINAL_PROMPT=0
  export GCM_INTERACTIVE=never
  GIT_AUTH_TOKEN="${'$'}{GITHUB_TOKEN:-}"
  if [ -z "${'$'}GIT_AUTH_TOKEN" ] && command -v gh >/dev/null 2>&1; then
    GIT_AUTH_TOKEN="$(gh auth token 2>/dev/null || true)"
  fi
  DID_COMMIT=0
  if [ "${'$'}NEEDS_SNAPSHOT" -eq 1 ]; then
    git rm -f --ignore-unmatch .persist/sync.sh .persist/auto-backup.sh .persist/sync.log >/dev/null 2>&1 || true
    git add -f .persist/home .persist/core.tar.gz .persist/manifest.json .persist/.gitignore .persist/README.md 2>/dev/null || true
    for opt_persist in .persist/secrets.enc .persist/cli-packages.txt .persist/workspace; do
      [ -e "${'$'}opt_persist" ] && git add -f "${'$'}opt_persist" 2>/dev/null || true
    done
    if ! git diff --cached --quiet -- .persist; then
      if git -c user.name="Codespace Persist" -c user.email="persist@codespace.local" commit -m "chore(persist): sync snapshot (${'$'}REASON)" --no-verify -- .persist </dev/null >/dev/null 2>&1; then
        DID_COMMIT=1
      fi
    fi
  fi

  if git remote get-url origin >/dev/null 2>&1; then
    run_git_net() {
      local _cred_args=()
      if [ -n "${'$'}GIT_AUTH_TOKEN" ]; then
        export _PERSIST_GIT_TOKEN="${'$'}GIT_AUTH_TOKEN"
        _cred_args=(-c credential.helper='!f() { echo "username=x-access-token"; echo "password=${'$'}_PERSIST_GIT_TOKEN"; }; f')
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
    NEEDS_PUSH="${'$'}DID_COMMIT"
    if [ "${'$'}NEEDS_PUSH" -eq 0 ] && git show-ref --verify --quiet "refs/remotes/origin/${'$'}TARGET_BRANCH"; then
      AHEAD_COUNT="$(git rev-list --count "refs/remotes/origin/${'$'}TARGET_BRANCH..HEAD" 2>/dev/null || echo 0)"
      [ "${'$'}{AHEAD_COUNT:-0}" -gt 0 ] && NEEDS_PUSH=1
    fi
    if [ "${'$'}NEEDS_PUSH" -eq 1 ]; then
      if [ "${'$'}CUR_BRANCH" = "HEAD" ] || [ -z "${'$'}CUR_BRANCH" ]; then
        git branch -f "${'$'}TARGET_BRANCH" HEAD 2>/dev/null || true
        run_git_net fetch origin "${'$'}TARGET_BRANCH" || true
        if git show-ref --verify --quiet "refs/remotes/origin/${'$'}TARGET_BRANCH"; then
          if ! git merge-base --is-ancestor "refs/remotes/origin/${'$'}TARGET_BRANCH" HEAD 2>/dev/null; then
            run_git_net rebase --autostash -X theirs "origin/${'$'}TARGET_BRANCH" || git rebase --abort 2>/dev/null || true
          fi
        fi
        if ! run_git_net push origin "HEAD:${'$'}TARGET_BRANCH"; then
          run_git_net pull --rebase --autostash -X theirs origin "${'$'}TARGET_BRANCH" || git rebase --abort 2>/dev/null || true
          run_git_net push origin "HEAD:${'$'}TARGET_BRANCH" || log "Offline or push deferred (detached HEAD); local .persist snapshot safely preserved."
        fi
      else
        if ! run_git_net push origin HEAD; then
          run_git_net pull --rebase --autostash -X theirs origin "${'$'}TARGET_BRANCH" || git rebase --abort 2>/dev/null || true
          run_git_net push origin HEAD || log "Offline or push deferred; local .persist snapshot safely preserved."
        fi
      fi
    fi
  fi
fi

log "Backup complete (reason=${'$'}REASON, updated=${'$'}NEEDS_SNAPSHOT, secrets=${'$'}SECRETS_INCLUDED)"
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
  HOME="$(getent passwd "${'$'}(id -un 2>/dev/null || echo codespace)" 2>/dev/null | cut -d: -f6 || echo /home/codespace)"
  export HOME
fi

# Retire any conflicting legacy .persist scripts
rm -f "${'$'}PERSIST_DIR/sync.sh" "${'$'}PERSIST_DIR/auto-backup.sh" "${'$'}PERSIST_DIR/sync.log" 2>/dev/null || true

# 0. Immediately restore SSH authorized_keys, sudo/doas /root access, & start sshd
bash "${'$'}SCRIPT_DIR/setup-ssh.sh" >/dev/null 2>&1 || true

HAS_PERSIST=0
if [ -d "${'$'}PERSIST_HOME" ] || [ -f "${'$'}PERSIST_DIR/core.tar.gz" ] || [ -f "${'$'}PERSIST_DIR/secrets.enc" ] || \
   [ -d "${'$'}PERSIST_DIR/workspace" ] || [ -d "${'$'}PERSIST_DIR/config/opencode" ] || [ -d "${'$'}PERSIST_DIR/opencode" ]; then
  HAS_PERSIST=1
fi
HAS_OPENCODE_BACKUP=0
if [ -d "${'$'}OPENCODE_BACKUP_DIR" ]; then
  HAS_OPENCODE_BACKUP=1
fi

if [ "${'$'}HAS_PERSIST" -eq 0 ] && [ "${'$'}HAS_OPENCODE_BACKUP" -eq 0 ]; then
  log "No backup found yet in ${'$'}PERSIST_DIR or ${'$'}OPENCODE_BACKUP_DIR (skipping)."
  exit 0
fi

# Per-container-boot stamp in ephemeral /tmp so container reboots/restarts always re-run restore cleanly
BOOT_SIG="$(hostname 2>/dev/null || echo 'cs'):$(stat -c '%Y' /proc/1 2>/dev/null || echo '0')"
STAMP_FILE="/tmp/codespace-persist-restored.${'$'}(id -u)"

LOCK_FILE="/tmp/persist-backup.lock"
exec 9>"${'$'}LOCK_FILE"
if ! flock -w 8 9; then
  log "Another backup/restore sync is active; skipping restore."
  exit 0
fi

# Check stamp AFTER acquiring lock so concurrent callers wait for active boot restore to complete
if [ "${'$'}STARTUP" -eq 1 ] && [ "${'$'}FORCE" -eq 0 ] && [ -f "${'$'}STAMP_FILE" ]; then
  if [ "$(cat "${'$'}STAMP_FILE" 2>/dev/null || true)" = "${'$'}BOOT_SIG" ]; then
    exit 0
  fi
fi

STAGE="$(mktemp -d /tmp/codespace-persist-restore.XXXXXX)"
cleanup() {
  rm -rf "${'$'}STAGE" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

# Keep one safety copy of container default shell configs per boot
IS_FRESH_BOOT=0
if [ ! -d "/tmp/persist-pre-restore.bak" ]; then
  IS_FRESH_BOOT=1
  mkdir -p /tmp/persist-pre-restore.bak
  cp -a "${'$'}HOME/.bashrc" "${'$'}HOME/.profile" "${'$'}HOME/.zshrc" /tmp/persist-pre-restore.bak/ 2>/dev/null || true
fi

SRC_HOME=""
# Prefer verified core.tar.gz first because tar preserves exact symlinks, +x bits, and mtimes across months of git clones; fall back to .persist/home
if [ -f "${'$'}PERSIST_DIR/core.tar.gz" ] && [ -s "${'$'}PERSIST_DIR/core.tar.gz" ]; then
  CORE_VALID=1
  if ! tar -tzf "${'$'}PERSIST_DIR/core.tar.gz" >/dev/null 2>&1; then
    CORE_VALID=0
  elif [ -f "${'$'}PERSIST_DIR/manifest.json" ] && command -v python3 >/dev/null 2>&1; then
    EXPECTED_SHA="$(python3 -c "import json; print(json.load(open('${'$'}PERSIST_DIR/manifest.json')).get('coreSha256',''))" 2>/dev/null || true)"
    ACTUAL_SHA="$(sha256sum "${'$'}PERSIST_DIR/core.tar.gz" | awk '{print ${'$'}1}')"
    if [ -n "${'$'}EXPECTED_SHA" ] && [ "${'$'}EXPECTED_SHA" != "${'$'}ACTUAL_SHA" ]; then
      log "Warning: core.tar.gz SHA-256 mismatch; falling back to .persist/home."
      CORE_VALID=0
    fi
  fi
  if [ "${'$'}CORE_VALID" -eq 1 ]; then
    mkdir -p "${'$'}STAGE/core"
    tar -xzf "${'$'}PERSIST_DIR/core.tar.gz" -C "${'$'}STAGE/core" 2>/dev/null || true
    [ -d "${'$'}STAGE/core/home" ] && SRC_HOME="${'$'}STAGE/core/home"
  fi
fi
if [ -z "${'$'}SRC_HOME" ] && [ -d "${'$'}PERSIST_HOME" ] && [ -n "${'$'}(ls -A "${'$'}PERSIST_HOME" 2>/dev/null)" ]; then
  SRC_HOME="${'$'}PERSIST_HOME"
fi

OVERWRITE_OLDER=0

merge_tree() {
  local src="${'$'}1"
  local dst="${'$'}2"
  local force_override="${'$'}{3:-${'$'}OVERWRITE_OLDER}"
  [ -d "${'$'}src" ] || return 0
  mkdir -p "${'$'}dst"
  if command -v rsync >/dev/null 2>&1; then
    # On fresh/rebuilt containers (OVERWRITE_OLDER=1) or --force, restore unconditionally regardless of base-image mtimes; on same-container restarts preserve newer local changes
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
  # Migrate legacy .persist/config/opencode or .persist/opencode when core.tar.gz has not replaced them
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

# Decrypt secrets once into staging if CODESPACE_PERSIST_KEY is configured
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

# Restore any persisted workspace overlay files cleanly
if [ -d "${'$'}PERSIST_DIR/workspace" ]; then
  merge_tree "${'$'}PERSIST_DIR/workspace" "${'$'}REPO_ROOT" 0
fi

# Dynamically collect target user homes: current HOME + active non-root devcontainer user homes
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

  # Per-container initialization marker (never committed/backed up): absent on fresh/rebuilt containers even months later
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
    # On fresh container boot/init, restore backed-up shell dotfiles even if base-image dotfiles have newer mtimes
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

  # Ensure restored user CLI binaries are executable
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

bash "${'$'}SCRIPT_DIR/setup-ssh.sh" >/dev/null 2>&1 || true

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
log "Restore complete (persist=${'$'}HAS_PERSIST, opencodeBackup=${'$'}HAS_OPENCODE_BACKUP, secrets=${'$'}SECRETS_RESTORED)"
"""
}
