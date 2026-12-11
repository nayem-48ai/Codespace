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
              "postStartCommand": "npm install && bash .persist/sync.sh"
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

        val generatedV4 = """
            {
              "name": "Codespace Persist",
              "build": { "dockerfile": "Dockerfile", "context": "." },
              "postCreateCommand": "bash .devcontainer/post-start.sh",
              "postStartCommand": "bash .devcontainer/post-start.sh"
            }
        """.trimIndent()
        val upgradedV4 = Json.parseToJsonElement(CodespacePersistenceTemplates.mergeDevcontainerJson(generatedV4)).jsonObject
        assertEquals(CodespacePersistenceTemplates.FAST_PREBUILT_IMAGE, upgradedV4["image"]?.jsonPrimitive?.content)
        assertTrue(!upgradedV4.containsKey("build"))

        val legacyUniversal = """
            {
              "name": "Universal Codespace",
              "image": "mcr.microsoft.com/devcontainers/universal:2",
              "postCreateCommand": "sudo apt-get update && sudo apt-get install -y openssh-server && bash .devcontainer/post-start.sh",
              "postStartCommand": "bash .devcontainer/post-start.sh && curl -fsSL https://opencode.ai/install | bash"
            }
        """.trimIndent()
        val upgraded = Json.parseToJsonElement(CodespacePersistenceTemplates.mergeDevcontainerJson(legacyUniversal)).jsonObject
        assertEquals(CodespacePersistenceTemplates.FAST_PREBUILT_IMAGE, upgraded["image"]?.jsonPrimitive?.content)
        assertEquals("bash .devcontainer/post-start.sh", upgraded["postCreateCommand"]?.jsonPrimitive?.content)
        assertEquals("bash .devcontainer/post-start.sh", upgraded["postStartCommand"]?.jsonPrimitive?.content)

        val customBuild = """
            {
              "name": "Existing Build Stack",
              "build": { "dockerfile": "CustomDockerfile" },
              "features": { "ghcr.io/devcontainers/features/node:1": {} },
              "customizations": { "vscode": { "extensions": ["ms-python.python"] } },
              "postCreateCommand": "echo ready",
              "postStartCommand": "echo boot"
            }
        """.trimIndent()
        val merged = Json.parseToJsonElement(CodespacePersistenceTemplates.mergeDevcontainerJson(customBuild)).jsonObject
        assertEquals("Existing Build Stack", merged["name"]?.jsonPrimitive?.content)
        assertEquals("CustomDockerfile", merged["build"]?.jsonObject?.get("dockerfile")?.jsonPrimitive?.content)
        assertTrue(merged.containsKey("features"))
        assertTrue(merged.containsKey("customizations"))
        assertEquals("echo ready", merged["postCreateCommand"]?.jsonPrimitive?.content)
        assertEquals("echo boot && bash .devcontainer/post-start.sh", merged["postStartCommand"]?.jsonPrimitive?.content)
    }

    @Test
    fun buildTemplateFilesCoversFastBootUnifiedPersistenceDynamicHomeAndLongGapRestore() {
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = null,
            isPrivateRepo = false
        ).associateBy { it.path }

        assertTrue(!files.containsKey(".devcontainer/Dockerfile"))
        assertTrue(CodespacePersistenceTemplates.LEGACY_V4_DOCKERFILE.contains("FROM mcr.microsoft.com/devcontainers/universal:2"))

        val devcontainerJson = files.getValue(".devcontainer/devcontainer.json").content
        assertTrue(devcontainerJson.contains(CodespacePersistenceTemplates.FAST_PREBUILT_IMAGE))
        assertTrue(!devcontainerJson.contains("\"dockerfile\": \"Dockerfile\""))
        assertTrue(!devcontainerJson.contains("apt-get install"))
        assertTrue(!devcontainerJson.contains(".persist/sync.sh"))

        val config = files.getValue(".devcontainer/.persist-config").content
        assertTrue(config.contains("PERSIST_REPO_PRIVATE=false"))
        assertTrue(config.contains("PERSIST_INTERVAL_SEC=180"))
        assertTrue(!config.contains("PERSIST_SYNC_WORKSPACE=1"))

        val backupSh = files.getValue(".devcontainer/backup.sh").content
        assertTrue("Never hardcode custom usernames", !backupSh.contains("Tnayem48"))
        assertTrue("Expected /tmp/persist-backup.lock", backupSh.contains("/tmp/persist-backup.lock") && backupSh.contains("flock -n"))
        assertTrue("Expected SQLite safe backup + integrity check", backupSh.contains("sqlite3") && backupSh.contains(".backup") && backupSh.contains("PRAGMA integrity_check"))
        assertTrue("Expected full HOME rsync snapshot + dynamic excludes",
            backupSh.contains("rsync -a --delete") && backupSh.contains("EXCLUDES_FILE") && backupSh.contains(".npm/_cacache"))
        assertTrue("Expected .container-restored excluded from snapshots", backupSh.contains(".config/codespace-persist/.container-restored"))
        assertTrue("Expected diff-aware tree digest to avoid no-op commits",
            backupSh.contains(".last-tree-digest") && backupSh.contains("NEEDS_SNAPSHOT") && backupSh.contains("GZIP=-n"))
        assertTrue("Never run project-wide git add -A", !backupSh.contains("git add -A"))
        assertTrue("Expected pathspec-scoped .persist commit and detached HEAD push",
            backupSh.contains(".persist/sync.sh") && backupSh.contains("HEAD:\$TARGET_BRANCH") && backupSh.contains("commit -m") && backupSh.contains("-- .persist") && backupSh.contains("--autostash -X theirs"))
        assertTrue("Stage only .persist/ files", backupSh.contains("git add -f .persist/home .persist/core.tar.gz .persist/manifest.json .persist/.gitignore .persist/README.md"))
        assertTrue("Expected CLI package manifest tracking", backupSh.contains("cli-packages.txt"))
        assertTrue("Expected OpenCode DB inclusion", backupSh.contains("opencode.db"))
        assertTrue("Expected AES-256-CBC PBKDF2 secret encryption",
            backupSh.contains("openssl enc -aes-256-cbc -pbkdf2") && backupSh.contains("secrets.enc"))

        val setupSshSh = files.getValue(".devcontainer/setup-ssh.sh").content
        assertTrue("Never hardcode custom usernames", !setupSshSh.contains("Tnayem48"))
        assertTrue("Expected ssh dir chmod, hostkeys check, and sshd start", setupSshSh.contains("authorized_keys") && setupSshSh.contains("sshd") && setupSshSh.contains("ssh-keygen -A"))
        assertTrue("Expected sshd started before async github .keys fetch",
            setupSshSh.indexOf("/usr/sbin/sshd") < setupSshSh.indexOf(".keys"))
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
        assertTrue("Expected legacy .persist retirement", postStartSh.contains(".persist/sync.sh") && postStartSh.contains(".persist/auto-backup.sh"))
        assertTrue("Expected detached restore followed by boot backup",
            postStartSh.contains("nohup bash") && postStartSh.contains("restore.sh") && postStartSh.contains("--reason=boot") && postStartSh.contains("persist-boot.log"))
        assertTrue("Expected .bashrc, .profile, and .zshrc wiring",
            postStartSh.contains(".bashrc") && postStartSh.contains(".profile") && postStartSh.contains(".zshrc") && postStartSh.contains("CODESPACE_PERSIST_REPO_ROOT"))
        assertTrue("Expected non-interactive git credential helper in post-start.sh",
            postStartSh.contains("GIT_TERMINAL_PROMPT=0") && postStartSh.contains("x-access-token") && postStartSh.contains("GITHUB_TOKEN"))

        assertTrue("Expected timeout-guarded git sync", backupSh.contains("timeout 25 git"))
        assertTrue("Expected non-interactive git credential helper in backup.sh",
            backupSh.contains("GIT_TERMINAL_PROMPT=0") && backupSh.contains("x-access-token") && backupSh.contains("GITHUB_TOKEN"))

        val restoreSh = files.getValue(".devcontainer/restore.sh").content
        assertTrue("Never hardcode custom usernames", !restoreSh.contains("Tnayem48"))
        assertTrue("Expected immediate ssh setup call", restoreSh.contains("setup-ssh.sh"))
        assertTrue("Expected flock -w 8 synchronization", restoreSh.contains("flock -w 8 9"))
        assertTrue("Expected IS_FRESH_BOOT shell dotfile restore", restoreSh.contains("IS_FRESH_BOOT") && restoreSh.contains(".zshrc"))
        assertTrue("Expected per-container restore marker for unconditional long-gap restores",
            restoreSh.contains(".container-restored") && restoreSh.contains("OVERWRITE_OLDER"))
        assertTrue("Expected core.tar.gz prioritized before .persist/home fallback",
            restoreSh.indexOf("STAGE/core/home") < restoreSh.indexOf("SRC_HOME=\"\$PERSIST_HOME\""))
        assertTrue("Expected legacy .persist opencode migration",
            restoreSh.contains("config/opencode") && restoreSh.contains("share/opencode") && restoreSh.contains("migrate_legacy_persist_to_home"))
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
        assertTrue("Expected auto-restore check in shell hook",
            shellHook.contains("/tmp/codespace-persist-restored.") && shellHook.contains(".nvm/versions/node") && shellHook.contains(".cargo/bin"))

        val loopSh = files.getValue(".devcontainer/auto-backup-loop.sh").content
        assertTrue("Expected 3-minute default loop", loopSh.contains("INTERVAL=180"))

        val gitignore = files.getValue(".persist/.gitignore").content
        assertTrue(gitignore.contains(".tmp/") && gitignore.contains(".last-tree-digest") && gitignore.contains("raw-secrets/") && gitignore.contains("sync.log"))

        val fallback = TerminalCommandHelper.buildFallbackBackupRestoreSnippet("/workspaces/demo")
        assertTrue(fallback.contains("sync.sh") && fallback.contains("config/opencode") && fallback.contains("opencode-backup"))
    }

    @Test
    fun apiErrorIsNotFoundAndPersistenceAndFolderTransferModelsWork() {
        val notFound = gh.codespace.ssh.network.ApiResult.Error("Codespace missing", code = 404)
        val serverErr = gh.codespace.ssh.network.ApiResult.Error("Server error", code = 500)
        assertTrue(notFound.isNotFound)
        assertTrue(!serverErr.isNotFound)

        val summary = gh.codespace.ssh.data.PersistenceInjectSummary(
            repoFullName = "owner/repo",
            branch = "main",
            isPrivate = true,
            filesUpdated = 11,
            totalFiles = 11,
            writtenPaths = listOf(".devcontainer/Dockerfile"),
            verifiedPaths = listOf(".devcontainer/devcontainer.json"),
            commitSha = "abc1234"
        )
        assertEquals(11, summary.totalFiles)
        assertEquals(11, summary.filesUpdated)
        assertEquals("abc1234", summary.commitSha)

        val progress = gh.codespace.ssh.ssh.FolderTransferProgress(
            currentFileName = "src/Main.kt",
            completedFiles = 2,
            totalFiles = 5,
            bytesTransferred = 2048L,
            totalBytes = 4096L
        )
        assertEquals(2, progress.completedFiles)
        assertEquals(5, progress.totalFiles)
        val result = gh.codespace.ssh.ssh.FolderTransferResult(
            targetLocation = "Downloads/Codespace/project",
            transferredFiles = 5,
            totalFiles = 5,
            totalBytes = 4096L
        )
        assertEquals("Downloads/Codespace/project", result.targetLocation)
        assertTrue(result.failedFiles.isEmpty())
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
        assertEquals("[ -d \"\$HOME/.opencode/bin\" ] && PATH=\"\$HOME/.opencode/bin:\$PATH\"; opencode", openCodeCmd)
        assertTrue(!openCodeCmd.contains("curl ") && !openCodeCmd.contains("apk add") && !openCodeCmd.contains("restore.sh"))

        val codexCmd = TerminalCommandHelper.buildAgentLaunchCommand("codex", ws)
        assertEquals("[ -d \"\$HOME/.npm-global/bin\" ] && PATH=\"\$HOME/.npm-global/bin:\$PATH\"; codex", codexCmd)

        val claudeCmd = TerminalCommandHelper.buildAgentLaunchCommand("claude", ws)
        assertEquals("[ -d \"\$HOME/.npm-global/bin\" ] && PATH=\"\$HOME/.npm-global/bin:\$PATH\"; claude", claudeCmd)

        val geminiCmd = TerminalCommandHelper.buildAgentLaunchCommand("gemini", ws)
        assertEquals("[ -d \"\$HOME/.npm-global/bin\" ] && PATH=\"\$HOME/.npm-global/bin:\$PATH\"; gemini", geminiCmd)

        assertEquals(
            "curl -fsSL https://opencode.ai/install | bash",
            TerminalCommandHelper.buildAgentsInstallCommand(listOf("opencode"))
        )
        assertEquals(
            "npm install -g @openai/codex @anthropic-ai/claude-code",
            TerminalCommandHelper.buildAgentsInstallCommand(listOf("claude", "codex"))
        )
        assertEquals("", TerminalCommandHelper.buildAgentsInstallCommand(emptyList()))

        val installAllCmd = TerminalCommandHelper.buildAgentLaunchCommand("install_all", ws)
        assertEquals(
            "curl -fsSL https://opencode.ai/install | bash && npm install -g @openai/codex @anthropic-ai/claude-code @google/gemini-cli",
            installAllCmd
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
    fun codespaceStateParsesShuttingDownAndLifecycleStates() {
        assertEquals(gh.codespace.ssh.data.CodespaceState.STOPPING, gh.codespace.ssh.data.CodespaceState.fromApi("ShuttingDown"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.STOPPING, gh.codespace.ssh.data.CodespaceState.fromApi("shutting_down"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.STOPPING, gh.codespace.ssh.data.CodespaceState.fromApi("Stopping"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.STOPPING, gh.codespace.ssh.data.CodespaceState.fromApi("Exporting"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.SHUTDOWN, gh.codespace.ssh.data.CodespaceState.fromApi("Shutdown"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.STARTING, gh.codespace.ssh.data.CodespaceState.fromApi("Provisioning"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.REBUILDING, gh.codespace.ssh.data.CodespaceState.fromApi("Restarting"))
        assertEquals(gh.codespace.ssh.data.CodespaceState.AVAILABLE, gh.codespace.ssh.data.CodespaceState.fromApi("Available"))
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
