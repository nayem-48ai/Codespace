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
    fun mergeDevcontainerJsonIsIdempotent() {
        val first = CodespacePersistenceTemplates.mergeDevcontainerJson(null)
        val second = CodespacePersistenceTemplates.mergeDevcontainerJson(first)
        assertEquals(first, second)
    }

    @Test
    fun buildTemplateFilesCoversAgentsAtomicSyncAndPublicSecretProtection() {
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = null,
            isPrivateRepo = false
        ).associateBy { it.path }

        val config = files.getValue(".devcontainer/.persist-config").content
        assertTrue(config.contains("PERSIST_REPO_PRIVATE=false"))

        val backupSh = files.getValue(".devcontainer/backup.sh").content
        assertTrue("Expected flock lock", backupSh.contains("flock -n"))
        assertTrue("Expected SQLite safe backup", backupSh.contains("sqlite3") && backupSh.contains(".backup"))
        assertTrue("Expected OpenCode DB and configs", backupSh.contains("opencode.db") && backupSh.contains(".config/opencode"))
        assertTrue("Expected Codex, Gemini, Claude, gh coverage",
            backupSh.contains(".codex") && backupSh.contains(".gemini") && backupSh.contains(".claude") && backupSh.contains(".config/gh"))
        assertTrue("Expected atomic tar verification", backupSh.contains("tar -tzf") && backupSh.contains("mv -f"))
        assertTrue("Expected AES-256-CBC PBKDF2 secret encryption",
            backupSh.contains("openssl enc -aes-256-cbc -pbkdf2") && backupSh.contains("secrets.enc"))

        val restoreSh = files.getValue(".devcontainer/restore.sh").content
        assertTrue("Expected SHA-256 verification before restore", restoreSh.contains("sha256sum") && restoreSh.contains("tar -tzf"))
        assertTrue("Expected secret key chmod 600 enforcement", restoreSh.contains("chmod 600"))

        val gitignore = files.getValue(".persist/.gitignore").content
        assertTrue(gitignore.contains(".tmp/") && gitignore.contains("raw-secrets/"))
    }
}
