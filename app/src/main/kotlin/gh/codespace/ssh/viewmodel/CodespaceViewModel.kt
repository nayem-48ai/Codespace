package gh.codespace.ssh.viewmodel

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import gh.codespace.ssh.bootstrap.BootstrapManager
import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.data.GitHubUser
import gh.codespace.ssh.data.LocalDocumentItem
import gh.codespace.ssh.data.RemoteEntry
import gh.codespace.ssh.data.RepoSummary
import gh.codespace.ssh.data.SecureCredentialStore
import gh.codespace.ssh.data.TransferDirection
import gh.codespace.ssh.data.TransferRecord
import gh.codespace.ssh.data.TransferStatus
import gh.codespace.ssh.network.ApiResult
import gh.codespace.ssh.network.DeviceCodeResponse
import gh.codespace.ssh.network.GitHubCodespacesClient
import gh.codespace.ssh.network.TokenPollResult
import gh.codespace.ssh.persistence.CodespacePersistenceTemplates
import gh.codespace.ssh.ssh.CodespaceKeepAliveService
import gh.codespace.ssh.ssh.InternalTunnelManager
import gh.codespace.ssh.ssh.SshBridgeManager
import gh.codespace.ssh.ssh.TerminalEmulator
import gh.codespace.ssh.ssh.TerminalSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class BootstrapUiState(
    val isComplete: Boolean = false,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val stepTitle: String = "Preparing Environment",
    val detail: String = "Initializing...",
    val ghVersion: String = "",
    val error: String? = null
)

data class AuthUiState(
    val isSignedIn: Boolean = false,
    val token: String = "",
    val user: GitHubUser? = null,
    val isSigningIn: Boolean = false,
    val deviceCode: DeviceCodeResponse? = null,
    val authError: String? = null,
    val sshKeyUploaded: Boolean = false
)

data class SessionTabSummary(
    val codespaceName: String,
    val displayName: String,
    val repoShortName: String,
    val remoteUsername: String,
    val isConnected: Boolean,
    val isConnecting: Boolean,
    val isPtyRunning: Boolean,
    val statusDetail: String
)

data class CodespaceUiState(
    val bootstrap: BootstrapUiState = BootstrapUiState(),
    val auth: AuthUiState = AuthUiState(),
    val codespaces: List<CodespaceInfo> = emptyList(),
    val isLoadingCodespaces: Boolean = false,
    val repositories: List<RepoSummary> = emptyList(),
    val isLoadingRepos: Boolean = false,
    val isCreatingCodespace: Boolean = false,
    val isPersistSyncing: Boolean = false,
    val persistStatusMessage: String = "",
    val sessionTabs: List<SessionTabSummary> = emptyList(),
    val activeSessionName: String? = null,
    val remotePath: String = "/workspaces",
    val remoteHomePath: String = "/home/codespace",
    val remoteWorkspacePath: String = "/workspaces",
    val remoteEntries: List<RemoteEntry> = emptyList(),
    val isLoadingRemoteFiles: Boolean = false,
    val localFolderUri: String = "",
    val localFolderName: String = "No Android folder selected",
    val localItems: List<LocalDocumentItem> = emptyList(),
    val transfers: List<TransferRecord> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val statusBanner: String? = null,
    val errorBanner: String? = null
) {
    val activeSession: SessionTabSummary?
        get() = sessionTabs.firstOrNull { it.codespaceName == activeSessionName }
}

private class ManagedSession(
    var codespace: CodespaceInfo,
    val sshBridge: SshBridgeManager = SshBridgeManager(),
    val emulator: TerminalEmulator = TerminalEmulator(initialCols = 84, initialRows = 34)
) {
    var remoteUsername: String = "codespace"
    var remoteHomePath: String = "/home/codespace"
    var remoteWorkspacePath: String = "/workspaces/${codespace.repoShortName}"
    var currentRemotePath: String = remoteWorkspacePath
    var remoteEntries: List<RemoteEntry> = emptyList()
    var ptyWidthPx: Int = 0
    var ptyHeightPx: Int = 0
    var shellGeneration: Long = 0L
    var isConnected: Boolean = false
    var isConnecting: Boolean = false
    var isPtyRunning: Boolean = false
    var statusDetail: String = "Idle"
}

class CodespaceViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val store = SecureCredentialStore(appContext)
    private val bootstrapManager = BootstrapManager(appContext)
    private val tunnelManager = InternalTunnelManager(bootstrapManager)

    private val sessions = ConcurrentHashMap<String, ManagedSession>()
    private val sessionOrder = mutableListOf<String>()
    private var devicePollJob: Job? = null

    private val emptySnapshot = TerminalEmulator(initialCols = 84, initialRows = 34).snapshot()
    private val _terminalSnapshot = MutableStateFlow(emptySnapshot)
    val terminalSnapshot: StateFlow<TerminalSnapshot> = _terminalSnapshot.asStateFlow()

    private val _uiState = MutableStateFlow(CodespaceUiState())
    val uiState: StateFlow<CodespaceUiState> = _uiState.asStateFlow()

    init {
        val savedToken = store.getGitHubToken()
        val cachedUser = store.getCachedUser()
        val savedTreeUri = store.getLocalFolderUri()

        _uiState.update {
            it.copy(
                auth = AuthUiState(
                    isSignedIn = savedToken.isNotBlank(),
                    token = savedToken,
                    user = cachedUser
                ),
                localFolderUri = savedTreeUri
            )
        }

        if (savedTreeUri.isNotBlank()) {
            loadLocalFolder(Uri.parse(savedTreeUri))
        }

        runBootstrapAndRestore(forceReinstall = false)
    }

    override fun onCleared() {
        devicePollJob?.cancel()
        val list = sessions.values.toList()
        sessions.clear()
        CodespaceKeepAliveService.sync(appContext, 0, "")
        list.forEach { session ->
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                session.sshBridge.disconnect()
            }
        }
        tunnelManager.shutdownProxy()
        super.onCleared()
    }

    fun clearBanners() {
        _uiState.update { it.copy(statusBanner = null, errorBanner = null) }
    }

    fun runBootstrapAndRestore(forceReinstall: Boolean = false) {
        viewModelScope.launch {
            if (!forceReinstall && bootstrapManager.isReady()) {
                _uiState.update {
                    it.copy(
                        bootstrap = BootstrapUiState(
                            isComplete = true,
                            isRunning = false,
                            progress = 1f,
                            stepTitle = "Environment Ready",
                            detail = "GitHub CLI & Ed25519 SSH ready",
                            ghVersion = "gh ready"
                        )
                    )
                }
                onBootstrapFinished()
                return@launch
            }

            _uiState.update {
                it.copy(
                    bootstrap = BootstrapUiState(
                        isComplete = false,
                        isRunning = true,
                        progress = 0.05f,
                        stepTitle = "Setting up GitHub & SSH environment...",
                        detail = "Initializing private runtime...",
                        error = null
                    )
                )
            }

            val res = bootstrapManager.ensureBootstrapped(forceReinstall) { prog ->
                _uiState.update {
                    it.copy(
                        bootstrap = BootstrapUiState(
                            isComplete = false,
                            isRunning = true,
                            progress = prog.progress,
                            stepTitle = prog.stepTitle,
                            detail = prog.detail,
                            ghVersion = prog.ghVersion,
                            error = null
                        )
                    )
                }
            }

            res.onSuccess { version ->
                appendDiag("Bootstrap ready: $version")
                _uiState.update {
                    it.copy(
                        bootstrap = BootstrapUiState(
                            isComplete = true,
                            isRunning = false,
                            progress = 1f,
                            stepTitle = "Environment Ready",
                            detail = version,
                            ghVersion = version,
                            error = null
                        )
                    )
                }
                onBootstrapFinished()
            }.onFailure { err ->
                val detailedError = err.message?.takeIf { it.isNotBlank() }
                    ?: err.cause?.message?.takeIf { it.isNotBlank() }
                    ?: "${err::class.java.simpleName}: Failed to initialize GitHub & SSH environment"
                appendDiag("Bootstrap failed: $detailedError")
                _uiState.update {
                    it.copy(
                        bootstrap = it.bootstrap.copy(
                            isComplete = false,
                            isRunning = false,
                            error = detailedError
                        )
                    )
                }
            }
        }
    }

    private fun onBootstrapFinished() {
        val token = _uiState.value.auth.token
        if (token.isNotBlank()) {
            val user = _uiState.value.auth.user?.login ?: "github"
            bootstrapManager.writeGhHostsYml(token, user)
            syncGitHubAccount(token, silent = true)
        }
    }

    // -------------------------------------------------------------------------
    // One-Step GitHub Sign-In (Device Flow OAuth + Optional PAT)
    // -------------------------------------------------------------------------

    fun startDeviceFlowLogin() {
        devicePollJob?.cancel()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    auth = it.auth.copy(isSigningIn = true, authError = null, deviceCode = null)
                )
            }
            when (val res = GitHubCodespacesClient.startDeviceFlow()) {
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            auth = it.auth.copy(
                                isSigningIn = false,
                                authError = res.message
                            )
                        )
                    }
                }
                is ApiResult.Success -> {
                    val codeResp = res.data
                    _uiState.update {
                        it.copy(
                            auth = it.auth.copy(
                                isSigningIn = true,
                                deviceCode = codeResp,
                                authError = null
                            )
                        )
                    }
                    beginDeviceTokenPolling(codeResp)
                }
            }
        }
    }

    fun cancelDeviceFlow() {
        devicePollJob?.cancel()
        _uiState.update {
            it.copy(auth = it.auth.copy(isSigningIn = false, deviceCode = null, authError = null))
        }
    }

    private fun beginDeviceTokenPolling(codeResp: DeviceCodeResponse) {
        devicePollJob = viewModelScope.launch {
            var intervalSec = codeResp.intervalSeconds.coerceAtLeast(5)
            val deadlineMs = System.currentTimeMillis() + (codeResp.expiresInSeconds * 1000L)

            while (isActive && System.currentTimeMillis() < deadlineMs) {
                delay(intervalSec * 1000L)
                when (val poll = GitHubCodespacesClient.pollDeviceAccessToken(codeResp.deviceCode)) {
                    is TokenPollResult.Pending -> Unit
                    is TokenPollResult.SlowDown -> intervalSec += poll.extraSeconds
                    is TokenPollResult.Failed -> {
                        _uiState.update {
                            it.copy(
                                auth = it.auth.copy(
                                    isSigningIn = false,
                                    deviceCode = null,
                                    authError = poll.message
                                )
                            )
                        }
                        break
                    }
                    is TokenPollResult.Authorized -> {
                        completeSignInWithToken(poll.accessToken)
                        break
                    }
                }
            }
        }
    }

    fun signInWithPersonalToken(rawToken: String) {
        val cleaned = rawToken.trim()
        if (cleaned.isBlank()) {
            _uiState.update {
                it.copy(auth = it.auth.copy(authError = "Please paste a GitHub token with 'codespace' scope."))
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(auth = it.auth.copy(isSigningIn = true, authError = null)) }
            completeSignInWithToken(cleaned)
        }
    }

    private suspend fun completeSignInWithToken(token: String) {
        when (val userRes = GitHubCodespacesClient.fetchUser(token)) {
            is ApiResult.Error -> {
                _uiState.update {
                    it.copy(
                        auth = it.auth.copy(
                            isSigningIn = false,
                            authError = "Invalid GitHub credentials: ${userRes.message}"
                        )
                    )
                }
            }
            is ApiResult.Success -> {
                val user = userRes.data
                store.saveGitHubToken(token)
                store.saveUser(user)
                bootstrapManager.writeGhHostsYml(token, user.login)

                val pubKey = bootstrapManager.readPublicKey()
                val keyRes = GitHubCodespacesClient.ensurePublicKeyRegistered(
                    token = token,
                    publicKeyLine = pubKey,
                    title = "Codespace Android (${android.os.Build.MODEL})"
                )
                val keyOk = keyRes is ApiResult.Success
                appendDiag("Signed in as @${user.login}; SSH key sync: $keyOk")

                _uiState.update {
                    it.copy(
                        auth = AuthUiState(
                            isSignedIn = true,
                            token = token,
                            user = user,
                            isSigningIn = false,
                            deviceCode = null,
                            authError = null,
                            sshKeyUploaded = keyOk
                        ),
                        statusBanner = "Signed in as @${user.login}"
                    )
                }
                refreshCodespaces()
            }
        }
    }

    private fun syncGitHubAccount(token: String, silent: Boolean) {
        viewModelScope.launch {
            when (val userRes = GitHubCodespacesClient.fetchUser(token)) {
                is ApiResult.Success -> {
                    val user = userRes.data
                    store.saveUser(user)
                    bootstrapManager.writeGhHostsYml(token, user.login)

                    val pubKey = bootstrapManager.readPublicKey()
                    val keyRes = GitHubCodespacesClient.ensurePublicKeyRegistered(
                        token = token,
                        publicKeyLine = pubKey,
                        title = "Codespace Android (${android.os.Build.MODEL})"
                    )
                    _uiState.update {
                        it.copy(
                            auth = it.auth.copy(
                                user = user,
                                isSignedIn = true,
                                sshKeyUploaded = keyRes is ApiResult.Success
                            )
                        )
                    }
                    refreshCodespaces()
                }
                is ApiResult.Error -> {
                    if (userRes.code == 401) {
                        signOut("GitHub session expired. Please sign in again.")
                    } else if (!silent) {
                        _uiState.update { it.copy(errorBanner = userRes.message) }
                    }
                }
            }
        }
    }

    fun signOut(reason: String? = null) {
        devicePollJob?.cancel()
        val existing = sessions.values.toList()
        sessions.clear()
        synchronized(sessionOrder) { sessionOrder.clear() }
        CodespaceKeepAliveService.sync(appContext, 0, "")
        viewModelScope.launch {
            existing.forEach { it.sshBridge.disconnect() }
        }
        store.clearAuth()
        bootstrapManager.clearGhHostsYml()
        _terminalSnapshot.value = emptySnapshot
        _uiState.update {
            it.copy(
                auth = AuthUiState(isSignedIn = false),
                codespaces = emptyList(),
                repositories = emptyList(),
                sessionTabs = emptyList(),
                activeSessionName = null,
                remoteEntries = emptyList(),
                statusBanner = reason ?: "Signed out of GitHub"
            )
        }
    }

    // -------------------------------------------------------------------------
    // Codespaces Inventory & Lifecycle
    // -------------------------------------------------------------------------

    fun refreshCodespaces() {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCodespaces = true) }
            when (val res = GitHubCodespacesClient.listCodespaces(token)) {
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(isLoadingCodespaces = false, errorBanner = res.message)
                    }
                }
                is ApiResult.Success -> {
                    val list = res.data.sortedByDescending { it.state == CodespaceState.AVAILABLE }
                    // Update cached metadata in active sessions
                    list.forEach { cs -> sessions[cs.name]?.codespace = cs }
                    publishSessionTabs()
                    _uiState.update {
                        it.copy(
                            isLoadingCodespaces = false,
                            codespaces = list
                        )
                    }
                }
            }
        }
    }

    fun loadRepositoriesForCreation() {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingRepos = true) }
            when (val res = GitHubCodespacesClient.listUserRepositories(token)) {
                is ApiResult.Error -> {
                    _uiState.update { it.copy(isLoadingRepos = false, errorBanner = res.message) }
                }
                is ApiResult.Success -> {
                    _uiState.update { it.copy(isLoadingRepos = false, repositories = res.data) }
                }
            }
        }
    }

    fun getPersistKey(): String = store.getOrCreatePersistKey()

    fun savePersistKey(newKey: String) {
        if (newKey.trim().length < 8) {
            _uiState.update { it.copy(errorBanner = "Backup passkey must be at least 8 characters") }
            return
        }
        store.savePersistKey(newKey)
        _uiState.update { it.copy(statusBanner = "Updated encrypted backup passkey") }
    }

    fun injectPersistenceForRepo(repoFullName: String, branch: String? = null) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isPersistSyncing = true, persistStatusMessage = "Injecting .devcontainer & .persist into $repoFullName...")
            }
            when (
                val res = GitHubCodespacesClient.injectPersistenceIntoRepo(
                    token = token,
                    repoFullName = repoFullName,
                    targetBranch = branch,
                    onStep = { step ->
                        _uiState.update { it.copy(persistStatusMessage = step) }
                    }
                )
            ) {
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isPersistSyncing = false,
                            persistStatusMessage = "",
                            errorBanner = "Persistence inject failed: ${res.message}"
                        )
                    }
                }
                is ApiResult.Success -> {
                    val summary = res.data
                    val visNote = if (summary.isPrivate) "Private repo" else "Public repo (AES-256 secret guard active)"
                    appendDiag("Injected persistence (${summary.filesUpdated} files) into ${summary.repoFullName}@${summary.branch} [$visNote]")
                    _uiState.update {
                        it.copy(
                            isPersistSyncing = false,
                            persistStatusMessage = "Ready on ${summary.repoFullName} ($visNote)",
                            statusBanner = "Injected .devcontainer & .persist into ${summary.repoFullName}"
                        )
                    }
                }
            }
        }
    }

    fun findExistingCodespace(
        repoFullName: String,
        branch: String? = null,
        candidates: List<CodespaceInfo> = _uiState.value.codespaces
    ): CodespaceInfo? {
        val cleanRepo = repoFullName.trim()
        val cleanBranch = branch?.trim()?.takeIf { it.isNotBlank() }
        return candidates.firstOrNull { cs ->
            cs.repoFullName.equals(cleanRepo, ignoreCase = true) &&
                (cleanBranch == null || cs.branch.equals(cleanBranch, ignoreCase = true))
        }
    }

    fun createCodespace(
        repoFullName: String,
        branch: String? = null,
        autoInjectPersist: Boolean = true,
        autoConnect: Boolean = true,
        allowDuplicate: Boolean = false
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCreatingCodespace = true) }

            if (!allowDuplicate) {
                val latestList = when (val listRes = GitHubCodespacesClient.listCodespaces(token)) {
                    is ApiResult.Success -> {
                        _uiState.update { it.copy(codespaces = listRes.data) }
                        listRes.data
                    }
                    is ApiResult.Error -> _uiState.value.codespaces
                }
                val existing = findExistingCodespace(repoFullName, branch, latestList)
                if (existing != null) {
                    _uiState.update {
                        it.copy(
                            isCreatingCodespace = false,
                            persistStatusMessage = "",
                            statusBanner = "Using existing ${existing.displayName} (${existing.repoShortName})"
                        )
                    }
                    if (autoConnect) {
                        connectToCodespace(existing)
                    }
                    return@launch
                }
            }

            if (autoInjectPersist) {
                _uiState.update { it.copy(persistStatusMessage = "Injecting .devcontainer & .persist...") }
                when (
                    val inj = GitHubCodespacesClient.injectPersistenceIntoRepo(
                        token = token,
                        repoFullName = repoFullName,
                        targetBranch = branch,
                        onStep = { step ->
                            _uiState.update { it.copy(persistStatusMessage = step) }
                        }
                    )
                ) {
                    is ApiResult.Error -> {
                        appendDiag("Persistence pre-inject skipped for $repoFullName: ${inj.message}")
                    }
                    is ApiResult.Success -> {
                        val s = inj.data
                        appendDiag("Auto-injected ${s.filesUpdated} persistence files into ${s.repoFullName}@${s.branch}")
                    }
                }
            }

            when (val res = GitHubCodespacesClient.createCodespace(token, repoFullName, branch)) {
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isCreatingCodespace = false,
                            persistStatusMessage = "",
                            errorBanner = res.message
                        )
                    }
                }
                is ApiResult.Success -> {
                    val created = res.data
                    _uiState.update {
                        it.copy(
                            isCreatingCodespace = false,
                            persistStatusMessage = "",
                            statusBanner = "Created ${created.displayName} (${created.repoShortName})"
                        )
                    }
                    refreshCodespaces()
                    if (autoConnect) {
                        connectToCodespace(created)
                    }
                }
            }
        }
    }

    fun createRepoAndCodespace(
        repoName: String,
        isPrivate: Boolean = true,
        autoInjectPersist: Boolean = true,
        autoConnect: Boolean = true
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isCreatingCodespace = true, persistStatusMessage = "Creating GitHub repository $repoName...")
            }
            when (val repoRes = GitHubCodespacesClient.createRepository(token, repoName, isPrivate)) {
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(isCreatingCodespace = false, persistStatusMessage = "", errorBanner = repoRes.message)
                    }
                }
                is ApiResult.Success -> {
                    val repo = repoRes.data
                    _uiState.update {
                        it.copy(persistStatusMessage = "Waiting for initial commit on ${repo.fullName}@${repo.defaultBranch}...")
                    }
                    val branchReady = GitHubCodespacesClient.waitForBranchCommitReady(
                        token = token,
                        repoFullName = repo.fullName,
                        branch = repo.defaultBranch
                    )
                    if (branchReady is ApiResult.Error) {
                        appendDiag("Initial commit wait warning for ${repo.fullName}: ${branchReady.message}")
                    }
                    loadRepositoriesForCreation()
                    createCodespace(
                        repoFullName = repo.fullName,
                        branch = repo.defaultBranch,
                        autoInjectPersist = autoInjectPersist,
                        autoConnect = autoConnect,
                        allowDuplicate = false
                    )
                }
            }
        }
    }

    fun startCodespaceOnly(codespaceName: String) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        viewModelScope.launch {
            when (val res = GitHubCodespacesClient.startCodespace(token, codespaceName)) {
                is ApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
                is ApiResult.Success -> {
                    _uiState.update { it.copy(statusBanner = "Starting ${res.data.displayName}...") }
                    refreshCodespaces()
                }
            }
        }
    }

    fun stopCodespace(codespaceName: String) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        disconnectSession(codespaceName)
        viewModelScope.launch {
            when (val res = GitHubCodespacesClient.stopCodespace(token, codespaceName)) {
                is ApiResult.Error -> _uiState.update { it.copy(errorBanner = res.message) }
                is ApiResult.Success -> {
                    _uiState.update { it.copy(statusBanner = "Stopping ${res.data.displayName}...") }
                    refreshCodespaces()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Zero-Manual Multi-Codespace Tunnel + PTY Session Manager
    // -------------------------------------------------------------------------

    fun connectToCodespace(
        codespace: CodespaceInfo,
        forceReconnect: Boolean = false,
        onReadyForTerminal: () -> Unit = {}
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return

        val existing = sessions[codespace.name]
        if (!forceReconnect && existing != null && (existing.isConnected || existing.isConnecting)) {
            switchActiveSession(codespace.name)
            onReadyForTerminal()
            return
        }

        val session = existing ?: ManagedSession(codespace).also { created ->
            sessions[codespace.name] = created
            synchronized(sessionOrder) {
                if (!sessionOrder.contains(codespace.name)) {
                    sessionOrder.add(codespace.name)
                }
            }
        }

        if (forceReconnect) {
            session.isPtyRunning = false
            session.isConnected = false
            session.shellGeneration++
        }

        session.codespace = codespace
        session.isConnecting = true
        session.statusDetail = "Checking status..."
        switchActiveSession(codespace.name)
        onReadyForTerminal()

        viewModelScope.launch {
            try {
                if (forceReconnect) {
                    session.sshBridge.disconnect()
                }
                // 1. Ensure Codespace is Available (wake automatically if stopped, wait up to 180s for Starting containers)
                var current = when (val getRes = GitHubCodespacesClient.getCodespace(token, codespace.name)) {
                    is ApiResult.Success -> getRes.data
                    is ApiResult.Error -> codespace
                }
                session.codespace = current

                if (current.state == CodespaceState.SHUTDOWN || current.state == CodespaceState.STOPPING) {
                    updateSessionStatus(session, "Starting Codespace...")
                    GitHubCodespacesClient.startCodespace(token, codespace.name)
                }

                val pollStartMs = System.currentTimeMillis()
                val maxWaitMs = 180_000L
                while (current.state != CodespaceState.AVAILABLE) {
                    val elapsedMs = System.currentTimeMillis() - pollStartMs
                    if (elapsedMs >= maxWaitMs) break
                    val elapsedSec = (elapsedMs / 1000L).toInt()
                    val statusMsg = when (current.state) {
                        CodespaceState.STARTING -> "Starting container... (${elapsedSec}s)"
                        CodespaceState.REBUILDING -> "Rebuilding container... (${elapsedSec}s)"
                        else -> "Waking (${current.state.label})... (${elapsedSec}s)"
                    }
                    updateSessionStatus(session, statusMsg)
                    delay(if (elapsedMs < 30_000L) 2_500L else 4_000L)
                    val poll = GitHubCodespacesClient.getCodespace(token, codespace.name)
                    if (poll is ApiResult.Success) {
                        current = poll.data
                        session.codespace = current
                    }
                }

                if (current.state != CodespaceState.AVAILABLE) {
                    error("Codespace did not become Available within 180s (${current.state.label})")
                }
                refreshCodespaces()

                // 2. Ensure public key is registered on GitHub before opening SSH tunnel
                val pubKey = bootstrapManager.readPublicKey()
                if (pubKey.isNotBlank()) {
                    GitHubCodespacesClient.ensurePublicKeyRegistered(
                        token = token,
                        publicKeyLine = pubKey,
                        title = "Codespace Android (${android.os.Build.MODEL})"
                    )
                }

                // 3. Resolve SSH username & auto-open gh stdio tunnel (retrying briefly if sshd is still finishing boot)
                var user = "codespace"
                var lastConnectError: Throwable? = null
                val maxTunnelAttempts = 4
                for (attempt in 1..maxTunnelAttempts) {
                    updateSessionStatus(
                        session,
                        if (attempt == 1) "Resolving SSH identity..."
                        else "Waiting for SSH daemon... ($attempt/$maxTunnelAttempts)"
                    )
                    user = tunnelManager.resolveRemoteUser(current.name, token)
                    session.remoteUsername = user
                    session.remoteHomePath = if (user == "root") "/root" else "/home/$user"
                    session.remoteWorkspacePath = "/workspaces/${current.repoShortName}"
                    session.currentRemotePath = session.remoteWorkspacePath
                    appendDiag("Tunnel attempt $attempt user for ${current.name}: $user")

                    updateSessionStatus(
                        session,
                        if (attempt == 1) "Opening secure tunnel..."
                        else "Retrying SSH tunnel ($attempt/$maxTunnelAttempts)..."
                    )
                    val proxy = tunnelManager.createStdioProxy(current.name, token) { errLine ->
                        appendDiag("[${current.repoShortName}] $errLine")
                    }

                    val connectRes = session.sshBridge.connectViaGhStdio(
                        username = user,
                        codespaceName = current.name,
                        privateKeyPem = bootstrapManager.readPrivateKey(),
                        stdioProxy = proxy
                    )
                    if (connectRes.isSuccess) {
                        lastConnectError = null
                        break
                    } else {
                        lastConnectError = connectRes.exceptionOrNull()
                        session.sshBridge.disconnect()
                        if (attempt < maxTunnelAttempts) {
                            delay(3_500L)
                        }
                    }
                }

                if (lastConnectError != null) {
                    session.isConnecting = false
                    session.isConnected = false
                    session.statusDetail = "Connection failed"
                    publishSessionTabs()
                    _uiState.update {
                        it.copy(errorBanner = "Tunnel failed for ${current.repoShortName}: ${lastConnectError.message}")
                    }
                    return@launch
                }

                session.isConnected = true
                session.isConnecting = false
                session.statusDetail = "Connected ($user)"
                store.saveLastActiveCodespace(current.name)
                publishSessionTabs()

                // 3. Provision encryption key & startup restore if persistence is present
                provisionPersistKeyAndStartupSync(session)

                // 4. Start live interactive xterm-256color PTY shell
                startPtyForSession(session)

                // 5. Preload remote workspace files for SFTP tab
                loadRemoteDirectoryForSession(session, session.remoteWorkspacePath, fallbackToHome = true)
            } catch (e: Exception) {
                session.isConnecting = false
                session.isConnected = false
                session.statusDetail = e.message ?: "Error"
                publishSessionTabs()
                _uiState.update { it.copy(errorBanner = e.message ?: "Failed to connect") }
            }
        }
    }

    fun switchActiveSession(codespaceName: String) {
        val target = sessions[codespaceName] ?: return
        _terminalSnapshot.value = target.emulator.snapshot()
        _uiState.update {
            it.copy(
                activeSessionName = codespaceName,
                remotePath = target.currentRemotePath,
                remoteHomePath = target.remoteHomePath,
                remoteWorkspacePath = target.remoteWorkspacePath,
                remoteEntries = target.remoteEntries
            )
        }
        publishSessionTabs()
    }

    fun disconnectSession(codespaceName: String) {
        val removed = sessions.remove(codespaceName) ?: return
        synchronized(sessionOrder) { sessionOrder.remove(codespaceName) }
        viewModelScope.launch {
            if (removed.sshBridge.isConnected) {
                withTimeoutOrNull(7_000L) {
                    val ws = shellQuote(removed.remoteWorkspacePath)
                    removed.sshBridge.executeCommand(
                        "if [ -x $ws/.devcontainer/backup.sh ]; then bash $ws/.devcontainer/backup.sh --quiet --reason=disconnect; fi"
                    ) { _, _ -> }
                }
            }
            removed.sshBridge.disconnect()
        }
        val nextActive = synchronized(sessionOrder) { sessionOrder.lastOrNull() }
        if (nextActive != null) {
            switchActiveSession(nextActive)
        } else {
            _terminalSnapshot.value = emptySnapshot
            _uiState.update {
                it.copy(
                    activeSessionName = null,
                    remoteEntries = emptyList()
                )
            }
            publishSessionTabs()
        }
    }

    private suspend fun provisionPersistKeyAndStartupSync(session: ManagedSession) {
        if (!session.sshBridge.isConnected) return
        val passkeyB64 = Base64.getEncoder().encodeToString(
            store.getOrCreatePersistKey().toByteArray(Charsets.UTF_8)
        )
        val ws = shellQuote(session.remoteWorkspacePath)
        val cmd = buildString {
            append("umask 077 && mkdir -p ~/.config/codespace-persist && ")
            append("printf '%s' '$passkeyB64' | base64 -d > ~/.config/codespace-persist/key && ")
            append("chmod 600 ~/.config/codespace-persist/key && ")
            append("if [ -f $ws/.devcontainer/post-start.sh ]; then bash $ws/.devcontainer/post-start.sh >/tmp/codespace-post-start.log 2>&1 || true; fi")
        }
        withTimeoutOrNull(12_000L) {
            session.sshBridge.executeCommand(cmd) { _, _ -> }
        }
    }

    fun injectPersistenceInActiveWorkspace() {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        if (!session.isConnected) {
            injectPersistenceForRepo(session.codespace.repoFullName, session.codespace.branch)
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isPersistSyncing = true, persistStatusMessage = "Installing .devcontainer & .persist scripts...")
            }
            val result = injectPersistenceInActiveWorkspaceSuspend(session, runStartupSync = true)
            if (result.isSuccess) {
                appendDiag("[${session.codespace.repoShortName}] Persistence installed & armed")
                session.emulator.feedLocalText("\r\n\u001b[32m[Persistence installed: .devcontainer + .persist armed]\u001b[0m\r\n")
                if (_uiState.value.activeSessionName == session.codespace.name) {
                    _terminalSnapshot.value = session.emulator.snapshot()
                }
                _uiState.update {
                    it.copy(
                        isPersistSyncing = false,
                        persistStatusMessage = "Installed & active",
                        statusBanner = "Backup/restore installed in ${session.codespace.repoShortName}"
                    )
                }
            } else {
                val msg = result.exceptionOrNull()?.message ?: "Write failed"
                _uiState.update {
                    it.copy(
                        isPersistSyncing = false,
                        persistStatusMessage = "",
                        errorBanner = "Workspace inject failed: $msg"
                    )
                }
            }
        }
    }

    private suspend fun injectPersistenceInActiveWorkspaceSuspend(
        session: ManagedSession,
        runStartupSync: Boolean
    ): Result<Unit> {
        val token = _uiState.value.auth.token
        val repoFull = session.codespace.repoFullName
        if (token.isNotBlank() && repoFull.contains("/")) {
            GitHubCodespacesClient.injectPersistenceIntoRepo(
                token = token,
                repoFullName = repoFull,
                targetBranch = session.codespace.branch
            )
        }

        val ws = session.remoteWorkspacePath
        val existingRes = mutableListOf<String>()
        session.sshBridge.executeCommand(
            "if [ -f ${shellQuote("$ws/.devcontainer/devcontainer.json")} ]; then cat ${shellQuote("$ws/.devcontainer/devcontainer.json")}; fi"
        ) { line, isErr -> if (!isErr) existingRes.add(line) }
        val existingJson = existingRes.joinToString("\n").ifBlank { null }
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = existingJson,
            isPrivateRepo = session.codespace.repoPrivate
        )
        for (file in files) {
            val targetPath = "$ws/${file.path}"
            val b64 = Base64.getEncoder().encodeToString(file.content.toByteArray(Charsets.UTF_8))
            val parent = shellQuote(targetPath.substringBeforeLast('/'))
            val quotedTarget = shellQuote(targetPath)
            val chmodPart = if (file.path.endsWith(".sh")) " && chmod +x $quotedTarget" else ""
            val writeCmd = "mkdir -p $parent && printf '%s' '$b64' | base64 -d > $quotedTarget$chmodPart"
            var errLine: String? = null
            val execRes = session.sshBridge.executeCommand(writeCmd) { line, isErr ->
                if (isErr && errLine == null) errLine = line
            }
            if (execRes.isFailure) {
                return Result.failure(IllegalStateException(execRes.exceptionOrNull()?.message ?: errLine ?: "Write failed"))
            }
        }
        if (runStartupSync) {
            provisionPersistKeyAndStartupSync(session)
        } else {
            provisionPersistKeyOnly(session)
        }
        return Result.success(Unit)
    }

    fun backupActiveCodespaceNow() {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        if (!session.isConnected) {
            _uiState.update { it.copy(errorBanner = "Connect to the Codespace first") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isPersistSyncing = true, persistStatusMessage = "Running atomic backup...")
            }
            provisionPersistKeyOnly(session)
            val ws = session.remoteWorkspacePath
            val hasScript = checkRemoteFileExists(session, "$ws/.devcontainer/backup.sh")
            if (!hasScript) {
                val injectRes = injectPersistenceInActiveWorkspaceSuspend(session, runStartupSync = false)
                if (injectRes.isFailure) {
                    val msg = injectRes.exceptionOrNull()?.message ?: "Script setup failed"
                    _uiState.update {
                        it.copy(
                            isPersistSyncing = false,
                            persistStatusMessage = "",
                            errorBanner = "Backup failed: $msg"
                        )
                    }
                    return@launch
                }
            }
            val lines = mutableListOf<String>()
            val cmd = "bash ${shellQuote("$ws/.devcontainer/backup.sh")} --reason=manual"
            val res = session.sshBridge.executeCommand(cmd) { line, _ ->
                lines.add(line)
            }
            val ok = res.isSuccess && res.getOrDefault(-1) == 0
            val summary = lines.lastOrNull { it.isNotBlank() } ?: if (ok) "Backup complete" else "Backup failed"
            appendDiag("[${session.codespace.repoShortName}] $summary")
            session.emulator.feedLocalText("\r\n\u001b[36m$summary\u001b[0m\r\n")
            if (_uiState.value.activeSessionName == session.codespace.name) {
                _terminalSnapshot.value = session.emulator.snapshot()
            }
            _uiState.update {
                it.copy(
                    isPersistSyncing = false,
                    persistStatusMessage = summary,
                    statusBanner = if (ok) summary else null,
                    errorBanner = if (!ok) summary else null
                )
            }
        }
    }

    fun restoreActiveCodespaceNow() {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        if (!session.isConnected) {
            _uiState.update { it.copy(errorBanner = "Connect to the Codespace first") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isPersistSyncing = true, persistStatusMessage = "Verifying & restoring backup...")
            }
            provisionPersistKeyOnly(session)
            val ws = session.remoteWorkspacePath
            val hasScript = checkRemoteFileExists(session, "$ws/.devcontainer/restore.sh")
            if (!hasScript) {
                val injectRes = injectPersistenceInActiveWorkspaceSuspend(session, runStartupSync = false)
                if (injectRes.isFailure) {
                    val msg = injectRes.exceptionOrNull()?.message ?: "Script setup failed"
                    _uiState.update {
                        it.copy(
                            isPersistSyncing = false,
                            persistStatusMessage = "",
                            errorBanner = "Restore failed: $msg"
                        )
                    }
                    return@launch
                }
            }
            val lines = mutableListOf<String>()
            val cmd = "bash ${shellQuote("$ws/.devcontainer/restore.sh")} --force"
            val res = session.sshBridge.executeCommand(cmd) { line, _ ->
                lines.add(line)
            }
            val ok = res.isSuccess && res.getOrDefault(-1) == 0
            val summary = lines.lastOrNull { it.isNotBlank() } ?: if (ok) "Restore complete" else "Restore failed"
            appendDiag("[${session.codespace.repoShortName}] $summary")
            session.emulator.feedLocalText("\r\n\u001b[36m$summary\u001b[0m\r\n")
            if (_uiState.value.activeSessionName == session.codespace.name) {
                _terminalSnapshot.value = session.emulator.snapshot()
            }
            _uiState.update {
                it.copy(
                    isPersistSyncing = false,
                    persistStatusMessage = summary,
                    statusBanner = if (ok) summary else null,
                    errorBanner = if (!ok) summary else null
                )
            }
        }
    }

    private suspend fun provisionPersistKeyOnly(session: ManagedSession) {
        val passkeyB64 = Base64.getEncoder().encodeToString(
            store.getOrCreatePersistKey().toByteArray(Charsets.UTF_8)
        )
        session.sshBridge.executeCommand(
            "umask 077 && mkdir -p ~/.config/codespace-persist && printf '%s' '$passkeyB64' | base64 -d > ~/.config/codespace-persist/key && chmod 600 ~/.config/codespace-persist/key"
        ) { _, _ -> }
    }

    private suspend fun checkRemoteFileExists(session: ManagedSession, path: String): Boolean {
        val out = mutableListOf<String>()
        session.sshBridge.executeCommand("if [ -f ${shellQuote(path)} ]; then echo YES; fi") { l, _ -> out.add(l) }
        return out.any { it.trim() == "YES" }
    }

    private fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\"'\"'") + "'"

    private fun updateSessionStatus(session: ManagedSession, detail: String) {
        session.statusDetail = detail
        publishSessionTabs()
    }

    private fun publishSessionTabs() {
        val ordered = synchronized(sessionOrder) {
            sessionOrder.mapNotNull { name -> sessions[name] }
        }
        val tabs = ordered.map { s ->
            SessionTabSummary(
                codespaceName = s.codespace.name,
                displayName = s.codespace.displayName,
                repoShortName = s.codespace.repoShortName,
                remoteUsername = s.remoteUsername,
                isConnected = s.isConnected,
                isConnecting = s.isConnecting,
                isPtyRunning = s.isPtyRunning,
                statusDetail = s.statusDetail
            )
        }
        _uiState.update { it.copy(sessionTabs = tabs) }

        val activeConnected = tabs.filter { it.isConnected || it.isConnecting }
        val activeLabel = tabs.firstOrNull { it.codespaceName == _uiState.value.activeSessionName }?.repoShortName
            ?: activeConnected.firstOrNull()?.repoShortName
            ?: "Codespace"
        CodespaceKeepAliveService.sync(appContext, activeConnected.size, activeLabel)
    }

    // -------------------------------------------------------------------------
    // Interactive PTY Terminal Controls (Active Session)
    // -------------------------------------------------------------------------

    fun startPtyShellForActive() {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        if (session.isConnecting) return

        viewModelScope.launch {
            if (session.sshBridge.isConnected) {
                session.isPtyRunning = false
                session.shellGeneration++
                session.statusDetail = "Restarting shell..."
                publishSessionTabs()
                session.sshBridge.closeShell()
                session.emulator.feedLocalText("\r\n\u001b[90m[Restarting shell...]\u001b[0m\r\n")
                if (_uiState.value.activeSessionName == session.codespace.name) {
                    _terminalSnapshot.value = session.emulator.snapshot()
                }
                startPtyForSession(session)
            } else {
                session.emulator.feedLocalText("\r\n\u001b[90m[Reconnecting SSH tunnel & starting fresh shell...]\u001b[0m\r\n")
                if (_uiState.value.activeSessionName == session.codespace.name) {
                    _terminalSnapshot.value = session.emulator.snapshot()
                }
                connectToCodespace(session.codespace, forceReconnect = true)
            }
        }
    }

    private suspend fun startPtyForSession(session: ManagedSession) {
        val generation = ++session.shellGeneration
        session.emulator.onReply = { reply ->
            if (session.isPtyRunning && session.shellGeneration == generation) {
                session.sshBridge.enqueueShellBytes(reply)
            }
        }
        val currentSnap = session.emulator.snapshot()
        val res = session.sshBridge.startPtyShell(
            cols = currentSnap.cols,
            rows = currentSnap.rows,
            widthPx = session.ptyWidthPx,
            heightPx = session.ptyHeightPx,
            onBytesReceived = { bytes, len ->
                if (session.shellGeneration != generation) return@startPtyShell
                session.emulator.feed(bytes, len)
                if (_uiState.value.activeSessionName == session.codespace.name) {
                    _terminalSnapshot.value = session.emulator.snapshot()
                }
            },
            onClosed = { closeInfo ->
                if (session.shellGeneration != generation) return@startPtyShell
                session.isPtyRunning = false
                session.isConnected = closeInfo.sessionStillConnected
                session.statusDetail = when {
                    !closeInfo.sessionStillConnected -> "Disconnected"
                    closeInfo.exitCode == 0 -> "Shell exited (0)"
                    else -> "Shell exited (${closeInfo.exitCode})"
                }
                val notice = buildString {
                    append("\r\n\u001b[33m[Shell exited (code ${closeInfo.exitCode})]\u001b[0m")
                    if (!closeInfo.reason.isNullOrBlank()) {
                        append("\r\n\u001b[31mReason: ${closeInfo.reason}\u001b[0m")
                    }
                    append("\r\n")
                }
                if (!closeInfo.reason.isNullOrBlank()) {
                    appendDiag("[${session.codespace.repoShortName}] ${closeInfo.reason}")
                }
                session.emulator.feedLocalText(notice)
                if (_uiState.value.activeSessionName == session.codespace.name) {
                    _terminalSnapshot.value = session.emulator.snapshot()
                }
                publishSessionTabs()
            }
        )

        res.onSuccess {
            session.isPtyRunning = true
            session.isConnected = true
            session.statusDetail = "PTY Live (${session.remoteUsername})"
            publishSessionTabs()
        }.onFailure { err ->
            session.isPtyRunning = false
            session.statusDetail = "PTY error"
            val msg = err.message ?: "Shell launch failed"
            appendDiag("[${session.codespace.repoShortName}] PTY launch failed: $msg")
            session.emulator.feedLocalText("\r\n\u001b[31m[Shell launch failed: $msg]\u001b[0m\r\n")
            if (_uiState.value.activeSessionName == session.codespace.name) {
                _terminalSnapshot.value = session.emulator.snapshot()
            }
            publishSessionTabs()
            _uiState.update { it.copy(errorBanner = "Shell launch failed: $msg") }
        }
    }

    fun sendPtyBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        if (!session.isPtyRunning) return
        session.sshBridge.enqueueShellBytes(bytes)
    }

    fun sendPtyText(text: String) {
        if (text.isEmpty()) return
        sendPtyBytes(text.toByteArray(Charsets.UTF_8))
    }

    fun resizePty(
        cols: Int,
        rows: Int,
        widthPx: Int = 0,
        heightPx: Int = 0,
        forceSync: Boolean = false
    ) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        session.ptyWidthPx = widthPx
        session.ptyHeightPx = heightPx
        val changed = session.emulator.resize(cols, rows)
        if (changed) {
            _terminalSnapshot.value = session.emulator.snapshot()
        }
        if ((changed || forceSync) && session.isPtyRunning) {
            session.sshBridge.enqueueResizeShell(cols, rows, widthPx, heightPx)
        }
    }

    fun clearPtyTerminal() {
        sendPtyBytes(byteArrayOf(0x0C)) // Ctrl+L
    }

    fun copyPtyBuffer() {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val snap = session.emulator.snapshot()
        val lines = if (snap.isAltScreen) snap.screen else (snap.scrollback + snap.screen)
        val text = lines.joinToString("\n") { it.toTrimmedString() }.trim()
        copyToClipboard("Terminal Output", text)
    }

    fun pasteFromClipboard() {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(appContext)
            ?.toString()
        if (text.isNullOrEmpty()) {
            _uiState.update { it.copy(statusBanner = "Clipboard is empty") }
            return
        }
        pasteToPty(text)
    }

    fun pasteToPty(rawText: String) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        if (!session.isPtyRunning || rawText.isEmpty()) return
        val snap = session.emulator.snapshot()
        val normalized = rawText.replace("\r\n", "\n")
        val payload = if (snap.bracketedPasteMode) {
            "\u001b[200~$normalized\u001b[201~"
        } else {
            normalized.replace("\n", "\r")
        }
        sendPtyBytes(payload.toByteArray(Charsets.UTF_8))
    }

    // -------------------------------------------------------------------------
    // Built-in SFTP File Manager (Active Session)
    // -------------------------------------------------------------------------

    fun loadRemoteDirectory(path: String? = null) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val target = path ?: session.currentRemotePath
        viewModelScope.launch {
            loadRemoteDirectoryForSession(session, target, fallbackToHome = false)
        }
    }

    private suspend fun loadRemoteDirectoryForSession(
        session: ManagedSession,
        targetPath: String,
        fallbackToHome: Boolean
    ) {
        if (!session.isConnected) return
        if (_uiState.value.activeSessionName == session.codespace.name) {
            _uiState.update { it.copy(isLoadingRemoteFiles = true) }
        }

        var res = session.sshBridge.listDirectory(targetPath)
        var resolvedPath = targetPath
        if (res.isFailure && fallbackToHome && targetPath != session.remoteHomePath) {
            resolvedPath = session.remoteHomePath
            res = session.sshBridge.listDirectory(resolvedPath)
        }

        res.onSuccess { entries ->
            session.currentRemotePath = resolvedPath
            session.remoteEntries = entries
            if (_uiState.value.activeSessionName == session.codespace.name) {
                _uiState.update {
                    it.copy(
                        isLoadingRemoteFiles = false,
                        remotePath = resolvedPath,
                        remoteHomePath = session.remoteHomePath,
                        remoteWorkspacePath = session.remoteWorkspacePath,
                        remoteEntries = entries
                    )
                }
            }
        }.onFailure { err ->
            if (_uiState.value.activeSessionName == session.codespace.name) {
                _uiState.update {
                    it.copy(
                        isLoadingRemoteFiles = false,
                        errorBanner = "SFTP error: ${err.message}"
                    )
                }
            }
        }
    }

    fun navigateRemoteUp() {
        val current = _uiState.value.remotePath
        if (current == "/" || current.isBlank()) return
        val parent = current.substringBeforeLast('/').ifEmpty { "/" }
        loadRemoteDirectory(parent)
    }

    fun createRemoteFolder(folderName: String) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val cleaned = folderName.trim()
        if (cleaned.isEmpty()) return
        val full = if (session.currentRemotePath == "/") "/$cleaned" else "${session.currentRemotePath}/$cleaned"
        viewModelScope.launch {
            session.sshBridge.makeDirectory(full).onSuccess {
                _uiState.update { it.copy(statusBanner = "Created folder $cleaned") }
                loadRemoteDirectoryForSession(session, session.currentRemotePath, fallbackToHome = false)
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Failed to create folder") }
            }
        }
    }

    fun deleteRemoteEntry(entry: RemoteEntry) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        viewModelScope.launch {
            session.sshBridge.deleteEntry(entry.fullPath, entry.isDirectory).onSuccess {
                _uiState.update { it.copy(statusBanner = "Deleted ${entry.name}") }
                loadRemoteDirectoryForSession(session, session.currentRemotePath, fallbackToHome = false)
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Delete failed") }
            }
        }
    }

    fun deleteMultipleRemoteEntries(entries: List<RemoteEntry>) {
        if (entries.isEmpty()) return
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        viewModelScope.launch {
            var failures = 0
            var lastErr = ""
            entries.forEach { entry ->
                session.sshBridge.deleteEntry(entry.fullPath, entry.isDirectory).onFailure { err ->
                    failures++
                    lastErr = err.message ?: "Delete failed"
                }
            }
            if (failures == 0) {
                _uiState.update { it.copy(statusBanner = "Deleted ${entries.size} item(s)") }
            } else {
                _uiState.update { it.copy(errorBanner = "$failures item(s) failed to delete: $lastErr") }
            }
            loadRemoteDirectoryForSession(session, session.currentRemotePath, fallbackToHome = false)
        }
    }

    fun renameRemoteEntry(entry: RemoteEntry, newName: String) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val cleaned = newName.trim()
        if (cleaned.isEmpty() || cleaned == entry.name) return
        viewModelScope.launch {
            session.sshBridge.renameEntry(entry.fullPath, cleaned).onSuccess {
                _uiState.update { it.copy(statusBanner = "Renamed to $cleaned") }
                loadRemoteDirectoryForSession(session, session.currentRemotePath, fallbackToHome = false)
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "Rename failed") }
            }
        }
    }

    fun compressRemoteEntries(entries: List<RemoteEntry>, archiveBaseName: String) {
        if (entries.isEmpty()) return
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val dir = session.currentRemotePath
        viewModelScope.launch {
            session.sshBridge.compressEntries(dir, entries.map { it.name }, archiveBaseName)
                .onSuccess { createdArchive ->
                    _uiState.update { it.copy(statusBanner = "Created $createdArchive") }
                    loadRemoteDirectoryForSession(session, dir, fallbackToHome = false)
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorBanner = err.message ?: "Compress failed") }
                }
        }
    }

    fun extractRemoteArchive(entry: RemoteEntry) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val dir = session.currentRemotePath
        viewModelScope.launch {
            session.sshBridge.extractArchive(dir, entry)
                .onSuccess {
                    _uiState.update { it.copy(statusBanner = "Extracted ${entry.name}") }
                    loadRemoteDirectoryForSession(session, dir, fallbackToHome = false)
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorBanner = err.message ?: "Extract failed") }
                }
        }
    }

    fun setLocalFolderUri(treeUri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            appContext.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        store.saveLocalFolderUri(treeUri.toString())
        loadLocalFolder(treeUri)
    }

    fun refreshLocalFolder() {
        val uriStr = _uiState.value.localFolderUri
        if (uriStr.isNotBlank()) loadLocalFolder(Uri.parse(uriStr))
    }

    private fun loadLocalFolder(treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val tree = DocumentFile.fromTreeUri(appContext, treeUri)
            if (tree == null || !tree.exists()) {
                _uiState.update {
                    it.copy(
                        localFolderUri = "",
                        localFolderName = "Folder access expired",
                        localItems = emptyList()
                    )
                }
                return@launch
            }
            val children = tree.listFiles().mapNotNull { doc ->
                val name = doc.name ?: return@mapNotNull null
                LocalDocumentItem(
                    uri = doc.uri,
                    name = name,
                    sizeBytes = if (doc.isDirectory) 0L else doc.length(),
                    mimeType = doc.type ?: "*/*",
                    isDirectory = doc.isDirectory
                )
            }.sortedWith(compareByDescending<LocalDocumentItem> { it.isDirectory }.thenBy { it.name.lowercase() })

            _uiState.update {
                it.copy(
                    localFolderUri = treeUri.toString(),
                    localFolderName = tree.name ?: "Android Folder",
                    localItems = children
                )
            }
        }
    }

    fun uploadMultipleUris(uris: List<Uri>) {
        uris.forEach { uploadUriToRemote(it) }
    }

    fun uploadUriToRemote(uri: Uri) {
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        val remoteDir = session.currentRemotePath

        viewModelScope.launch {
            val fileName = withContext(Dispatchers.IO) { resolveDisplayName(uri) }
            val totalSize = withContext(Dispatchers.IO) { resolveFileSize(uri) }
            val transferId = UUID.randomUUID().toString()
            upsertTransfer(
                TransferRecord(
                    id = transferId,
                    fileName = fileName,
                    remotePath = "$remoteDir/$fileName",
                    direction = TransferDirection.UPLOAD,
                    bytesTransferred = 0L,
                    totalBytes = totalSize,
                    status = TransferStatus.IN_PROGRESS
                )
            )
            session.sshBridge.uploadFromUri(
                context = appContext,
                localUri = uri,
                remoteDir = remoteDir,
                fileName = fileName
            ) { transferred ->
                updateTransferProgress(transferId, transferred)
            }.onSuccess { target ->
                completeTransfer(transferId, totalSize, "Uploaded to $target")
                loadRemoteDirectoryForSession(session, remoteDir, fallbackToHome = false)
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Upload failed")
            }
        }
    }

    fun uploadFolderUri(treeUri: Uri) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val doc = DocumentFile.fromTreeUri(appContext, treeUri) ?: return
        val folderName = doc.name ?: "folder"
        val remoteDir = session.currentRemotePath
        val transferId = UUID.randomUUID().toString()
        upsertTransfer(
            TransferRecord(
                id = transferId,
                fileName = "$folderName/ (folder)",
                remotePath = "$remoteDir/$folderName",
                direction = TransferDirection.UPLOAD,
                bytesTransferred = 0L,
                totalBytes = 0L,
                status = TransferStatus.IN_PROGRESS
            )
        )
        viewModelScope.launch {
            session.sshBridge.uploadFolder(appContext, doc, remoteDir) { transferred ->
                updateTransferProgress(transferId, transferred)
            }.onSuccess { target ->
                completeTransfer(transferId, 0L, "Uploaded folder to $target")
                loadRemoteDirectoryForSession(session, remoteDir, fallbackToHome = false)
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Folder upload failed")
            }
        }
    }

    fun downloadRemoteToUri(entry: RemoteEntry, destinationUri: Uri) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val transferId = UUID.randomUUID().toString()
        upsertTransfer(
            TransferRecord(
                id = transferId,
                fileName = entry.name,
                remotePath = entry.fullPath,
                direction = TransferDirection.DOWNLOAD,
                bytesTransferred = 0L,
                totalBytes = entry.sizeBytes,
                status = TransferStatus.IN_PROGRESS
            )
        )
        viewModelScope.launch {
            session.sshBridge.downloadToUri(appContext, entry.fullPath, destinationUri) { transferred ->
                updateTransferProgress(transferId, transferred)
            }.onSuccess { total ->
                completeTransfer(transferId, total, "Saved ${entry.name} to Android storage")
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Download failed")
            }
        }
    }

    fun uploadLocalItems(items: List<LocalDocumentItem>) {
        items.forEach { item ->
            if (item.isDirectory) uploadFolderUri(item.uri)
            else uploadUriToRemote(item.uri)
        }
    }

    fun downloadRemoteEntriesToLocalFolder(entries: List<RemoteEntry>) {
        val uriStr = _uiState.value.localFolderUri
        if (uriStr.isBlank()) {
            _uiState.update { it.copy(errorBanner = "Choose an Android folder first") }
            return
        }
        downloadMultipleToTreeUri(entries, Uri.parse(uriStr))
    }

    fun downloadMultipleToTreeUri(entries: List<RemoteEntry>, treeUri: Uri) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val fileEntries = entries.filter { !it.isDirectory }
        if (fileEntries.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Select one or more files to download") }
            return
        }
        viewModelScope.launch {
            val tree = withContext(Dispatchers.IO) { DocumentFile.fromTreeUri(appContext, treeUri) }
            if (tree == null || !tree.exists()) {
                _uiState.update { it.copy(errorBanner = "Cannot access selected Android folder") }
                return@launch
            }
            for (entry in fileEntries) {
                val transferId = UUID.randomUUID().toString()
                upsertTransfer(
                    TransferRecord(
                        id = transferId,
                        fileName = entry.name,
                        remotePath = entry.fullPath,
                        direction = TransferDirection.DOWNLOAD,
                        bytesTransferred = 0L,
                        totalBytes = entry.sizeBytes,
                        status = TransferStatus.IN_PROGRESS
                    )
                )
                val destDoc = withContext(Dispatchers.IO) {
                    tree.findFile(entry.name)?.delete()
                    tree.createFile(guessMimeType(entry.name), entry.name)
                }
                if (destDoc == null) {
                    failTransfer(transferId, "Cannot create ${entry.name} in Android folder")
                    continue
                }
                session.sshBridge.downloadToUri(appContext, entry.fullPath, destDoc.uri) { transferred ->
                    updateTransferProgress(transferId, transferred)
                }.onSuccess { total ->
                    completeTransfer(transferId, total, "Saved ${entry.name}")
                }.onFailure { err ->
                    failTransfer(transferId, err.message ?: "Download failed")
                }
            }
            if (treeUri.toString() == _uiState.value.localFolderUri) {
                loadLocalFolder(treeUri)
            }
        }
    }

    fun openRemoteFileWithPreview(
        entry: RemoteEntry,
        onReadyToOpen: (Uri, String) -> Unit
    ) {
        if (entry.isDirectory) return
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val transferId = UUID.randomUUID().toString()
        upsertTransfer(
            TransferRecord(
                id = transferId,
                fileName = entry.name,
                remotePath = entry.fullPath,
                direction = TransferDirection.DOWNLOAD,
                bytesTransferred = 0L,
                totalBytes = entry.sizeBytes,
                status = TransferStatus.IN_PROGRESS
            )
        )
        viewModelScope.launch {
            val previewDir = java.io.File(appContext.cacheDir, "preview").apply { mkdirs() }
            val safeName = entry.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val destFile = java.io.File(previewDir, safeName)
            session.sshBridge.downloadToCacheFile(entry.fullPath, destFile) { transferred ->
                updateTransferProgress(transferId, transferred)
            }.onSuccess { file ->
                completeTransfer(transferId, file.length(), "Opened ${entry.name}")
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    file
                )
                onReadyToOpen(contentUri, guessMimeType(entry.name))
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Failed to open ${entry.name}")
            }
        }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext == "apk") return "application/vnd.android.package-archive"
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        if (!mime.isNullOrBlank()) return mime
        return when (ext) {
            "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "json", "md", "yml", "yaml", "toml", "sh", "xml", "txt", "log", "conf", "ini", "gradle" -> "text/plain"
            else -> "*/*"
        }
    }

    fun copyToClipboard(label: String, content: String) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, content))
        _uiState.update { it.copy(statusBanner = "Copied $label") }
    }

    private fun appendDiag(line: String) {
        _uiState.update { state ->
            val updated = (state.diagnostics + line).takeLast(60)
            state.copy(diagnostics = updated)
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                val name = cursor.getString(idx)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "upload.bin"
    }

    private fun resolveFileSize(uri: Uri): Long {
        appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getLong(idx)
        }
        return 0L
    }

    private fun upsertTransfer(record: TransferRecord) {
        _uiState.update { state ->
            state.copy(transfers = (listOf(record) + state.transfers).take(20))
        }
    }

    private fun updateTransferProgress(id: String, bytes: Long) {
        _uiState.update { state ->
            state.copy(
                transfers = state.transfers.map {
                    if (it.id == id) it.copy(bytesTransferred = bytes) else it
                }
            )
        }
    }

    private fun completeTransfer(id: String, finalBytes: Long, msg: String) {
        _uiState.update { state ->
            state.copy(
                transfers = state.transfers.map {
                    if (it.id == id) {
                        it.copy(
                            bytesTransferred = maxOf(it.bytesTransferred, finalBytes),
                            status = TransferStatus.COMPLETED,
                            detail = msg
                        )
                    } else it
                },
                statusBanner = msg
            )
        }
    }

    private fun failTransfer(id: String, err: String) {
        _uiState.update { state ->
            state.copy(
                transfers = state.transfers.map {
                    if (it.id == id) it.copy(status = TransferStatus.FAILED, detail = err) else it
                },
                errorBanner = err
            )
        }
    }
}
