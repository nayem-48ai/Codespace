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
    fun mergeDevcontainerJsonUsesDockerfileAndIsIdempotent() {
        val first = CodespacePersistenceTemplates.mergeDevcontainerJson(null)
        val obj = Json.parseToJsonElement(first).jsonObject
        assertEquals("Dockerfile", obj["build"]?.jsonObject?.get("dockerfile")?.jsonPrimitive?.content)
        val second = CodespacePersistenceTemplates.mergeDevcontainerJson(first)
        assertEquals(first, second)
    }

    @Test
    fun buildTemplateFilesCoversDockerfileAgentsAtomicRsyncAndHooks() {
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = null,
            isPrivateRepo = false
        ).associateBy { it.path }

        val dockerfile = files.getValue(".devcontainer/Dockerfile").content
        assertTrue(dockerfile.contains("openssh-server") && dockerfile.contains("rsync") && dockerfile.contains("sqlite3"))
        assertTrue(dockerfile.contains("jq") && dockerfile.contains("tmux") && dockerfile.contains("nodejs"))

        val config = files.getValue(".devcontainer/.persist-config").content
        assertTrue(config.contains("PERSIST_REPO_PRIVATE=false"))
        assertTrue(config.contains("PERSIST_INTERVAL_SEC=180"))

        val backupSh = files.getValue(".devcontainer/backup.sh").content
        assertTrue("Expected /tmp/persist-backup.lock", backupSh.contains("/tmp/persist-backup.lock") && backupSh.contains("flock -n"))
        assertTrue("Expected SQLite safe backup + integrity check", backupSh.contains("sqlite3") && backupSh.contains(".backup") && backupSh.contains("PRAGMA integrity_check"))
        assertTrue("Expected atomic rsync staging", backupSh.contains("rsync -a --delete"))
        assertTrue("Expected OpenCode DB, shell, skills and configs", backupSh.contains("opencode.db") && backupSh.contains(".config/opencode") && backupSh.contains("shell"))
        assertTrue("Expected Codex, Gemini, Claude, gh coverage",
            backupSh.contains(".codex") && backupSh.contains(".gemini") && backupSh.contains(".claude") && backupSh.contains(".config/gh"))
        assertTrue("Expected AES-256-CBC PBKDF2 secret encryption",
            backupSh.contains("openssl enc -aes-256-cbc -pbkdf2") && backupSh.contains("secrets.enc"))

        val setupSshSh = files.getValue(".devcontainer/setup-ssh.sh").content
        assertTrue("Expected ssh dir chmod and sshd start", setupSshSh.contains("authorized_keys") && setupSshSh.contains("sshd"))
        assertTrue("Expected StrictModes HOME chmod go-w", setupSshSh.contains("chmod go-w \"\$HOME\""))
        assertTrue("Expected 0700 and 0600 permissions", setupSshSh.contains("chmod 700 \"\$HOME/.ssh\"") && setupSshSh.contains("chmod 600 \"\$HOME/.ssh/authorized_keys\""))
        assertTrue("Expected GitHub /user/keys sync", setupSshSh.contains("/user/keys"))
        assertTrue("Expected Dockerfile sshd_config PubkeyAuthentication", dockerfile.contains("PubkeyAuthentication yes"))

        val requiredPaths = listOf(
            ".devcontainer/devcontainer.json",
            ".devcontainer/Dockerfile",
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
        assertEquals(11, files.size)
        requiredPaths.forEach { path ->
            val template = files[path]
            assertTrue("Missing non-blank template $path", template != null && template.content.isNotBlank())
        }

        val postStartSh = files.getValue(".devcontainer/post-start.sh").content
        assertTrue("Expected synchronous setup-ssh call", postStartSh.contains("setup-ssh.sh"))
        assertTrue("Expected detached non-blocking restore", postStartSh.contains("nohup bash") && postStartSh.contains("persist-boot.log"))
        assertTrue("Expected non-interactive git credential helper in post-start.sh",
            postStartSh.contains("GIT_TERMINAL_PROMPT=0") && postStartSh.contains("x-access-token") && postStartSh.contains("GITHUB_TOKEN"))

        assertTrue("Expected timeout-guarded git sync", backupSh.contains("timeout 25 git"))
        assertTrue("Expected non-interactive git credential helper in backup.sh",
            backupSh.contains("GIT_TERMINAL_PROMPT=0") && backupSh.contains("x-access-token") && backupSh.contains("GITHUB_TOKEN"))

        val restoreSh = files.getValue(".devcontainer/restore.sh").content
        assertTrue("Expected immediate ssh setup call", restoreSh.contains("setup-ssh.sh"))
        assertTrue("Expected StrictModes HOME chmod go-w on restore", restoreSh.contains("chmod go-w \"\$HOME\""))
        assertTrue("Expected WAL/SHM cleanup on restore", restoreSh.contains("opencode.db-wal"))
        assertTrue("Expected secret key chmod 600 enforcement", restoreSh.contains("chmod 600"))

        val shellHook = files.getValue(".devcontainer/shell-hook.sh").content
        assertTrue("Expected PROMPT_COMMAND and EXIT SIGHUP traps", shellHook.contains("PROMPT_COMMAND") && shellHook.contains("EXIT SIGHUP"))

        val loopSh = files.getValue(".devcontainer/auto-backup-loop.sh").content
        assertTrue("Expected 3-minute default loop", loopSh.contains("INTERVAL=180"))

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
            filesUpdated = 11,
            totalFiles = 11,
            writtenPaths = listOf(".devcontainer/devcontainer.json"),
            verifiedPaths = listOf(".devcontainer/devcontainer.json"),
            commitSha = "abc1234"
        )
        assertEquals(11, summary.totalFiles)
        assertEquals(11, summary.filesUpdated)
        assertEquals("abc1234", summary.commitSha)
    }
}
