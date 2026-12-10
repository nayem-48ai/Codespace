package gh.codespace.ssh.persistence

object TerminalCommandHelper {

    fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\"'\"'") + "'"

    const val PATH_EXPANSION: String =
        "export PATH=\"\$HOME/.opencode/bin:\$HOME/.local/bin:\$HOME/.npm-global/bin:\$HOME/node_modules/.bin:\$HOME/.cargo/bin:\$HOME/.bun/bin:\$PATH:/usr/local/bin:/usr/bin:/bin\"; " +
            "for _d in \"\$HOME/.nvm/versions/node\"/*/bin; do [ -d \"\$_d\" ] && PATH=\"\$_d:\$PATH\"; done; export PATH"

    private val PRIVILEGED_PREFIX_SNIPPET: String =
        "_SUDO=''; " +
            "if [ \"\$(id -u 2>/dev/null || echo 1)\" -eq 0 ]; then _SUDO=''; " +
            "elif sudo -n true 2>/dev/null; then _SUDO='sudo -n'; " +
            "elif command -v doas >/dev/null 2>&1 && doas true 2>/dev/null; then _SUDO='doas'; fi"

    private val ENSURE_NODE_AND_CURL_SNIPPET: String =
        "$PRIVILEGED_PREFIX_SNIPPET; " +
            "if ! command -v curl >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1 || ! command -v bash >/dev/null 2>&1; then " +
            "echo '[setup] Checking system packages (nodejs, npm, curl, bash)...'; " +
            "if command -v apk >/dev/null 2>&1; then \$_SUDO apk add --no-cache nodejs npm curl bash ca-certificates libstdc++ libgcc || true; " +
            "elif command -v apt-get >/dev/null 2>&1; then (\$_SUDO env DEBIAN_FRONTEND=noninteractive apt-get update -qq && \$_SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq curl ca-certificates bash nodejs npm) || true; " +
            "elif command -v dnf >/dev/null 2>&1; then \$_SUDO dnf install -y -q curl nodejs npm bash || true; fi; " +
            "fi; " +
            "if ! command -v npm >/dev/null 2>&1 && command -v curl >/dev/null 2>&1; then " +
            "echo '[setup] Installing user-space Node via nvm...'; " +
            "curl -fsSL https://raw.githubusercontent.com/nvm-sh/nvm/v0.40.1/install.sh | bash >/dev/null 2>&1 || true; " +
            "[ -s \"\$HOME/.nvm/nvm.sh\" ] && . \"\$HOME/.nvm/nvm.sh\" && nvm install --lts >/dev/null 2>&1 || true; " +
            "for _d in \"\$HOME/.nvm/versions/node\"/*/bin; do [ -d \"\$_d\" ] && export PATH=\"\$_d:\$PATH\"; done; " +
            "fi; " +
            "if command -v npm >/dev/null 2>&1; then " +
            "_NP=\$(npm config get prefix 2>/dev/null || echo /usr/local); " +
            "if [ ! -w \"\$_NP\" ] || { [ -d \"\$_NP/lib/node_modules\" ] && [ ! -w \"\$_NP/lib/node_modules\" ]; }; then " +
            "mkdir -p \"\$HOME/.npm-global/bin\" && npm config set prefix \"\$HOME/.npm-global\" >/dev/null 2>&1 && export PATH=\"\$HOME/.npm-global/bin:\$PATH\"; " +
            "fi; " +
            "fi"

    fun buildFallbackBackupRestoreSnippet(workspacePath: String): String {
        val wsQ = shellQuote(workspacePath.trim().ifBlank { "/workspaces" })
        return buildString {
            append("_WS=$wsQ; ")
            append("if [ ! -d \"\$_WS\" ] && [ -d /workspaces ]; then _WS=\$(find /workspaces -mindepth 1 -maxdepth 1 -type d 2>/dev/null | head -n1); fi; ")
            append("if [ -n \"\$_WS\" ]; then rm -f \"\$_WS/.persist/sync.sh\" \"\$_WS/.persist/auto-backup.sh\" \"\$_WS/.persist/sync.log\" 2>/dev/null || true; fi; ")
            append("if [ -n \"\$_WS\" ] && [ -f \"\$_WS/.devcontainer/restore.sh\" ]; then ")
            append("_BS=\"\$(hostname 2>/dev/null || echo cs):\$(stat -c '%Y' /proc/1 2>/dev/null || echo 0)\"; ")
            append("_SF=\"/tmp/codespace-persist-restored.\$(id -u)\"; ")
            append("if [ ! -f \"\$_SF\" ] || [ \"\$(cat \"\$_SF\" 2>/dev/null || true)\" != \"\$_BS\" ]; then ")
            append("timeout 15 bash \"\$_WS/.devcontainer/restore.sh\" --startup >/dev/null 2>&1 || true; ")
            append("fi; fi; ")
            append("if [ -n \"\$_WS\" ] && [ -d \"\$_WS/.persist/home\" ]; then ")
            append("(cd \"\$_WS/.persist/home\" && find . -mindepth 1 -maxdepth 8 -type f 2>/dev/null | while IFS= read -r _rel; do ")
            append("_rel=\${_rel#./}; _dst=\"\$HOME/\$_rel\"; ")
            append("mkdir -p \"\$(dirname \"\$_dst\")\" && [ ! -e \"\$_dst\" ] && cp -af \"\$_WS/.persist/home/\$_rel\" \"\$_dst\" 2>/dev/null || true; ")
            append("done); fi; ")
            append("if [ -n \"\$_WS\" ] && [ -d \"\$_WS/.persist/config/opencode\" ]; then mkdir -p \"\$HOME/.config/opencode\"; cp -an \"\$_WS/.persist/config/opencode/.\" \"\$HOME/.config/opencode/\" 2>/dev/null || true; fi; ")
            append("if [ -n \"\$_WS\" ] && [ -d \"\$_WS/.persist/opencode\" ]; then mkdir -p \"\$HOME/.local/share/opencode\"; cp -an \"\$_WS/.persist/opencode/.\" \"\$HOME/.local/share/opencode/\" 2>/dev/null || true; fi; ")
            append("if [ -n \"\$_WS\" ] && [ -d \"\$_WS/.persist/share/opencode\" ]; then mkdir -p \"\$HOME/.local/share/opencode\"; cp -an \"\$_WS/.persist/share/opencode/.\" \"\$HOME/.local/share/opencode/\" 2>/dev/null || true; fi; ")
            append("if [ -n \"\$_WS\" ] && [ -d \"\$_WS/opencode-backup\" ]; then ")
            append("_OB=\"\$_WS/opencode-backup\"; ")
            append("mkdir -p \"\$HOME/.config/opencode\" \"\$HOME/.local/share/opencode\"; ")
            append("[ -d \"\$_OB/config\" ] && cp -an \"\$_OB/config/.\" \"\$HOME/.config/opencode/\" 2>/dev/null || true; ")
            append("for _cf in config opencode.json tui.json cli.json service.json config.json; do ")
            append("[ -f \"\$_OB/\$_cf\" ] && [ ! -e \"\$HOME/.config/opencode/\$_cf\" ] && cp -af \"\$_OB/\$_cf\" \"\$HOME/.config/opencode/\$_cf\" 2>/dev/null || true; ")
            append("done; ")
            append("if [ -f \"\$_OB/auth.json\" ] && [ ! -e \"\$HOME/.local/share/opencode/auth.json\" ]; then ")
            append("cp -af \"\$_OB/auth.json\" \"\$HOME/.local/share/opencode/auth.json\" 2>/dev/null && chmod 600 \"\$HOME/.local/share/opencode/auth.json\" 2>/dev/null || true; ")
            append("fi; ")
            append("if [ -f \"\$_OB/opencode.db\" ] && [ ! -e \"\$HOME/.local/share/opencode/opencode.db\" ]; then ")
            append("rm -f \"\$HOME/.local/share/opencode/opencode.db-wal\" \"\$HOME/.local/share/opencode/opencode.db-shm\" 2>/dev/null || true; ")
            append("cp -af \"\$_OB/opencode.db\" \"\$HOME/.local/share/opencode/opencode.db\" 2>/dev/null || true; ")
            append("fi; ")
            append("for _sf in sessions.json session_messages.jsonl WORK_HISTORY.md; do ")
            append("[ -f \"\$_OB/\$_sf\" ] && [ ! -e \"\$HOME/.local/share/opencode/\$_sf\" ] && cp -af \"\$_OB/\$_sf\" \"\$HOME/.local/share/opencode/\$_sf\" 2>/dev/null || true; ")
            append("[ -f \"\$_OB/\$_sf\" ] && [ ! -e \"\$HOME/\$_sf\" ] && cp -af \"\$_OB/\$_sf\" \"\$HOME/\$_sf\" 2>/dev/null || true; ")
            append("done; ")
            append("for _sd in storage snapshot project shell; do ")
            append("[ -d \"\$_OB/\$_sd\" ] && { mkdir -p \"\$HOME/.local/share/opencode/\$_sd\"; cp -an \"\$_OB/\$_sd/.\" \"\$HOME/.local/share/opencode/\$_sd/\" 2>/dev/null || true; }; ")
            append("done; ")
            append("if [ -f \"\$_OB/restore-opencode.sh\" ] && [ ! -f \"/tmp/opencode-backup-restored.\$(id -u)\" ]; then ")
            append("touch \"/tmp/opencode-backup-restored.\$(id -u)\" && (OPENCODE_NONINTERACTIVE=1 timeout 20 bash \"\$_OB/restore-opencode.sh\" >/tmp/opencode-restore.log 2>&1 || true); ")
            append("fi; ")
            append("fi")
        }
    }

    fun buildAgentLaunchCommand(agent: String, workspacePath: String): String {
        val restorePrefix = buildFallbackBackupRestoreSnippet(workspacePath)
        return when (agent.lowercase()) {
            "opencode" -> buildString {
                append(PATH_EXPANSION).append("; ")
                append(restorePrefix).append("; ")
                append("if ! command -v opencode >/dev/null 2>&1 || ! opencode --version >/dev/null 2>&1; then ")
                append("echo '[opencode] Not found or unusable in PATH; installing...'; ")
                append(ENSURE_NODE_AND_CURL_SNIPPET).append("; ")
                append("(curl -fsSL https://opencode.ai/install | bash) || true; ")
                append(PATH_EXPANSION).append("; hash -r 2>/dev/null || true; ")
                append("if ! command -v opencode >/dev/null 2>&1 || ! opencode --version >/dev/null 2>&1; then ")
                append("npm install -g opencode-ai; hash -r 2>/dev/null || true; ")
                append("fi; ")
                append("fi; ")
                append("if command -v opencode >/dev/null 2>&1; then opencode; else echo 'opencode install failed — check network or npm output'; fi")
            }
            "codex" -> buildString {
                append(PATH_EXPANSION).append("; ")
                append(restorePrefix).append("; ")
                append("if ! command -v codex >/dev/null 2>&1; then ")
                append("echo '[codex] Not found in PATH; installing @openai/codex...'; ")
                append(ENSURE_NODE_AND_CURL_SNIPPET).append("; ")
                append("npm install -g @openai/codex; hash -r 2>/dev/null || true; ")
                append("fi; ")
                append("if command -v codex >/dev/null 2>&1; then codex; else echo 'codex install failed — check network or npm output'; fi")
            }
            "claude" -> buildString {
                append(PATH_EXPANSION).append("; ")
                append(restorePrefix).append("; ")
                append("if ! command -v claude >/dev/null 2>&1; then ")
                append("echo '[claude] Not found in PATH; installing @anthropic-ai/claude-code...'; ")
                append(ENSURE_NODE_AND_CURL_SNIPPET).append("; ")
                append("npm install -g @anthropic-ai/claude-code; hash -r 2>/dev/null || true; ")
                append("fi; ")
                append("if command -v claude >/dev/null 2>&1; then claude; else echo 'claude install failed — check network or npm output'; fi")
            }
            "gemini" -> buildString {
                append(PATH_EXPANSION).append("; ")
                append(restorePrefix).append("; ")
                append("if ! command -v gemini >/dev/null 2>&1; then ")
                append("echo '[gemini] Not found in PATH; installing @google/gemini-cli...'; ")
                append(ENSURE_NODE_AND_CURL_SNIPPET).append("; ")
                append("npm install -g @google/gemini-cli; hash -r 2>/dev/null || true; ")
                append("fi; ")
                append("if command -v gemini >/dev/null 2>&1; then gemini; else echo 'gemini install failed — check network or npm output'; fi")
            }
            "install_all" -> buildString {
                append(PATH_EXPANSION).append("; ")
                append(ENSURE_NODE_AND_CURL_SNIPPET).append("; ")
                append(restorePrefix).append("; ")
                append("echo '[agents] Installing/updating OpenCode, Codex, Claude, Gemini...'; ")
                append("if ! command -v opencode >/dev/null 2>&1 || ! opencode --version >/dev/null 2>&1; then ")
                append("(curl -fsSL https://opencode.ai/install | bash) || true; ")
                append(PATH_EXPANSION).append("; hash -r 2>/dev/null || true; ")
                append("if ! command -v opencode >/dev/null 2>&1 || ! opencode --version >/dev/null 2>&1; then npm install -g opencode-ai; fi; ")
                append("fi; ")
                append("npm install -g @openai/codex @anthropic-ai/claude-code @google/gemini-cli; ")
                append(PATH_EXPANSION).append("; hash -r 2>/dev/null || true; ")
                append("for _c in opencode codex claude gemini; do command -v \"\$_c\" >/dev/null 2>&1 && echo \"[ok] \$_c -> \$(command -v \$_c)\" || echo \"[missing] \$_c\"; done")
            }
            else -> agent
        }
    }

    fun buildCdRootCommand(): String {
        return "if [ -r /root ] && [ -x /root ]; then cd /root && ls -la; " +
            "elif sudo -n true 2>/dev/null; then sudo -i; " +
            "elif command -v doas >/dev/null 2>&1 && doas true 2>/dev/null; then doas sh -l; " +
            "else sudo -i; fi"
    }

    fun formatGhSshProbeDiagnostic(
        success: Boolean,
        exitCode: Int,
        output: String,
        errorMessage: String?
    ): String {
        if (success) {
            return "gh ssh echo OK: exit=0: ${output.take(160)}"
        }
        val combined = listOfNotNull(errorMessage, output).joinToString(" ")
        val missingAndroidSsh = combined.contains("executable file not found", ignoreCase = true) ||
            combined.contains("failed to execute ssh", ignoreCase = true)
        return if (missingAndroidSsh) {
            "gh native ssh binary check: not in Android \$PATH (expected; app uses internal tunnel + JSch)"
        } else {
            "gh ssh echo OK: exit=$exitCode: ${(errorMessage ?: output).take(220)}"
        }
    }
}
