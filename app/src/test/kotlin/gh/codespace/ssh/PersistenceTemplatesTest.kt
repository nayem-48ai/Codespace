package gh.codespace.ssh.persistence

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistenceTemplatesTest {

    @Test
    fun mergeDevcontainerJsonPreservesExistingPropertiesAndChainsPostStart() {
        val existing = """
            // devcontainer comment
            {
              "name": "Custom Stack",
              "image": "mcr.microsoft.com/devcontainers/base:ubuntu",
              "postStartCommand": "npm install"
            }
        """.trimIndent()

        val merged = CodespacePersistenceTemplates.mergeDevcontainerJson(existing)
        val obj = Json.parseToJsonElement(merged).jsonObject

        assertEquals("Custom Stack", obj["name"]?.jsonPrimitive?.content)
        assertEquals("mcr.microsoft.com/devcontainers/base:ubuntu", obj["image"]?.jsonPrimitive?.content)
        assertEquals(
            "npm install && bash .devcontainer/post-start.sh",
            obj["postStartCommand"]?.jsonPrimitive?.content
        )
        assertEquals("bash .devcontainer/post-start.sh", obj["postCreateCommand"]?.jsonPrimitive?.content)
    }

    @Test
    fun mergeDevcontainerJsonUsesPrebuiltUniversalImageAndPreservesCustomBuild() {
        val first = CodespacePersistenceTemplates.mergeDevcontainerJson(null)
        val obj = Json.parseToJsonElement(first).jsonObject
        assertEquals(CodespacePersistenceTemplates.FAST_PREBUILT_IMAGE, obj["image"]?.jsonPrimitive?.content)
        assertTrue(!obj.containsKey("build"))
        val second = CodespacePersistenceTemplates.mergeDevcontainerJson(first)
        assertEquals(first, second)

        val customBuild = """
            {
              "name": "Existing Build Stack",
              "build": { "dockerfile": "Dockerfile" },
              "features": { "ghcr.io/devcontainers/features/node:1": {} },
              "customizations": { "vscode": { "extensions": ["ms-python.python"] } },
              "postCreateCommand": "echo ready",
              "postStartCommand": "echo boot"
            }
        """.trimIndent()
        val merged = Json.parseToJsonElement(CodespacePersistenceTemplates.mergeDevcontainerJson(customBuild)).jsonObject
        assertEquals("Existing Build Stack", merged["name"]?.jsonPrimitive?.content)
        assertTrue(merged.containsKey("build"))
        assertTrue(merged.containsKey("features"))
        assertTrue(merged.containsKey("customizations"))
        assertEquals("echo ready", merged["postCreateCommand"]?.jsonPrimitive?.content)
        assertEquals("echo boot && bash .devcontainer/post-start.sh", merged["postStartCommand"]?.jsonPrimitive?.content)
    }

    @Test
    fun buildTemplateFilesCoversPrebuiltImageAgentsAtomicRsyncAndHooks() {
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = null,
            isPrivateRepo = false
        ).associateBy { it.path }

        assertTrue("Do not generate custom .devcontainer/Dockerfile", !files.containsKey(".devcontainer/Dockerfile"))

        val devcontainerJson = files.getValue(".devcontainer/devcontainer.json").content
        assertTrue(devcontainerJson.contains("mcr.microsoft.com/devcontainers/universal:2"))
        assertTrue(devcontainerJson.contains("command -v sshd") && devcontainerJson.contains("|| true"))

        val config = files.getValue(".devcontainer/.persist-config").content
        assertTrue(config.contains("PERSIST_REPO_PRIVATE=false"))
        assertTrue(config.contains("PERSIST_INTERVAL_SEC=900"))
        assertTrue(!config.contains("PERSIST_SYNC_WORKSPACE=1"))

        val backupSh = files.getValue(".devcontainer/backup.sh").content
        assertTrue("Expected /tmp/persist-backup.lock", backupSh.contains("/tmp/persist-backup.lock") && backupSh.contains("flock -n"))
        assertTrue("Expected SQLite safe backup + integrity check", backupSh.contains("sqlite3") && backupSh.contains(".backup") && backupSh.contains("PRAGMA integrity_check"))
        assertTrue("Expected atomic rsync staging", backupSh.contains("rsync -a --delete"))
        assertTrue("Never run project-wide git add -A", !backupSh.contains("git add -A"))
        assertTrue("Stage only .persist/ files", backupSh.contains("git add -f .persist/home .persist/core.tar.gz .persist/manifest.json .persist/.gitignore .persist/README.md"))
        assertTrue("Expected CLI package manifest tracking", backupSh.contains("cli-packages.txt"))
        assertTrue("Expected OpenCode DB, shell, skills and configs", backupSh.contains("opencode.db") && backupSh.contains(".config/opencode") && backupSh.contains("shell"))
        assertTrue("Expected Codex, Gemini, Claude, gh coverage",
            backupSh.contains(".codex") && backupSh.contains(".gemini") && backupSh.contains(".claude") && backupSh.contains(".config/gh"))
        assertTrue("Expected AES-256-CBC PBKDF2 secret encryption",
            backupSh.contains("openssl enc -aes-256-cbc -pbkdf2") && backupSh.contains("secrets.enc"))

        val setupSshSh = files.getValue(".devcontainer/setup-ssh.sh").content
        assertTrue("Expected ssh dir chmod and sshd start", setupSshSh.contains("authorized_keys") && setupSshSh.contains("sshd"))
        assertTrue("Expected non-interactive sudo -n", !setupSshSh.contains("sudo ") || setupSshSh.contains("sudo -n"))
        assertTrue("Expected StrictModes target_home chmod go-w", setupSshSh.contains("chmod go-w \"\$target_home\""))
        assertTrue("Expected 0700 and 0600 permissions", setupSshSh.contains("chmod 700 \"\$target_home/.ssh\"") && setupSshSh.contains("chmod 600 \"\$AUTH_FILE\""))
        assertTrue("Expected public github .keys sync and CODESPACE_SSH_PUBLIC_KEY", setupSshSh.contains(".keys") && setupSshSh.contains("CODESPACE_SSH_PUBLIC_KEY"))
        assertTrue("Expected sshd_config PubkeyAuthentication guard", setupSshSh.contains("PubkeyAuthentication yes"))
        assertTrue("Expected sudoers & doas root helper and safe /root 755",
            setupSshSh.contains("99-codespace-nopasswd") && setupSshSh.contains("doas") && setupSshSh.contains("chmod 755 /root") && setupSshSh.contains("chmod 700 /root/.ssh"))

        val requiredPaths = listOf(
            ".devcontainer/devcontainer.json",
            ".devcontainer/post-start.sh",
            ".devcontainer/restore.sh",
            ".devcontainer/backup.sh",
            ".devcontainer/auto-backup-loop.sh",
            ".devcontainer/shell-hook.sh",
            ".devcontainer/setup-ssh.sh",
            ".devcontainer/.persist-config",
            ".persist/.gitignore",
            ".persist/README.md"
        )
        assertEquals(10, files.size)
        requiredPaths.forEach { path ->
            val template = files[path]
            assertTrue("Missing non-blank template $path", template != null && template.content.isNotBlank())
        }

        val postStartSh = files.getValue(".devcontainer/post-start.sh").content
        assertTrue("Expected synchronous setup-ssh call", postStartSh.contains("setup-ssh.sh"))
        assertTrue("Expected detached non-blocking restore", postStartSh.contains("nohup bash") && postStartSh.contains("persist-boot.log"))
        assertTrue("Expected .bashrc, .profile, and .zshrc wiring",
            postStartSh.contains(".bashrc") && postStartSh.contains(".profile") && postStartSh.contains(".zshrc") && postStartSh.contains("CODESPACE_PERSIST_REPO_ROOT"))
        assertTrue("Expected non-interactive git credential helper in post-start.sh",
            postStartSh.contains("GIT_TERMINAL_PROMPT=0") && postStartSh.contains("x-access-token") && postStartSh.contains("GITHUB_TOKEN"))

        assertTrue("Expected timeout-guarded git sync", backupSh.contains("timeout 25 git"))
        assertTrue("Expected non-interactive git credential helper in backup.sh",
            backupSh.contains("GIT_TERMINAL_PROMPT=0") && backupSh.contains("x-access-token") && backupSh.contains("GITHUB_TOKEN"))

        val restoreSh = files.getValue(".devcontainer/restore.sh").content
        assertTrue("Expected immediate ssh setup call", restoreSh.contains("setup-ssh.sh"))
        assertTrue("Expected flock -w 8 synchronization", restoreSh.contains("flock -w 8 9"))
        assertTrue("Expected IS_FRESH_BOOT shell dotfile restore", restoreSh.contains("IS_FRESH_BOOT") && restoreSh.contains(".zshrc"))
        assertTrue("Expected cli-packages.txt auto-reinstall", restoreSh.contains("cli-packages.txt"))
        assertTrue("Expected StrictModes target_home chmod go-w on restore", restoreSh.contains("chmod go-w \"\$target_home\""))
        assertTrue("Expected WAL/SHM cleanup on restore", restoreSh.contains("opencode.db-wal"))
        assertTrue("Expected secret key chmod 600 enforcement", restoreSh.contains("chmod 600"))
        assertTrue("Expected opencode-backup support on restore",
            restoreSh.contains("OPENCODE_BACKUP_DIR") &&
                restoreSh.contains("auth.json") &&
                restoreSh.contains("sessions.json") &&
                restoreSh.contains("session_messages.jsonl") &&
                restoreSh.contains("WORK_HISTORY.md") &&
                restoreSh.contains("restore-opencode.sh")
        )
        assertTrue("Expected ephemeral /tmp boot stamp & non-destructive --update merge",
            restoreSh.contains("/tmp/codespace-persist-restored.") && restoreSh.contains("--update"))

        val shellHook = files.getValue(".devcontainer/shell-hook.sh").content
        assertTrue("Never attach auto-backup to PROMPT_COMMAND", !shellHook.contains("PROMPT_COMMAND"))
        assertTrue("Expected EXIT SIGHUP trap", shellHook.contains("EXIT SIGHUP"))
        assertTrue("Expected auto-restore check in shell hook", shellHook.contains("/tmp/codespace-persist-restored.") && shellHook.contains(".nvm/versions/node"))

        val loopSh = files.getValue(".devcontainer/auto-backup-loop.sh").content
        assertTrue("Expected 15-minute default loop", loopSh.contains("INTERVAL=900"))

        val gitignore = files.getValue(".persist/.gitignore").content
        assertTrue(gitignore.contains(".tmp/") && gitignore.contains("raw-secrets/"))
    }

    @Test
    fun apiErrorIsNotFoundAndPersistenceSummaryPopulatesNonZeroCounts() {
        val notFound = gh.codespace.ssh.network.ApiResult.Error("Codespace missing", code = 404)
        val serverErr = gh.codespace.ssh.network.ApiResult.Error("Server error", code = 500)
        assertTrue(notFound.isNotFound)
        assertTrue(!serverErr.isNotFound)

        val summary = gh.codespace.ssh.data.PersistenceInjectSummary(
            repoFullName = "owner/repo",
            branch = "main",
            isPrivate = true,
            filesUpdated = 10,
            totalFiles = 10,
            writtenPaths = listOf(".devcontainer/devcontainer.json"),
            verifiedPaths = listOf(".devcontainer/devcontainer.json"),
            commitSha = "abc1234"
        )
        assertEquals(10, summary.totalFiles)
        assertEquals(10, summary.filesUpdated)
        assertEquals("abc1234", summary.commitSha)
    }

    @Test
    fun parseMachinesResponseAndCodespaceMachineCodeWorkCorrectly() {
        val json = """
            {
              "machines": [
                {
                  "name": "basicLinux32gb",
                  "display_name": "2 cores, 8 GB RAM, 32 GB storage",
                  "operating_system": "linux",
                  "cpus": 2,
                  "memory_in_bytes": 8589934592,
                  "storage_in_bytes": 34359738368,
                  "prebuild_availability": "ready"
                },
                {
                  "name": "standardLinux32gb",
                  "display_name": "4 cores, 16 GB RAM, 32 GB storage",
                  "operating_system": "linux",
                  "cpus": 4,
                  "memory_in_bytes": 17179869184,
                  "storage_in_bytes": 34359738368,
                  "prebuild_availability": "none"
                }
              ]
            }
        """.trimIndent()
        val parsed = gh.codespace.ssh.network.GitHubCodespacesClient.parseMachinesResponse(json)
        assertEquals(2, parsed.size)
        assertEquals("basicLinux32gb", parsed[0].name)
        assertEquals(2, parsed[0].cpus)
        assertEquals(8, parsed[0].memoryGb)
        assertEquals(32, parsed[0].storageGb)
        assertEquals("ready", parsed[0].prebuildAvailability)
        assertEquals("standardLinux32gb", parsed[1].name)
        assertEquals(4, parsed[1].cpus)
        assertEquals(16, parsed[1].memoryGb)
    }

    @Test
    fun terminalCommandHelperCoversAgentsOsFallbackRootAndDiagnostics() {
        val ws = "/workspaces/my-repo"
        val openCodeCmd = TerminalCommandHelper.buildAgentLaunchCommand("opencode", ws)
        assertTrue(openCodeCmd.contains(".opencode/bin") && openCodeCmd.contains("opencode-backup") && openCodeCmd.contains("opencode.ai/install"))
        assertTrue(openCodeCmd.contains("apk add --no-cache") && openCodeCmd.contains("apt-get update"))
        assertTrue(openCodeCmd.contains("opencode --version") && openCodeCmd.contains("nvm.sh") && openCodeCmd.contains("opencode-ai"))

        val codexCmd = TerminalCommandHelper.buildAgentLaunchCommand("codex", ws)
        assertTrue(codexCmd.contains("@openai/codex") && codexCmd.contains(".npm-global") && codexCmd.contains("restore.sh"))

        val claudeCmd = TerminalCommandHelper.buildAgentLaunchCommand("claude", ws)
        assertTrue(claudeCmd.contains("@anthropic-ai/claude-code") && claudeCmd.contains("restore.sh"))

        val geminiCmd = TerminalCommandHelper.buildAgentLaunchCommand("gemini", ws)
        assertTrue(geminiCmd.contains("@google/gemini-cli") && geminiCmd.contains("restore.sh"))

        val installAllCmd = TerminalCommandHelper.buildAgentLaunchCommand("install_all", ws)
        assertTrue(
            installAllCmd.contains("@openai/codex") &&
                installAllCmd.contains("@anthropic-ai/claude-code") &&
                installAllCmd.contains("@google/gemini-cli") &&
                installAllCmd.contains("opencode")
        )

        val rootCmd = TerminalCommandHelper.buildCdRootCommand()
        assertTrue(rootCmd.contains("cd /root") && rootCmd.contains("sudo -i") && rootCmd.contains("doas sh -l"))

        val androidMissingDiag = TerminalCommandHelper.formatGhSshProbeDiagnostic(
            success = false,
            exitCode = 1,
            output = "",
            errorMessage = "failed to execute ssh: exec: \"ssh\": executable file not found in \$PATH"
        )
        assertTrue(androidMissingDiag.contains("not in Android \$PATH") && androidMissingDiag.contains("JSch"))

        val okDiag = TerminalCommandHelper.formatGhSshProbeDiagnostic(
            success = true,
            exitCode = 0,
            output = "OK",
            errorMessage = null
        )
        assertTrue(okDiag.contains("exit=0: OK"))
    }

    @Test
    fun remoteFileTypeClassifierAndEditorStateWorkCorrectly() {
        val classifier = gh.codespace.ssh.data.RemoteFileTypeClassifier
        val editableFiles = listOf(
            "index.html", "styles.css", "app.js", "server.ts", "Dashboard.tsx",
            "package.json", "README.md", "deploy.sh", "main.py", "MainActivity.kt",
            "AndroidManifest.xml", "compose.yml", "settings.toml", ".env",
            "notes.txt", ".bashrc", "Dockerfile", "Makefile"
        )
        editableFiles.forEach { name ->
            assertTrue("Expected $name to be editable in Code Editor", classifier.isEditableCodeOrTextFile(name))
            assertTrue("Expected $name not to be treated as binary/media", !classifier.isExplicitBinaryOrMedia(name))
        }

        val binaryAndMediaFiles = listOf(
            "podcast.mp3", "voice.wav", "clip.mp4", "movie.mkv",
            "bundle.zip", "app.apks", "release.apk", "backup.tar.gz",
            "photo.png", "avatar.jpg", "opencode.db", "opencode.db-wal",
            "libnative.so", "manual.pdf", "font.ttf"
        )
        binaryAndMediaFiles.forEach { name ->
            assertTrue("Expected $name to remain external/binary", !classifier.isEditableCodeOrTextFile(name))
            assertTrue("Expected $name to flag explicit binary/media", classifier.isExplicitBinaryOrMedia(name))
        }

        assertEquals("HTML", classifier.detectLanguageLabel("index.html"))
        assertEquals("TypeScript", classifier.detectLanguageLabel("Dashboard.tsx"))
        assertEquals("Kotlin", classifier.detectLanguageLabel("MainActivity.kt"))
        assertEquals("Shell", classifier.detectLanguageLabel(".bashrc"))
        assertEquals("Dockerfile", classifier.detectLanguageLabel("Dockerfile"))

        val cleanState = gh.codespace.ssh.data.CodeEditorState(
            remotePath = "/workspaces/repo/main.py",
            fileName = "main.py",
            initialContent = "print('hi')\nprint('bye')",
            content = "print('hi')\nprint('bye')",
            isNewFile = false
        )
        assertTrue(!cleanState.isDirty)
        assertEquals(2, cleanState.lineCount)
        assertEquals("Python", cleanState.languageLabel)

        val editedState = cleanState.copy(content = "print('updated')")
        assertTrue(editedState.isDirty)
        assertEquals(1, editedState.lineCount)

        val newFileState = gh.codespace.ssh.data.CodeEditorState(
            remotePath = "/workspaces/repo/script.sh",
            fileName = "script.sh",
            initialContent = "",
            content = "",
            isNewFile = true
        )
        assertTrue(newFileState.isDirty)
        assertEquals("Shell", newFileState.languageLabel)
    }
}
