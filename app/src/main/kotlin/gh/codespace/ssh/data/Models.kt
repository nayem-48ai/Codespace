package gh.codespace.ssh.data

import android.net.Uri

enum class CodespaceState(val label: String) {
    AVAILABLE("Available"),
    STARTING("Starting"),
    SHUTDOWN("Shutdown"),
    STOPPING("Stopping"),
    REBUILDING("Rebuilding"),
    UNKNOWN("Unknown");

    companion object {
        fun fromApi(raw: String?): CodespaceState = when (raw?.trim()?.lowercase()) {
            "available" -> AVAILABLE
            "starting", "queued", "provisioning", "awaiting", "creating", "updating" -> STARTING
            "shutdown" -> SHUTDOWN
            "stopping", "shuttingdown", "shutting_down", "shutting down", "exporting" -> STOPPING
            "rebuilding", "restarting" -> REBUILDING
            else -> UNKNOWN
        }
    }
}

data class GitHubUser(
    val login: String,
    val name: String,
    val avatarUrl: String
)

data class RepoSummary(
    val fullName: String,
    val defaultBranch: String,
    val isPrivate: Boolean,
    val description: String
)

data class PersistenceInjectSummary(
    val repoFullName: String,
    val branch: String,
    val isPrivate: Boolean,
    val filesUpdated: Int,
    val totalFiles: Int = filesUpdated,
    val writtenPaths: List<String> = emptyList(),
    val verifiedPaths: List<String> = emptyList(),
    val commitSha: String? = null
)

data class CodespaceMachine(
    val name: String,
    val displayName: String,
    val operatingSystem: String = "linux",
    val cpus: Int = 2,
    val memoryGb: Int = 4,
    val storageGb: Int = 32,
    val prebuildAvailability: String = "none"
)

data class DevcontainerConfigOption(
    val path: String,
    val name: String,
    val displayName: String
)

data class CodespaceInfo(
    val id: Long,
    val name: String,
    val displayName: String,
    val repoFullName: String,
    val branch: String,
    val state: CodespaceState,
    val machineName: String,
    val cpus: Int,
    val memoryGb: Int,
    val storageGb: Int,
    val webUrl: String,
    val idleTimeoutMinutes: Int,
    val lastUsedAt: String,
    val repoPrivate: Boolean = true,
    val rawState: String = state.label,
    val machineCode: String = ""
) {
    val repoShortName: String
        get() = repoFullName.substringAfterLast('/').ifBlank { name }
}

data class SshProfile(
    val alias: String = "cs",
    val host: String = "127.0.0.1",
    val port: Int = 2222,
    val username: String = "codespace",
    val remoteBasePath: String = "/workspaces",
    val keyDisplayName: String = "codespaces.auto",
    val privateKeyPem: String = "",
    val passphrase: String = "",
    val password: String = ""
)

data class RemoteEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val permissions: String,
    val modifiedEpochSec: Long
)

data class LocalDocumentItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val isDirectory: Boolean
)

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD
}

enum class TransferStatus {
    IN_PROGRESS,
    COMPLETED,
    FAILED
}

data class TransferRecord(
    val id: String,
    val fileName: String,
    val remotePath: String,
    val direction: TransferDirection,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val status: TransferStatus,
    val detail: String = ""
)
