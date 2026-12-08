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

        val restoreSh = files.getValue(".devcontainer/restore.sh").content
        assertTrue("Expected immediate authorized_keys & sshd start", restoreSh.contains("authorized_keys") && restoreSh.contains("sshd"))
        assertTrue("Expected WAL/SHM cleanup on restore", restoreSh.contains("opencode.db-wal"))
        assertTrue("Expected secret key chmod 600 enforcement", restoreSh.contains("chmod 600"))

        val shellHook = files.getValue(".devcontainer/shell-hook.sh").content
        assertTrue("Expected PROMPT_COMMAND and EXIT SIGHUP traps", shellHook.contains("PROMPT_COMMAND") && shellHook.contains("EXIT SIGHUP"))

        val loopSh = files.getValue(".devcontainer/auto-backup-loop.sh").content
        assertTrue("Expected 3-minute default loop", loopSh.contains("INTERVAL=180"))

        val gitignore = files.getValue(".persist/.gitignore").content
        assertTrue(gitignore.contains(".tmp/") && gitignore.contains("raw-secrets/"))
    }
}
