package gh.codespace.ssh.persistence

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistenceTemplatesTest {

    @Test
    fun mergeDevcontainerJsonPreservesExistingPropertiesAndChainsBootSh() {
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
        assertEquals("vscode", obj["remoteUser"]?.jsonPrimitive?.content)
        assertTrue(obj["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.SSHD_FEATURE_ID) == true)
        assertTrue(obj["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.GH_CLI_FEATURE_ID) == true)
        assertTrue(obj["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.NODE_FEATURE_ID) == true)
        assertEquals(
            "npm install && bash .devcontainer/boot.sh",
            obj["postStartCommand"]?.jsonPrimitive?.content
        )
        assertTrue(!obj.containsKey("postCreateCommand"))
    }

    @Test
    fun mergeDevcontainerJsonUsesDockerfileVscodeWithToolsFeaturesAndRemovesLegacySshdHooks() {
        val first = CodespacePersistenceTemplates.mergeDevcontainerJson(null)
        val obj = Json.parseToJsonElement(first).jsonObject
        assertEquals("Codespace", obj["name"]?.jsonPrimitive?.content)
        assertEquals("Dockerfile", obj["build"]?.jsonObject?.get("dockerfile")?.jsonPrimitive?.content)
        assertEquals(".", obj["build"]?.jsonObject?.get("context")?.jsonPrimitive?.content)
        assertEquals("vscode", obj["remoteUser"]?.jsonPrimitive?.content)
        assertEquals(
            "latest",
            obj["features"]?.jsonObject?.get(CodespacePersistenceTemplates.SSHD_FEATURE_ID)?.jsonObject?.get("version")?.jsonPrimitive?.content
        )
        assertEquals(
            "latest",
            obj["features"]?.jsonObject?.get(CodespacePersistenceTemplates.GH_CLI_FEATURE_ID)?.jsonObject?.get("version")?.jsonPrimitive?.content
        )
        assertEquals(
            "latest",
            obj["features"]?.jsonObject?.get(CodespacePersistenceTemplates.NODE_FEATURE_ID)?.jsonObject?.get("version")?.jsonPrimitive?.content
        )
        assertEquals("bash .devcontainer/boot.sh", obj["postStartCommand"]?.jsonPrimitive?.content)
        assertTrue(!obj.containsKey("postCreateCommand"))
        assertTrue(!obj.containsKey("image"))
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
        assertEquals("Codespace", upgradedV4["name"]?.jsonPrimitive?.content)
        assertEquals("Dockerfile", upgradedV4["build"]?.jsonObject?.get("dockerfile")?.jsonPrimitive?.content)
        assertEquals("vscode", upgradedV4["remoteUser"]?.jsonPrimitive?.content)
        assertTrue(upgradedV4["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.SSHD_FEATURE_ID) == true)
        assertTrue(upgradedV4["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.GH_CLI_FEATURE_ID) == true)
        assertTrue(upgradedV4["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.NODE_FEATURE_ID) == true)
        assertEquals("bash .devcontainer/boot.sh", upgradedV4["postStartCommand"]?.jsonPrimitive?.content)
        assertTrue(!upgradedV4.containsKey("postCreateCommand"))
        assertTrue(!upgradedV4.containsKey("image"))

        val legacyPrebuiltOnly = """
            {
              "name": "Codespace",
              "image": "mcr.microsoft.com/devcontainers/base:ubuntu-24.04",
              "features": { "ghcr.io/devcontainers/features/sshd:1": { "version": "latest" } },
              "postStartCommand": "bash .devcontainer/boot.sh"
            }
        """.trimIndent()
        val upgradedUbuntu = Json.parseToJsonElement(CodespacePersistenceTemplates.mergeDevcontainerJson(legacyPrebuiltOnly)).jsonObject
        assertEquals("Dockerfile", upgradedUbuntu["build"]?.jsonObject?.get("dockerfile")?.jsonPrimitive?.content)
        assertEquals("vscode", upgradedUbuntu["remoteUser"]?.jsonPrimitive?.content)
        assertTrue(!upgradedUbuntu.containsKey("image"))

        val legacyUniversal = """
            {
              "name": "Universal Codespace",
              "image": "mcr.microsoft.com/devcontainers/universal:2",
              "remoteUser": "codespace",
              "postCreateCommand": "sudo apt-get update && sudo apt-get install -y openssh-server && bash .devcontainer/post-start.sh",
              "postStartCommand": "bash .devcontainer/post-start.sh && curl -fsSL https://opencode.ai/install | bash"
            }
        """.trimIndent()
        val upgraded = Json.parseToJsonElement(CodespacePersistenceTemplates.mergeDevcontainerJson(legacyUniversal)).jsonObject
        assertEquals("Dockerfile", upgraded["build"]?.jsonObject?.get("dockerfile")?.jsonPrimitive?.content)
        assertEquals("vscode", upgraded["remoteUser"]?.jsonPrimitive?.content)
        assertTrue(upgraded["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.SSHD_FEATURE_ID) == true)
        assertEquals("bash .devcontainer/boot.sh", upgraded["postStartCommand"]?.jsonPrimitive?.content)
        assertTrue(!upgraded.containsKey("postCreateCommand"))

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
        assertEquals("vscode", merged["remoteUser"]?.jsonPrimitive?.content)
        assertTrue(merged["features"]?.jsonObject?.containsKey("ghcr.io/devcontainers/features/node:1") == true)
        assertTrue(merged["features"]?.jsonObject?.containsKey(CodespacePersistenceTemplates.SSHD_FEATURE_ID) == true)
        assertTrue(merged.containsKey("customizations"))
        assertEquals("echo ready", merged["postCreateCommand"]?.jsonPrimitive?.content)
        assertEquals("echo boot && bash .devcontainer/boot.sh", merged["postStartCommand"]?.jsonPrimitive?.content)
    }

    @Test
    fun buildTemplateFilesCoversDockerfileVscodeCredHelperIsolatedWorktreeRunMarkerAndBashSyntax() {
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = null,
            isPrivateRepo = false
        ).associateBy { it.path }

        assertTrue(!files.containsKey(".devcontainer/setup-ssh.sh"))
        assertTrue(!files.containsKey(".devcontainer/post-start.sh"))
        assertTrue(CodespacePersistenceTemplates.LEGACY_V4_DOCKERFILE.contains("FROM mcr.microsoft.com/devcontainers/universal:2"))

        val requiredPaths = listOf(
            ".devcontainer/Dockerfile",
            ".devcontainer/devcontainer.json",
            ".devcontainer/boot.sh",
            ".devcontainer/restore.sh",
            ".devcontainer/backup.sh",
            ".devcontainer/auto-backup-loop.sh",
            ".devcontainer/shell-hook.sh",
            ".devcontainer/.persist-config",
            ".persist/.gitignore",
            ".persist/README.md"
        )
        assertEquals(10, files.size)
        requiredPaths.forEach { path ->
            val template = files[path]
            assertTrue("Missing non-blank template $path", template != null && template.content.isNotBlank())
        }

        val dockerfile = files.getValue(".devcontainer/Dockerfile").content
        assertTrue(dockerfile.contains("FROM mcr.microsoft.com/devcontainers/base:ubuntu-24.04"))
        assertTrue(dockerfile.contains("python3"))
        assertTrue(dockerfile.contains("sqlite3"))
        assertTrue(dockerfile.contains("openssh-server"))
        assertTrue(dockerfile.contains("ca-certificates"))
        assertTrue(dockerfile.contains("curl"))
        assertTrue(dockerfile.contains("USER vscode"))

        // Validate generated shell scripts with bash -n when bash is available
        if (File("/bin/bash").canExecute() || File("/usr/bin/bash").canExecute()) {
            files.filterKeys { it.endsWith(".sh") }.forEach { (path, template) ->
                val proc = ProcessBuilder("bash", "-n").start()
                proc.outputStream.bufferedWriter().use { it.write(template.content) }
                val stderr = proc.errorStream.bufferedReader().readText()
                val exit = proc.waitFor()
                assertEquals("bash -n syntax check failed for $path: $stderr", 0, exit)
            }
        }

        val devcontainerJson = files.getValue(".devcontainer/devcontainer.json").content
        assertTrue(devcontainerJson.contains("\"dockerfile\": \"Dockerfile\""))
        assertTrue(devcontainerJson.contains("\"remoteUser\": \"vscode\""))
        assertTrue(devcontainerJson.contains("ghcr.io/devcontainers/features/sshd:1"))
        assertTrue(devcontainerJson.contains("ghcr.io/devcontainers/features/github-cli:1"))
        assertTrue(devcontainerJson.contains("ghcr.io/devcontainers/features/node:1"))
        assertTrue(devcontainerJson.contains("bash .devcontainer/boot.sh"))
        assertTrue(!devcontainerJson.contains("postCreateCommand"))
        assertTrue(!devcontainerJson.contains(".persist/sync.sh"))

        val config = files.getValue(".devcontainer/.persist-config").content
        assertTrue(config.contains("PERSIST_REPO_PRIVATE=false"))
        assertTrue(config.contains("PERSIST_INTERVAL_SEC=300"))

        val bootSh = files.getValue(".devcontainer/boot.sh").content
        assertTrue("boot.sh must NEVER touch sshd_config or launch sshd", !bootSh.contains("sshd_config") && !bootSh.contains("/usr/sbin/sshd"))
        assertTrue("boot.sh must resolve vscode before codespace and configure credential helper cleanly",
            bootSh.contains("vscode codespace node") &&
                bootSh.contains("git-cred-helper.sh") &&
                bootSh.contains("credential.helper") &&
                bootSh.contains("CODESPACE_GIT_TOKEN"))
        assertTrue("boot.sh must retire legacy setup-ssh.sh & post-start.sh", bootSh.contains("setup-ssh.sh") && bootSh.contains("post-start.sh") && bootSh.contains(".persist/sync.sh"))
        assertTrue("boot.sh must detach restore and post-start backup",
            bootSh.contains("nohup bash") && bootSh.contains("restore.sh") && bootSh.contains("--reason=post-start") && bootSh.contains("/tmp/codespace-persist.log"))
        assertTrue("boot.sh must wire .bashrc, .profile, and .zshrc",
            bootSh.contains(".bashrc") && bootSh.contains(".profile") && bootSh.contains(".zshrc") && bootSh.contains("CODESPACE_PERSIST_REPO_ROOT"))
        assertTrue("boot.sh must start single daemon PID", bootSh.contains("/tmp/codespace-persist-daemon.pid") && bootSh.contains("auto-backup-loop.sh"))

        val backupSh = files.getValue(".devcontainer/backup.sh").content
        assertTrue("Never hardcode custom usernames", !backupSh.contains("Tnayem48"))
        assertTrue("Expected /tmp/persist-backup.lock", backupSh.contains("/tmp/persist-backup.lock") && backupSh.contains("flock -n"))
        assertTrue("Expected SQLite safe backup + integrity check", backupSh.contains("sqlite3") && backupSh.contains(".backup") && backupSh.contains("PRAGMA integrity_check"))
        assertTrue("Must NOT exclude node_modules globally in HOME so npm CLIs survive",
            !backupSh.contains("\nnode_modules\n") && !backupSh.contains("\n*/node_modules\n"))
        assertTrue("Expected home.tar.gz and root.tar.gz packaging",
            backupSh.contains("home.tar.gz") && backupSh.contains("root.tar.gz") && backupSh.contains("EXCLUDES_FILE") && backupSh.contains(".npm/_cacache"))
        assertTrue("Expected .container-restored excluded from snapshots", backupSh.contains(".config/codespace-persist/.container-restored"))
        assertTrue("Expected diff-aware tree digest to avoid no-op commits",
            backupSh.contains(".last-tree-digest") && backupSh.contains("NEEDS_SNAPSHOT") && backupSh.contains("GZIP=-n"))
        assertTrue("Never run project-wide git add -A or mutate user real index with git reset",
            !backupSh.contains("git add -A") && !backupSh.contains("git reset -q HEAD -- .persist") && !backupSh.contains("git status --porcelain --untracked-files=no"))
        assertTrue("Expected isolated git worktree + GIT_INDEX_FILE commit & refs/persist/latest push with non-interactive token auth",
            backupSh.contains("worktree add --detach --no-checkout") &&
                backupSh.contains("GIT_INDEX_FILE=") &&
                backupSh.contains("commit-tree") &&
                backupSh.contains("-c credential.helper=") &&
                backupSh.contains("CODESPACE_GIT_TOKEN") &&
                backupSh.contains("refs/persist/latest") &&
                backupSh.contains("refs/heads/\$TARGET_BRANCH") &&
                backupSh.contains("timeout 25 git"))
        assertTrue("Expected CLI package manifest tracking", backupSh.contains("cli-packages.txt"))
        assertTrue("Expected OpenCode DB inclusion", backupSh.contains("opencode.db"))
        assertTrue("Expected AES-256-CBC PBKDF2 secret encryption",
            backupSh.contains("openssl enc -aes-256-cbc -pbkdf2") && backupSh.contains("secrets.enc"))

        val restoreSh = files.getValue(".devcontainer/restore.sh").content
        assertTrue("Never hardcode custom usernames", !restoreSh.contains("Tnayem48"))
        assertTrue("restore.sh must NEVER touch sshd_config or run setup-ssh.sh", !restoreSh.contains("sshd_config") && !restoreSh.contains("setup-ssh.sh"))
        assertTrue("restore.sh must use /run tmpfs boot marker instead of /proc/1", !restoreSh.contains("/proc/1") && restoreSh.contains("/run/codespace-persist"))
        assertTrue("Expected dynamic /home/vscode fallback", restoreSh.contains("/home/vscode"))
        assertTrue("Expected flock -w 8 synchronization", restoreSh.contains("flock -w 8 9"))
        assertTrue("Expected IS_FRESH_BOOT shell dotfile restore", restoreSh.contains("IS_FRESH_BOOT") && restoreSh.contains(".zshrc"))
        assertTrue("Expected per-container restore marker for unconditional long-gap restores",
            restoreSh.contains(".container-restored") && restoreSh.contains("OVERWRITE_OLDER"))
        assertTrue("Expected home.tar.gz prioritized before legacy core.tar.gz & .persist/home fallback, plus root.tar.gz restore",
            restoreSh.indexOf("home.tar.gz") < restoreSh.indexOf("core.tar.gz") &&
                restoreSh.indexOf("core.tar.gz") < restoreSh.indexOf("SRC_HOME=\"\$PERSIST_HOME\"") &&
                restoreSh.contains("root.tar.gz"))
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
        assertTrue("Expected non-destructive --update merge", restoreSh.contains("--update"))

        val shellHook = files.getValue(".devcontainer/shell-hook.sh").content
        assertTrue("Never attach auto-backup to PROMPT_COMMAND", !shellHook.contains("PROMPT_COMMAND"))
        assertTrue("shell-hook.sh must use /run boot marker instead of /proc/1", !shellHook.contains("/proc/1") && shellHook.contains("/run/codespace-persist"))
        assertTrue("Expected EXIT SIGHUP trap with non-blocking nohup backup",
            shellHook.contains("EXIT SIGHUP") && shellHook.contains("nohup bash"))
        assertTrue("Expected persist-backup, persist-restore, and persist-status helpers",
            shellHook.contains("persist-backup()") && shellHook.contains("persist-restore()") && shellHook.contains("persist-status()"))
        assertTrue("Expected CLI PATH exports in shell hook",
            shellHook.contains(".nvm/versions/node") && shellHook.contains(".cargo/bin"))

        val loopSh = files.getValue(".devcontainer/auto-backup-loop.sh").content
        assertTrue("Expected 5-minute default loop", loopSh.contains("INTERVAL=300"))

        val gitignore = files.getValue(".persist/.gitignore").content
        assertTrue(".last-tree-digest must NOT be gitignored so change detection survives rebuilds",
            gitignore.contains(".tmp/") && !gitignore.contains(".last-tree-digest") && gitignore.contains("raw-secrets/") && gitignore.contains("sync.log"))

        val fallback = TerminalCommandHelper.buildFallbackBackupRestoreSnippet("/workspaces/demo")
        assertTrue(!fallback.contains("/proc/1") && fallback.contains("/run/codespace-persist") && fallback.contains("home.tar.gz") && fallback.contains("config/opencode") && fallback.contains("opencode-backup"))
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
        assertEquals("export PATH=\"\$HOME/.opencode/bin:\$HOME/.local/bin:\$HOME/.npm-global/bin:\$HOME/.bun/bin:\$PATH\"; opencode", openCodeCmd)
        assertTrue(!openCodeCmd.contains("curl ") && !openCodeCmd.contains("apk add") && !openCodeCmd.contains("restore.sh"))

        val codexCmd = TerminalCommandHelper.buildAgentLaunchCommand("codex", ws)
        assertEquals("export PATH=\"\$HOME/.npm-global/bin:\$HOME/.local/bin:\$HOME/.bun/bin:\$PATH\"; codex", codexCmd)

        val claudeCmd = TerminalCommandHelper.buildAgentLaunchCommand("claude", ws)
        assertEquals("export PATH=\"\$HOME/.npm-global/bin:\$HOME/.local/bin:\$HOME/.bun/bin:\$PATH\"; claude", claudeCmd)

        val geminiCmd = TerminalCommandHelper.buildAgentLaunchCommand("gemini", ws)
        assertEquals("export PATH=\"\$HOME/.npm-global/bin:\$HOME/.local/bin:\$HOME/.bun/bin:\$PATH\"; gemini", geminiCmd)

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

    @Test
    fun libsodiumSealedBoxEncryptsDecryptsAndRejectsTampering() {
        val recipientSk = ByteArray(32) { i -> (i + 1).toByte() }
        val recipientPk = ByteArray(32)
        org.bouncycastle.math.ec.rfc7748.X25519.generatePublicKey(recipientSk, 0, recipientPk, 0)

        val ephemeralSk = ByteArray(32) { i -> (0xA0 + i).toByte() }
        val plaintext = "ghp_superSecretTokenValue_1234567890".toByteArray(Charsets.UTF_8)

        val sealed = gh.codespace.ssh.network.GitHubCodespacesClient.sealBoxBytes(
            recipientPublicKey = recipientPk,
            plaintext = plaintext,
            ephemeralPrivateKeyOverride = ephemeralSk
        )
        // libsodium crypto_box_seal adds 32-byte epk + 16-byte Poly1305 MAC = 48 bytes overhead
        assertEquals(48 + plaintext.size, sealed.size)

        // Deterministic check with fixed ephemeral key
        val sealedAgain = gh.codespace.ssh.network.GitHubCodespacesClient.sealBoxBytes(
            recipientPublicKey = recipientPk,
            plaintext = plaintext,
            ephemeralPrivateKeyOverride = ephemeralSk
        )
        assertTrue(sealed.contentEquals(sealedAgain))

        val unsealed = gh.codespace.ssh.network.GitHubCodespacesClient.unsealBoxBytes(
            recipientPrivateKey = recipientSk,
            recipientPublicKey = recipientPk,
            sealedBox = sealed
        )
        assertTrue(plaintext.contentEquals(unsealed))

        // Base64 public key helper check
        val pkB64 = java.util.Base64.getEncoder().encodeToString(recipientPk)
        val sealedB64 = gh.codespace.ssh.network.GitHubCodespacesClient.sealSecretForGitHub(pkB64, "my-persist-passkey")
        val unsealedText = gh.codespace.ssh.network.GitHubCodespacesClient.unsealBoxBytes(
            recipientPrivateKey = recipientSk,
            recipientPublicKey = recipientPk,
            sealedBox = java.util.Base64.getDecoder().decode(sealedB64)
        ).toString(Charsets.UTF_8)
        assertEquals("my-persist-passkey", unsealedText)

        // Flipping a byte in MAC or ciphertext must fail Poly1305 verification
        val tampered = sealed.copyOf().apply { this[40] = (this[40].toInt() xor 0xFF).toByte() }
        var rejected = false
        try {
            gh.codespace.ssh.network.GitHubCodespacesClient.unsealBoxBytes(recipientSk, recipientPk, tampered)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("Tampered sealed box must be rejected", rejected)
    }

    @Test
    fun redactSensitiveMasksTokensAndPasskeys() {
        val raw = "curl -H 'Authorization: Bearer secret_bearer_999' https://x-access-token:ghp_AbCdEfGhIjKlMnOpQrStUvWxYz123456@github.com " +
            "pat=github_pat_11AAAAA_secret9876543210 " +
            "CODESPACE_PERSIST_KEY=my-ultra-passphrase " +
            "custom=myCustomSecretValue42"

        val redacted = gh.codespace.ssh.network.GitHubCodespacesClient.redactSensitive(
            raw,
            "myCustomSecretValue42",
            "my-ultra-passphrase"
        )

        assertTrue(!redacted.contains("secret_bearer_999"))
        assertTrue(!redacted.contains("ghp_AbCdEfGhIjKlMnOpQrStUvWxYz123456"))
        assertTrue(!redacted.contains("github_pat_11AAAAA_secret9876543210"))
        assertTrue(!redacted.contains("my-ultra-passphrase"))
        assertTrue(!redacted.contains("myCustomSecretValue42"))
        assertTrue(redacted.contains("Authorization: Bearer ***"))
        assertTrue(redacted.contains("x-access-token:***"))
        assertTrue(redacted.contains("github_pat_***"))
        assertTrue(redacted.contains("CODESPACE_PERSIST_KEY=***"))
    }
}

