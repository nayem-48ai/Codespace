package gh.codespace.ssh.viewmodel

import android.Manifest
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import gh.codespace.ssh.bootstrap.BootstrapManager
import gh.codespace.ssh.data.CodeEditorState
import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.RemoteFileTypeClassifier
import gh.codespace.ssh.data.CodespaceMachine
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.data.DevcontainerConfigOption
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
import gh.codespace.ssh.network.NetworkConnectivityObserver
import gh.codespace.ssh.network.TokenPollResult
import gh.codespace.ssh.persistence.CodespacePersistenceTemplates
import gh.codespace.ssh.persistence.TerminalCommandHelper
import gh.codespace.ssh.ssh.CodespaceKeepAliveService
import gh.codespace.ssh.ssh.FolderTransferProgress
import gh.codespace.ssh.ssh.FolderTransferResult
import gh.codespace.ssh.ssh.InternalTunnelManager
import gh.codespace.ssh.ssh.SshBridgeManager
import gh.codespace.ssh.ssh.SshIdentityMaterial
import gh.codespace.ssh.ssh.TerminalEmulator
import gh.codespace.ssh.ssh.TerminalSnapshot
import java.io.OutputStream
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
    val statusDetail: String,
    val rawState: String = "",
    val connectElapsedSec: Int = 0,
    val lastError: String? = null
)

data class CodespaceUiState(
    val bootstrap: BootstrapUiState = BootstrapUiState(),
    val auth: AuthUiState = AuthUiState(),
    val codespaces: List<CodespaceInfo> = emptyList(),
    val isLoadingCodespaces: Boolean = false,
    val repositories: List<RepoSummary> = emptyList(),
    val isLoadingRepos: Boolean = false,
    val availableMachines: List<CodespaceMachine> = emptyList(),
    val isLoadingMachines: Boolean = false,
    val machinesError: String? = null,
    val availableDevcontainers: List<DevcontainerConfigOption> = emptyList(),
    val isLoadingDevcontainers: Boolean = false,
    val changeMachineTarget: CodespaceInfo? = null,
    val changeMachineOptions: List<CodespaceMachine> = emptyList(),
    val isLoadingChangeMachines: Boolean = false,
    val changeMachineError: String? = null,
    val isUpdatingMachine: Boolean = false,
    val isCreatingCodespace: Boolean = false,
    val isPersistSyncing: Boolean = false,
    val persistStatusMessage: String = "",
    val sessionTabs: List<SessionTabSummary> = emptyList(),
    val activeSessionName: String? = null,
    val remotePath: String = "/workspaces",
    val remoteHomePath: String = "/home/vscode",
    val remoteWorkspacePath: String = "/workspaces",
    val remoteEntries: List<RemoteEntry> = emptyList(),
    val isLoadingRemoteFiles: Boolean = false,
    val localFolderUri: String = "",
    val localFolderName: String = "No Android folder selected",
    val localFolderWritable: Boolean = true,
    val localPickedOnlyMode: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val localDirectoryPath: String = "",
    val localItems: List<LocalDocumentItem> = emptyList(),
    val codeEditor: CodeEditorState? = null,
    val terminalFontSizeSp: Float = SecureCredentialStore.DEFAULT_TERMINAL_FONT_SIZE_SP,
    val terminalAutoFit: Boolean = false,
    val terminalTextColorArgb: Int = SecureCredentialStore.DEFAULT_TERMINAL_TEXT_COLOR_ARGB,
    val transfers: List<TransferRecord> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val isRunningDiagnostics: Boolean = false,
    val isOnline: Boolean = true,
    val hasCompletedLaunchSplash: Boolean = false,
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
    var remoteUsername: String = "vscode"
    var hasResolvedUser: Boolean = false
    var resolvedIdentityPath: String? = null
    var remoteHomePath: String = "/home/vscode"
    var remoteWorkspacePath: String = "/workspaces/${codespace.repoShortName}"
    var currentRemotePath: String = remoteWorkspacePath
    var ptyWidthPx: Int = 0
    var ptyHeightPx: Int = 0
    var lastSentPtyCols: Int = -1
    var lastSentPtyRows: Int = -1
    var lastSentShellGen: Long = -1L
    var remoteEntries: List<RemoteEntry> = emptyList()
    var shellGeneration: Long = 0L
    var isConnected: Boolean = false
    var isConnecting: Boolean = false
    var isPtyRunning: Boolean = false
    var statusDetail: String = "Idle"
    var connectElapsedSec: Int = 0
    var lastError: String? = null
    var connectJob: Job? = null
}

class CodespaceViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val store = SecureCredentialStore(appContext)
    private val bootstrapManager = BootstrapManager(appContext)
    private val tunnelManager = InternalTunnelManager(bootstrapManager)
    private val connectivityObserver = NetworkConnectivityObserver(appContext)

    private val sessions = ConcurrentHashMap<String, ManagedSession>()
    private val sessionOrder = mutableListOf<String>()
    private val pendingBootstrapVerifyRepos = ConcurrentHashMap.newKeySet<String>()
    private val verifiedSnapshotRepos = ConcurrentHashMap.newKeySet<String>()
    private val statePollJobs = ConcurrentHashMap<String, Job>()
    private var devicePollJob: Job? = null
    private var snapshotCoalesceJob: Job? = null
    @Volatile
    private var lastSnapshotEmitMs: Long = 0L
    @Volatile
    private var pendingSnapshotSessionName: String? = null

    private val emptySnapshot = TerminalEmulator(initialCols = 84, initialRows = 34).snapshot()
    private val _terminalSnapshot = MutableStateFlow(emptySnapshot)
    val terminalSnapshot: StateFlow<TerminalSnapshot> = _terminalSnapshot.asStateFlow()

    private val _uiState = MutableStateFlow(
        CodespaceUiState(isOnline = connectivityObserver.isOnlineNow())
    )
    val uiState: StateFlow<CodespaceUiState> = _uiState.asStateFlow()

    init {
        val savedToken = store.getGitHubToken()
        val cachedUser = store.getCachedUser()
        val savedTreeUri = store.getLocalFolderUri()
        val savedFontSize = store.getTerminalFontSizeSp()
        val savedAutoFit = store.getTerminalAutoFit()
        val savedTextColor = store.getTerminalTextColorArgb()
        val storageGranted = hasAllFilesStorageAccess()

        _uiState.update {
            it.copy(
                auth = AuthUiState(
                    isSignedIn = savedToken.isNotBlank(),
                    token = savedToken,
                    user = cachedUser
                ),
                localFolderUri = savedTreeUri,
                hasAllFilesAccess = storageGranted,
                terminalFontSizeSp = savedFontSize,
                terminalAutoFit = savedAutoFit,
                terminalTextColorArgb = savedTextColor,
                isOnline = connectivityObserver.isOnlineNow()
            )
        }

        if (storageGranted) {
            jumpToLocalDownloads()
        } else if (savedTreeUri.isNotBlank()) {
            loadLocalFolder(Uri.parse(savedTreeUri))
        }

        observeConnectivityChanges()
        runBootstrapAndRestore(forceReinstall = false)
    }

    override fun onCleared() {
        devicePollJob?.cancel()
        snapshotCoalesceJob?.cancel()
        statePollJobs.values.forEach { it.cancel() }
        statePollJobs.clear()
        connectivityObserver.dispose()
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

    fun markLaunchSplashCompleted() {
        if (!_uiState.value.hasCompletedLaunchSplash) {
            _uiState.update { it.copy(hasCompletedLaunchSplash = true) }
        }
    }

    private fun observeConnectivityChanges() {
        viewModelScope.launch {
            var wasOnline = connectivityObserver.isOnlineNow()
            connectivityObserver.isOnline.collect { online ->
                _uiState.update { state ->
                    state.copy(
                        isOnline = online,
                        errorBanner = if (online && state.errorBanner == NO_INTERNET_MESSAGE) null else state.errorBanner,
                        isLoadingCodespaces = if (online) state.isLoadingCodespaces else false,
                        isLoadingRepos = if (online) state.isLoadingRepos else false,
                        isLoadingMachines = if (online) state.isLoadingMachines else false,
                        isLoadingChangeMachines = if (online) state.isLoadingChangeMachines else false,
                        isUpdatingMachine = if (online) state.isUpdatingMachine else false
                    )
                }
                if (!online) {
                    statePollJobs.values.forEach { it.cancel() }
                    statePollJobs.clear()
                    var abortedConnectingSession = false
                    sessions.values.forEach { s ->
                        if (s.isConnecting) {
                            abortedConnectingSession = true
                            s.connectJob?.cancel()
                            s.connectJob = null
                            s.isConnecting = false
                            s.isConnected = false
                            s.isPtyRunning = false
                            s.lastError = NO_INTERNET_MESSAGE
                            s.statusDetail = NO_INTERNET_MESSAGE
                            viewModelScope.launch { s.sshBridge.disconnect() }
                        }
                    }
                    if (abortedConnectingSession) {
                        publishSessionTabs()
                    }
                } else if (!wasOnline) {
                    val snapshot = _uiState.value
                    if (snapshot.auth.isSignedIn && snapshot.bootstrap.isComplete) {
                        refreshCodespaces()
                    }
                }
                wasOnline = online
            }
        }
    }

    private fun isOfflineErrorText(message: String?): Boolean {
        val m = message.orEmpty()
        return m.contains("Unable to resolve host", ignoreCase = true) ||
            m.contains("No address associated with hostname", ignoreCase = true) ||
            m.contains("Network is unreachable", ignoreCase = true) ||
            m.contains("No internet connection", ignoreCase = true)
    }

    private fun requireOnlineOrShowError(showBanner: Boolean = true): Boolean {
        val online = connectivityObserver.isOnlineNow()
        if (!online) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    isLoadingCodespaces = false,
                    isLoadingRepos = false,
                    isLoadingMachines = false,
                    isLoadingDevcontainers = false,
                    isLoadingChangeMachines = false,
                    isUpdatingMachine = false,
                    errorBanner = if (showBanner) NO_INTERNET_MESSAGE else it.errorBanner
                )
            }
        } else if (!_uiState.value.isOnline) {
            _uiState.update { it.copy(isOnline = true) }
        }
        return online
    }

    fun clearBanners() {
        _uiState.update { it.copy(statusBanner = null, errorBanner = null) }
    }

    fun runBootstrapAndRestore(forceReinstall: Boolean = false) {
        viewModelScope.launch {
            if (!forceReinstall && bootstrapManager.isEnvironmentHealthy()) {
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
        if (!connectivityObserver.isOnlineNow()) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    auth = it.auth.copy(isSigningIn = false, authError = NO_INTERNET_MESSAGE, deviceCode = null)
                )
            }
            return
        }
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
        if (!connectivityObserver.isOnlineNow()) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    auth = it.auth.copy(isSigningIn = false, authError = NO_INTERNET_MESSAGE)
                )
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

                val keyOk = ensureAllPublicKeysRegisteredOnGitHub(token)
                appendDiag("Signed in as @${user.login}; SSH key sync: $keyOk")
                viewModelScope.launch {
                    syncCodespaceSecretsBestEffort(token, repoFullName = null)
                }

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

    private suspend fun ensureAllPublicKeysRegisteredOnGitHub(token: String): Boolean {
        bootstrapManager.ensureSshKeysHealthy()
        val keys = bootstrapManager.readAllPublicKeys()
        if (keys.isEmpty()) return false
        var allOk = true
        for ((index, key) in keys.withIndex()) {
            val suffix = if (index == 0) "" else " #${index + 1}"
            val res = GitHubCodespacesClient.ensurePublicKeyRegistered(
                token = token,
                publicKeyLine = key,
                title = "Codespace Android (${android.os.Build.MODEL})$suffix"
            )
            if (res is ApiResult.Error) {
                allOk = false
                appendDiag("GitHub SSH key upload note (#${index + 1}): ${res.message} (if 403/404, add write:public_key scope or paste key in github.com/settings/keys)")
            }
        }
        return allOk
    }

    private fun syncGitHubAccount(token: String, silent: Boolean) {
        if (!connectivityObserver.isOnlineNow()) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    errorBanner = if (!silent) NO_INTERNET_MESSAGE else it.errorBanner
                )
            }
            return
        }
        viewModelScope.launch {
            when (val userRes = GitHubCodespacesClient.fetchUser(token)) {
                is ApiResult.Success -> {
                    val user = userRes.data
                    store.saveUser(user)
                    bootstrapManager.writeGhHostsYml(token, user.login)

                    val keyOk = ensureAllPublicKeysRegisteredOnGitHub(token)
                    _uiState.update {
                        it.copy(
                            auth = it.auth.copy(
                                user = user,
                                isSignedIn = true,
                                sshKeyUploaded = keyOk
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
        if (!requireOnlineOrShowError(showBanner = true)) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCodespaces = true) }
            when (val res = GitHubCodespacesClient.listCodespaces(token)) {
                is ApiResult.Error -> {
                    val offline = res.isNetworkError || !connectivityObserver.isOnlineNow()
                    _uiState.update {
                        it.copy(
                            isOnline = if (offline) false else it.isOnline,
                            isLoadingCodespaces = false,
                            errorBanner = if (offline) NO_INTERNET_MESSAGE else res.message
                        )
                    }
                }
                is ApiResult.Success -> {
                    val list = res.data.sortedByDescending { it.state == CodespaceState.AVAILABLE }
                    val validNames = list.mapTo(HashSet()) { it.name }
                    // Update cached metadata in active sessions and prune dead deleted sessions
                    list.forEach { cs -> sessions[cs.name]?.codespace = cs }
                    val staleNames = sessions.entries
                        .filter { (name, s) -> name !in validNames && !s.isConnecting }
                        .map { it.key }
                    if (staleNames.isNotEmpty()) {
                        staleNames.forEach { staleName ->
                            val removed = sessions.remove(staleName)
                            synchronized(sessionOrder) { sessionOrder.remove(staleName) }
                            removed?.let { s ->
                                viewModelScope.launch { s.sshBridge.disconnect() }
                            }
                            if (store.getLastActiveCodespace() == staleName) {
                                store.saveLastActiveCodespace("")
                            }
                        }
                        if (_uiState.value.activeSessionName in staleNames) {
                            val nextActive = synchronized(sessionOrder) { sessionOrder.lastOrNull() }
                            if (nextActive != null) {
                                switchActiveSession(nextActive)
                            } else {
                                _terminalSnapshot.value = emptySnapshot
                                _uiState.update { it.copy(activeSessionName = null, remoteEntries = emptyList()) }
                            }
                        }
                    }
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

    private fun handleMissingCodespace(
        codespaceName: String,
        bannerMessage: String = "Codespace no longer exists; list refreshed"
    ) {
        val removed = sessions.remove(codespaceName)
        removed?.connectJob?.cancel()
        removed?.connectJob = null
        synchronized(sessionOrder) { sessionOrder.remove(codespaceName) }
        if (removed != null) {
            viewModelScope.launch { removed.sshBridge.disconnect() }
        }
        if (store.getLastActiveCodespace() == codespaceName) {
            store.saveLastActiveCodespace("")
        }
        val wasActive = _uiState.value.activeSessionName == codespaceName
        if (wasActive) {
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
            }
        }
        _uiState.update { state ->
            state.copy(
                isCreatingCodespace = false,
                persistStatusMessage = "",
                codespaces = state.codespaces.filterNot { it.name == codespaceName },
                statusBanner = null,
                errorBanner = bannerMessage
            )
        }
        appendDiag("[404] $codespaceName no longer exists on GitHub — cleared session and refreshed list.")
        publishSessionTabs()
        refreshCodespaces()
    }

    fun loadRepositoriesForCreation() {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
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

    fun loadRepoCreateOptions(repoFullName: String, branch: String? = null) {
        val token = _uiState.value.auth.token
        val cleaned = repoFullName.trim()
        if (token.isBlank() || !cleaned.contains("/")) {
            _uiState.update {
                it.copy(
                    availableMachines = emptyList(),
                    isLoadingMachines = false,
                    machinesError = null,
                    availableDevcontainers = emptyList(),
                    isLoadingDevcontainers = false
                )
            }
            return
        }
        if (!connectivityObserver.isOnlineNow()) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    isLoadingMachines = false,
                    machinesError = NO_INTERNET_MESSAGE,
                    isLoadingDevcontainers = false
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingMachines = true,
                    machinesError = null,
                    isLoadingDevcontainers = true
                )
            }
            val machinesRes = GitHubCodespacesClient.listRepoMachines(
                token = token,
                repoFullName = cleaned,
                ref = branch?.trim()?.takeIf { it.isNotBlank() }
            )
            val devcontainersRes = GitHubCodespacesClient.listRepoDevcontainers(
                token = token,
                repoFullName = cleaned
            )
            _uiState.update { state ->
                state.copy(
                    availableMachines = (machinesRes as? ApiResult.Success)?.data ?: emptyList(),
                    isLoadingMachines = false,
                    machinesError = (machinesRes as? ApiResult.Error)?.message,
                    availableDevcontainers = (devcontainersRes as? ApiResult.Success)?.data ?: emptyList(),
                    isLoadingDevcontainers = false
                )
            }
        }
    }

    fun openChangeMachineDialog(codespace: CodespaceInfo) {
        val token = _uiState.value.auth.token
        _uiState.update {
            it.copy(
                changeMachineTarget = codespace,
                changeMachineOptions = emptyList(),
                isLoadingChangeMachines = true,
                changeMachineError = null
            )
        }
        if (token.isBlank()) {
            _uiState.update { it.copy(isLoadingChangeMachines = false, changeMachineError = "Sign in to GitHub first") }
            return
        }
        if (!connectivityObserver.isOnlineNow()) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    isLoadingChangeMachines = false,
                    changeMachineError = NO_INTERNET_MESSAGE
                )
            }
            return
        }
        viewModelScope.launch {
            val res = GitHubCodespacesClient.listCodespaceMachines(token, codespace.name)
            val fallbackRepoMachines = if (res is ApiResult.Error && codespace.repoFullName.contains("/")) {
                GitHubCodespacesClient.listRepoMachines(
                    token = token,
                    repoFullName = codespace.repoFullName,
                    ref = codespace.branch.takeIf { it.isNotBlank() }
                )
            } else {
                null
            }
            when {
                res is ApiResult.Success -> {
                    _uiState.update {
                        it.copy(
                            changeMachineOptions = res.data,
                            isLoadingChangeMachines = false,
                            changeMachineError = null
                        )
                    }
                }
                fallbackRepoMachines is ApiResult.Success -> {
                    _uiState.update {
                        it.copy(
                            changeMachineOptions = fallbackRepoMachines.data,
                            isLoadingChangeMachines = false,
                            changeMachineError = null
                        )
                    }
                }
                res is ApiResult.Error -> {
                    if (res.isNotFound) {
                        dismissChangeMachineDialog()
                        handleMissingCodespace(codespace.name)
                    } else {
                        _uiState.update {
                            it.copy(
                                isLoadingChangeMachines = false,
                                changeMachineError = res.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun dismissChangeMachineDialog() {
        _uiState.update {
            it.copy(
                changeMachineTarget = null,
                changeMachineOptions = emptyList(),
                isLoadingChangeMachines = false,
                changeMachineError = null,
                isUpdatingMachine = false
            )
        }
    }

    fun changeCodespaceMachine(
        codespace: CodespaceInfo,
        machineName: String,
        restartIfActive: Boolean = true
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank() || machineName.isBlank()) return
        if (!connectivityObserver.isOnlineNow()) {
            _uiState.update {
                it.copy(
                    isOnline = false,
                    isUpdatingMachine = false,
                    changeMachineError = NO_INTERNET_MESSAGE
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingMachine = true, changeMachineError = null) }
            when (val res = GitHubCodespacesClient.updateCodespaceMachine(token, codespace.name, machineName)) {
                is ApiResult.Error -> {
                    if (res.isNotFound) {
                        dismissChangeMachineDialog()
                        handleMissingCodespace(codespace.name)
                    } else {
                        _uiState.update {
                            it.copy(
                                isUpdatingMachine = false,
                                changeMachineError = res.message
                            )
                        }
                    }
                }
                is ApiResult.Success -> {
                    val updated = res.data
                    appendDiag("Updated machine type for ${updated.displayName} -> ${updated.machineName}")
                    dismissChangeMachineDialog()
                    refreshCodespaces()
                    if (restartIfActive && (codespace.state == CodespaceState.AVAILABLE || codespace.state == CodespaceState.STARTING)) {
                        _uiState.update {
                            it.copy(statusBanner = "Machine updated to ${updated.machineName}; restarting to apply...")
                        }
                        restartCodespaceAndConnect(updated.name)
                    } else {
                        _uiState.update {
                            it.copy(statusBanner = "Machine type updated to ${updated.machineName}")
                        }
                    }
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
        val token = _uiState.value.auth.token
        if (token.isNotBlank()) {
            viewModelScope.launch {
                syncCodespaceSecretsBestEffort(token, repoFullName = null)
            }
        }
    }

    fun getSshKeyPassphrase(): String = store.getSshKeyPassphrase()

    fun saveSshKeyPassphrase(passphrase: String) {
        store.saveSshKeyPassphrase(passphrase)
        _uiState.update {
            it.copy(
                statusBanner = if (passphrase.isEmpty()) "Cleared SSH key passphrase" else "Saved SSH key passphrase"
            )
        }
    }

    fun getAppPublicKeysForDisplay(): String {
        bootstrapManager.ensureSshKeysHealthy()
        return bootstrapManager.readAllPublicKeys().joinToString("\n")
    }

    fun importCustomSshKey(privateKeyPem: String, publicKeyLine: String, passphrase: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                bootstrapManager.importCustomSshKeyPair(
                    privateKeyPem = privateKeyPem,
                    publicKeyLine = publicKeyLine,
                    passphrase = passphrase
                )
            }
            res.onSuccess { pubKey ->
                store.saveSshKeyPassphrase(passphrase)
                val token = _uiState.value.auth.token
                var synced = false
                if (token.isNotBlank()) {
                    synced = ensureAllPublicKeysRegisteredOnGitHub(token)
                }
                appendDiag("Imported custom SSH private key & synced public key to GitHub ($synced)")
                _uiState.update {
                    it.copy(
                        auth = it.auth.copy(sshKeyUploaded = synced || it.auth.sshKeyUploaded),
                        statusBanner = if (synced) {
                            "Imported SSH key & registered with GitHub"
                        } else {
                            "Imported SSH key (${pubKey.take(28)}...)"
                        }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(errorBanner = "SSH key import failed: ${err.message}")
                }
            }
        }
    }

    fun injectPersistenceForRepo(repoFullName: String, branch: String? = null) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isPersistSyncing = true, persistStatusMessage = "Syncing Codespace secrets & .devcontainer for $repoFullName...")
            }
            syncCodespaceSecretsBestEffort(token, repoFullName)
            pendingBootstrapVerifyRepos.add(repoFullName.trim().lowercase())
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
                            errorBanner = maskSecrets("Persistence inject failed: ${res.message}")
                        )
                    }
                }
                is ApiResult.Success -> {
                    val summary = res.data
                    val visNote = if (summary.isPrivate) "Private repo" else "Public repo (AES-256 secret guard active)"
                    val commitTag = summary.commitSha?.take(7)?.let { " @ $it" }.orEmpty()
                    val detailLog = if (summary.filesUpdated > 0) {
                        "Injected ${summary.filesUpdated}/${summary.totalFiles} persistence files into ${summary.repoFullName}@${summary.branch}$commitTag [$visNote]: ${summary.writtenPaths.joinToString(", ")}"
                    } else {
                        "Verified ${summary.totalFiles} persistence files up to date on ${summary.repoFullName}@${summary.branch}$commitTag [$visNote]: ${summary.verifiedPaths.joinToString(", ")}"
                    }
                    val userSummary = if (summary.filesUpdated > 0) {
                        "Injected ${summary.filesUpdated}/${summary.totalFiles} files into ${summary.repoFullName}"
                    } else {
                        "Verified ${summary.totalFiles} persistence files on ${summary.repoFullName}"
                    }
                    appendDiag(detailLog)
                    _uiState.update {
                        it.copy(
                            isPersistSyncing = false,
                            persistStatusMessage = "$userSummary ($visNote)",
                            statusBanner = "$userSummary ($visNote)"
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
        machine: String? = null,
        devcontainerPath: String? = null,
        location: String? = null,
        autoInjectPersist: Boolean = true,
        autoConnect: Boolean = true,
        allowDuplicate: Boolean = false
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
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

            _uiState.update { it.copy(persistStatusMessage = "Syncing Codespace secrets for $repoFullName...") }
            withTimeoutOrNull(10_000L) {
                syncCodespaceSecretsBestEffort(token, repoFullName)
            }

            if (autoInjectPersist) {
                pendingBootstrapVerifyRepos.add(repoFullName.trim().lowercase())
                _uiState.update { it.copy(persistStatusMessage = "Injecting .devcontainer & .persist...") }
                var inj = GitHubCodespacesClient.injectPersistenceIntoRepo(
                    token = token,
                    repoFullName = repoFullName,
                    targetBranch = branch,
                    onStep = { step ->
                        _uiState.update { it.copy(persistStatusMessage = step) }
                    }
                )
                if (inj is ApiResult.Error) {
                    delay(1_200L)
                    inj = GitHubCodespacesClient.injectPersistenceIntoRepo(
                        token = token,
                        repoFullName = repoFullName,
                        targetBranch = branch,
                        onStep = { step ->
                            _uiState.update { it.copy(persistStatusMessage = step) }
                        }
                    )
                }
                when (inj) {
                    is ApiResult.Error -> {
                        val errMsg = maskSecrets("Persistence injection failed for $repoFullName: ${inj.message}")
                        appendDiag(errMsg)
                        _uiState.update {
                            it.copy(
                                isCreatingCodespace = false,
                                persistStatusMessage = "",
                                errorBanner = errMsg
                            )
                        }
                        return@launch
                    }
                    is ApiResult.Success -> {
                        val s = inj.data
                        val commitTag = s.commitSha?.take(7)?.let { " [commit $it]" }.orEmpty()
                        if (s.filesUpdated > 0) {
                            appendDiag("Auto-injected ${s.filesUpdated}/${s.totalFiles} persistence files into ${s.repoFullName}@${s.branch}$commitTag: ${s.writtenPaths.joinToString(", ")}")
                        } else {
                            appendDiag("Verified ${s.totalFiles} persistence files already present on ${s.repoFullName}@${s.branch}$commitTag: ${s.verifiedPaths.joinToString(", ")}")
                        }
                    }
                }
            }

            withTimeoutOrNull(8_000L) {
                ensureAllPublicKeysRegisteredOnGitHub(token)
            }

            when (
                val res = GitHubCodespacesClient.createCodespace(
                    token = token,
                    repoFullName = repoFullName,
                    ref = branch,
                    machine = machine,
                    devcontainerPath = devcontainerPath,
                    location = location
                )
            ) {
                is ApiResult.Error -> {
                    val errorMsg = if (res.isQuotaOrLimitError) {
                        GitHubCodespacesClient.formatQuotaLimitError(res.message)
                    } else {
                        maskSecrets(res.message)
                    }
                    _uiState.update {
                        it.copy(
                            isCreatingCodespace = false,
                            persistStatusMessage = "",
                            errorBanner = errorMsg
                        )
                    }
                }
                is ApiResult.Success -> {
                    val created = res.data
                    sessions[created.name]?.sshBridge?.disconnect()
                    tunnelManager.checkProxyHealthy()
                    _uiState.update {
                        it.copy(
                            isCreatingCodespace = false,
                            persistStatusMessage = "",
                            statusBanner = "Created ${created.displayName} (${created.repoShortName})"
                        )
                    }
                    refreshCodespaces()
                    enforceSafeIdleTimeoutIfNeeded(token, created)
                    if (autoConnect) {
                        connectToCodespace(created, forceReconnect = true)
                    }
                }
            }
        }
    }

    fun createRepoAndCodespace(
        repoName: String,
        isPrivate: Boolean = true,
        machine: String? = null,
        location: String? = null,
        autoInjectPersist: Boolean = true,
        autoConnect: Boolean = true
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isCreatingCodespace = true, persistStatusMessage = "Creating GitHub repository $repoName...")
            }
            when (val repoRes = GitHubCodespacesClient.createRepository(token, repoName, isPrivate)) {
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(isCreatingCodespace = false, persistStatusMessage = "", errorBanner = maskSecrets(repoRes.message))
                    }
                }
                is ApiResult.Success -> {
                    val repo = repoRes.data
                    pendingBootstrapVerifyRepos.add(repo.fullName.trim().lowercase())
                    _uiState.update {
                        it.copy(persistStatusMessage = "Waiting for initial commit on ${repo.fullName}@${repo.defaultBranch}...")
                    }
                    val branchReady = GitHubCodespacesClient.waitForBranchCommitReady(
                        token = token,
                        repoFullName = repo.fullName,
                        branch = repo.defaultBranch,
                        maxAttempts = 20
                    )
                    if (branchReady is ApiResult.Error) {
                        appendDiag("Initial commit wait warning for ${repo.fullName}: ${branchReady.message}")
                    }
                    loadRepositoriesForCreation()
                    createCodespace(
                        repoFullName = repo.fullName,
                        branch = repo.defaultBranch,
                        machine = machine,
                        location = location,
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
        if (!requireOnlineOrShowError(showBanner = true)) return
        viewModelScope.launch {
            when (val res = GitHubCodespacesClient.startCodespace(token, codespaceName)) {
                is ApiResult.Error -> {
                    statePollJobs.remove(codespaceName)?.cancel()
                    when {
                        res.isNotFound -> handleMissingCodespace(codespaceName)
                        res.isQuotaOrLimitError -> _uiState.update {
                            it.copy(errorBanner = GitHubCodespacesClient.formatQuotaLimitError(res.message))
                        }
                        else -> _uiState.update { it.copy(errorBanner = res.message) }
                    }
                }
                is ApiResult.Success -> {
                    _uiState.update { state ->
                        state.copy(
                            statusBanner = "Starting ${res.data.displayName}...",
                            codespaces = state.codespaces.map { cs ->
                                if (cs.name == codespaceName) res.data else cs
                            }
                        )
                    }
                    enforceSafeIdleTimeoutIfNeeded(token, res.data)
                    if (res.data.state != CodespaceState.AVAILABLE) {
                        pollCodespaceStateUntilSettled(codespaceName, targetStop = false)
                    }
                }
            }
        }
    }

    fun stopCodespace(codespaceName: String) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
        val active = sessions[codespaceName]
        viewModelScope.launch {
            if (active != null && active.sshBridge.isConnected) {
                _uiState.update {
                    it.copy(statusBanner = "Backing up before stopping ${active.codespace.displayName}...")
                }
                withTimeoutOrNull(8_000L) {
                    val ws = shellQuote(active.remoteWorkspacePath)
                    active.sshBridge.executeCommand(
                        "if [ -f $ws/.devcontainer/backup.sh ]; then bash $ws/.devcontainer/backup.sh --quiet --reason=stop; fi"
                    ) { _, _ -> }
                }
            }
            disconnectSession(codespaceName, skipBackup = true)
            when (val res = GitHubCodespacesClient.stopCodespace(token, codespaceName)) {
                is ApiResult.Error -> {
                    if (res.isNotFound) handleMissingCodespace(codespaceName)
                    else _uiState.update { it.copy(errorBanner = res.message) }
                }
                is ApiResult.Success -> {
                    _uiState.update { state ->
                        state.copy(
                            statusBanner = "Stopping ${res.data.displayName}...",
                            codespaces = state.codespaces.map { cs ->
                                if (cs.name == codespaceName) res.data else cs
                            }
                        )
                    }
                    if (res.data.state != CodespaceState.SHUTDOWN) {
                        pollCodespaceStateUntilSettled(codespaceName, targetStop = true)
                    }
                }
            }
        }
    }

    private fun pollCodespaceStateUntilSettled(codespaceName: String, targetStop: Boolean) {
        statePollJobs.remove(codespaceName)?.cancel()
        val job = viewModelScope.launch {
            val token = _uiState.value.auth.token
            if (token.isBlank()) return@launch
            repeat(45) { idx ->
                delay(if (idx < 15) 1_000L else 1_500L)
                if (!connectivityObserver.isOnlineNow()) return@launch
                val poll = GitHubCodespacesClient.getCodespace(token, codespaceName)
                if (poll is ApiResult.Error) {
                    if (poll.isNotFound) {
                        handleMissingCodespace(codespaceName)
                    } else if (poll.isQuotaOrLimitError) {
                        _uiState.update {
                            it.copy(errorBanner = GitHubCodespacesClient.formatQuotaLimitError(poll.message))
                        }
                    }
                    return@launch
                }
                if (poll is ApiResult.Success) {
                    val updated = poll.data
                    updateCodespaceInInventory(updated)
                    val settled = if (targetStop) {
                        updated.state == CodespaceState.SHUTDOWN
                    } else {
                        updated.state == CodespaceState.AVAILABLE || updated.state == CodespaceState.SHUTDOWN
                    }
                    if (settled) return@launch
                }
            }
        }
        statePollJobs[codespaceName] = job
    }

    private fun updateCodespaceInInventory(updated: CodespaceInfo) {
        _uiState.update { state ->
            if (state.codespaces.none { it.name == updated.name }) state
            else state.copy(
                codespaces = state.codespaces.map { cs ->
                    if (cs.name == updated.name) updated else cs
                }
            )
        }
    }

    private fun enforceSafeIdleTimeoutIfNeeded(
        token: String,
        codespace: CodespaceInfo,
        session: ManagedSession? = null
    ) {
        val targetMinutes = GitHubCodespacesClient.DEFAULT_IDLE_TIMEOUT_MINUTES
        if (codespace.idleTimeoutMinutes <= targetMinutes) return
        viewModelScope.launch {
            when (val patched = GitHubCodespacesClient.updateCodespaceIdleTimeout(token, codespace.name, targetMinutes)) {
                is ApiResult.Success -> {
                    session?.codespace = patched.data
                    updateCodespaceInInventory(patched.data)
                    appendDiag("[${codespace.repoShortName}] Idle timeout lowered to ${patched.data.idleTimeoutMinutes}m (quota protection)")
                }
                is ApiResult.Error -> {
                    appendDiag("[${codespace.repoShortName}] Idle timeout ${targetMinutes}m patch skipped: ${patched.message}")
                }
            }
        }
    }

    fun deleteCodespace(codespaceName: String) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
        val existingCs = _uiState.value.codespaces.firstOrNull { it.name == codespaceName }
        disconnectSession(codespaceName)
        viewModelScope.launch {
            _uiState.update {
                it.copy(statusBanner = "Deleting ${existingCs?.displayName ?: codespaceName}...")
            }
            when (val res = GitHubCodespacesClient.deleteCodespace(token, codespaceName)) {
                is ApiResult.Error -> {
                    if (res.isNotFound) {
                        handleMissingCodespace(codespaceName, "Codespace was already deleted; list refreshed")
                    } else {
                        _uiState.update { it.copy(errorBanner = "Delete failed: ${res.message}") }
                    }
                }
                is ApiResult.Success -> {
                    _uiState.update { state ->
                        state.copy(
                            codespaces = state.codespaces.filterNot { cs -> cs.name == codespaceName },
                            statusBanner = "Deleted ${existingCs?.displayName ?: codespaceName}"
                        )
                    }
                    refreshCodespaces()
                }
            }
        }
    }

    fun updateTerminalFontPreferences(fontSizeSp: Float, autoFit: Boolean) {
        val clamped = fontSizeSp.coerceIn(6.5f, 18.0f)
        store.saveTerminalFontSizeSp(clamped)
        store.saveTerminalAutoFit(autoFit)
        _uiState.update {
            it.copy(
                terminalFontSizeSp = clamped,
                terminalAutoFit = autoFit
            )
        }
    }

    fun updateTerminalTextColor(argb: Int) {
        store.saveTerminalTextColorArgb(argb)
        _uiState.update {
            it.copy(terminalTextColorArgb = argb)
        }
    }

    // -------------------------------------------------------------------------
    // Zero-Manual Multi-Codespace Tunnel + PTY Session Manager
    // -------------------------------------------------------------------------

    fun connectToCodespace(
        codespace: CodespaceInfo,
        forceReconnect: Boolean = false,
        skipStateWait: Boolean = false,
        onReadyForTerminal: () -> Unit = {}
    ) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) return

        val existing = sessions[codespace.name]
        if (!forceReconnect && existing != null &&
            (existing.isConnected || (existing.isConnecting && existing.connectJob?.isActive == true))
        ) {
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

        session.connectJob?.cancel()

        if (forceReconnect || !session.isConnected) {
            session.isPtyRunning = false
            session.isConnected = false
            session.shellGeneration++
        }

        session.codespace = codespace

        if (!connectivityObserver.isOnlineNow()) {
            session.isConnecting = false
            session.isConnected = false
            session.isPtyRunning = false
            session.connectElapsedSec = 0
            session.lastError = NO_INTERNET_MESSAGE
            session.statusDetail = NO_INTERNET_MESSAGE
            switchActiveSession(codespace.name)
            onReadyForTerminal()
            _uiState.update {
                it.copy(
                    isOnline = false,
                    errorBanner = NO_INTERNET_MESSAGE
                )
            }
            return
        }

        session.isConnecting = true
        session.connectElapsedSec = 0
        session.lastError = null
        session.statusDetail = if (skipStateWait) "Probing SSH..." else "Checking container..."
        switchActiveSession(codespace.name)
        onReadyForTerminal()

        session.connectJob = viewModelScope.launch {
            val tickerJob = launch {
                while (isActive && session.isConnecting) {
                    delay(1_000L)
                    if (session.isConnecting) {
                        session.connectElapsedSec += 1
                        publishSessionTabs()
                    }
                }
            }

            suspend fun failSessionImmediately(reason: String, offline: Boolean = false) {
                session.isConnecting = false
                session.isConnected = false
                session.isPtyRunning = false
                session.connectElapsedSec = 0
                session.lastError = reason
                session.statusDetail = reason
                session.sshBridge.disconnect()
                publishSessionTabs()
                _uiState.update {
                    it.copy(
                        isOnline = if (offline) false else it.isOnline,
                        errorBanner = reason
                    )
                }
            }

            try {
                // Always close any half-open/stale tunnel and verify loopback proxy before starting a fresh handshake
                session.sshBridge.disconnect()
                tunnelManager.checkProxyHealthy()

                if (!connectivityObserver.isOnlineNow()) {
                    failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                    return@launch
                }

                // Only sync GitHub SSH keys before connect if not already confirmed uploaded in this session
                if (!_uiState.value.auth.sshKeyUploaded) {
                    withTimeoutOrNull(6_000L) {
                        ensureAllPublicKeysRegisteredOnGitHub(token)
                    }
                }

                var current = when (val getRes = withTimeoutOrNull(if (skipStateWait) 6_000L else 10_000L) {
                    GitHubCodespacesClient.getCodespace(token, codespace.name)
                }) {
                    is ApiResult.Success -> {
                        updateCodespaceInInventory(getRes.data)
                        getRes.data
                    }
                    is ApiResult.Error -> {
                        if (getRes.isNotFound) {
                            handleMissingCodespace(codespace.name)
                            return@launch
                        }
                        if (getRes.isQuotaOrLimitError) {
                            statePollJobs.remove(codespace.name)?.cancel()
                            failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(getRes.message))
                            return@launch
                        }
                        if (getRes.isNetworkError || !connectivityObserver.isOnlineNow() || isOfflineErrorText(getRes.message)) {
                            failSessionImmediately(
                                if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(getRes.message)) NO_INTERNET_MESSAGE else getRes.message,
                                offline = !connectivityObserver.isOnlineNow() || isOfflineErrorText(getRes.message)
                            )
                            return@launch
                        }
                        codespace
                    }
                    null -> {
                        if (!connectivityObserver.isOnlineNow()) {
                            failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                            return@launch
                        }
                        codespace
                    }
                }
                session.codespace = current
                publishSessionTabs()

                val overallReadinessDeadlineMs = System.currentTimeMillis() + 30L * 60L * 1000L

                fun formatElapsedLabel(sec: Int): String {
                    return if (sec >= 60) "${sec / 60}m ${sec % 60}s" else "${sec}s"
                }

                suspend fun waitThroughStoppingAndStartIfNeeded(reasonPrefix: String): Boolean {
                    if (current.state == CodespaceState.STOPPING) {
                        val stopWaitStartMs = System.currentTimeMillis()
                        while (isActive && current.state == CodespaceState.STOPPING && System.currentTimeMillis() < overallReadinessDeadlineMs) {
                            if (!connectivityObserver.isOnlineNow()) {
                                failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                                return false
                            }
                            val elapsedMs = System.currentTimeMillis() - stopWaitStartMs
                            val elapsedSec = (elapsedMs / 1000L).toInt()
                            val stateLabel = current.rawState.ifBlank { "ShuttingDown" }
                            updateSessionStatus(session, "$reasonPrefix ($stateLabel) • ${formatElapsedLabel(elapsedSec)}")
                            delay(if (elapsedMs < 20_000L) 1_000L else 1_500L)
                            if (!connectivityObserver.isOnlineNow()) {
                                failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                                return false
                            }
                            when (val poll = GitHubCodespacesClient.getCodespace(token, codespace.name)) {
                                is ApiResult.Success -> {
                                    val prev = current.state
                                    current = poll.data
                                    session.codespace = current
                                    if (prev != current.state) {
                                        updateCodespaceInInventory(current)
                                        publishSessionTabs()
                                    }
                                }
                                is ApiResult.Error -> {
                                    if (poll.isNotFound) {
                                        handleMissingCodespace(codespace.name)
                                        return false
                                    }
                                    if (poll.isQuotaOrLimitError) {
                                        statePollJobs.remove(codespace.name)?.cancel()
                                        failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(poll.message))
                                        return false
                                    }
                                    if (poll.isNetworkError || !connectivityObserver.isOnlineNow() || isOfflineErrorText(poll.message)) {
                                        failSessionImmediately(
                                            if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(poll.message)) NO_INTERNET_MESSAGE else poll.message,
                                            offline = !connectivityObserver.isOnlineNow() || isOfflineErrorText(poll.message)
                                        )
                                        return false
                                    }
                                }
                            }
                        }
                    }
                    if (current.state == CodespaceState.SHUTDOWN) {
                        if (!connectivityObserver.isOnlineNow()) {
                            failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                            return false
                        }
                        updateSessionStatus(session, "Starting Codespace...")
                        when (val wake = GitHubCodespacesClient.startCodespace(token, codespace.name)) {
                            is ApiResult.Success -> {
                                current = wake.data
                                session.codespace = current
                                updateCodespaceInInventory(current)
                                publishSessionTabs()
                            }
                            is ApiResult.Error -> {
                                if (wake.isNotFound) {
                                    handleMissingCodespace(codespace.name)
                                    return false
                                }
                                if (wake.isQuotaOrLimitError) {
                                    statePollJobs.remove(codespace.name)?.cancel()
                                    failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(wake.message))
                                    return false
                                }
                                if (wake.isNetworkError || !connectivityObserver.isOnlineNow() || isOfflineErrorText(wake.message)) {
                                    failSessionImmediately(
                                        if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(wake.message)) NO_INTERNET_MESSAGE else wake.message,
                                        offline = !connectivityObserver.isOnlineNow() || isOfflineErrorText(wake.message)
                                    )
                                    return false
                                }
                                if (wake.code in listOf(401, 402, 403, 422) || wake.isRateLimited) {
                                    statePollJobs.remove(codespace.name)?.cancel()
                                    failSessionImmediately(maskSecrets(wake.message))
                                    return false
                                }
                                appendDiag("Start notice for ${codespace.name}: ${wake.message}")
                            }
                        }
                    }
                    return true
                }

                suspend fun waitUntilCodespaceAvailable(allowStartingProbePass: Boolean): Boolean {
                    val pollStartMs = System.currentTimeMillis()
                    var lastStartTriggerMs = if (current.state == CodespaceState.STARTING) pollStartMs else 0L
                    var stoppingLoops = 0
                    var consecutiveStartFailures = 0

                    while (isActive && current.state != CodespaceState.AVAILABLE) {
                        if (!connectivityObserver.isOnlineNow()) {
                            failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                            return false
                        }
                        val nowMs = System.currentTimeMillis()
                        if (nowMs >= overallReadinessDeadlineMs) {
                            updateSessionStatus(session, "Timed out waiting for container (${current.rawState})")
                            return false
                        }
                        if (allowStartingProbePass &&
                            current.state == CodespaceState.STARTING &&
                            current.rawState.trim().lowercase() == "starting"
                        ) {
                            return true
                        }
                        val elapsedMs = nowMs - pollStartMs
                        val elapsedSec = (elapsedMs / 1000L).toInt()
                        if (current.state == CodespaceState.STOPPING) {
                            stoppingLoops++
                            val stateLabel = current.rawState.ifBlank { "ShuttingDown" }
                            updateSessionStatus(session, "Stopping ($stateLabel) • ${formatElapsedLabel(elapsedSec)}")
                        } else if (current.state == CodespaceState.SHUTDOWN) {
                            if (elapsedMs - lastStartTriggerMs > 6_000L) {
                                lastStartTriggerMs = elapsedMs
                                updateSessionStatus(session, "Starting Codespace • ${formatElapsedLabel(elapsedSec)}")
                                when (val startRes = GitHubCodespacesClient.startCodespace(token, codespace.name)) {
                                    is ApiResult.Success -> {
                                        consecutiveStartFailures = 0
                                        current = startRes.data
                                        session.codespace = current
                                        updateCodespaceInInventory(current)
                                        publishSessionTabs()
                                        if (current.state == CodespaceState.AVAILABLE) {
                                            return true
                                        }
                                    }
                                    is ApiResult.Error -> {
                                        consecutiveStartFailures++
                                        if (startRes.isNotFound) {
                                            handleMissingCodespace(codespace.name)
                                            return false
                                        }
                                        if (startRes.isQuotaOrLimitError) {
                                            statePollJobs.remove(codespace.name)?.cancel()
                                            failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(startRes.message))
                                            return false
                                        }
                                        if (startRes.isNetworkError || !connectivityObserver.isOnlineNow() || isOfflineErrorText(startRes.message)) {
                                            failSessionImmediately(
                                                if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(startRes.message)) NO_INTERNET_MESSAGE else startRes.message,
                                                offline = !connectivityObserver.isOnlineNow() || isOfflineErrorText(startRes.message)
                                            )
                                            return false
                                        }
                                        if (startRes.code in listOf(401, 402, 403, 422) ||
                                            startRes.isRateLimited ||
                                            consecutiveStartFailures >= 3
                                        ) {
                                            statePollJobs.remove(codespace.name)?.cancel()
                                            failSessionImmediately(maskSecrets(startRes.message))
                                            return false
                                        }
                                    }
                                }
                            }
                        } else {
                            val apiDetail = current.rawState.takeIf { it.isNotBlank() } ?: current.state.label
                            val msg = when {
                                current.state == CodespaceState.REBUILDING ->
                                    "Building ($apiDetail) • ${formatElapsedLabel(elapsedSec)}"
                                apiDetail.equals("Provisioning", ignoreCase = true) ||
                                    apiDetail.equals("Queued", ignoreCase = true) ||
                                    apiDetail.equals("Awaiting", ignoreCase = true) ||
                                    apiDetail.equals("Creating", ignoreCase = true) ->
                                    "Preparing ($apiDetail) • ${formatElapsedLabel(elapsedSec)}"
                                else ->
                                    "Starting ($apiDetail) • ${formatElapsedLabel(elapsedSec)}"
                            }
                            updateSessionStatus(session, msg)
                        }

                        val waitInterval = when {
                            elapsedMs < 15_000L -> 1_000L
                            elapsedMs < 60_000L -> 1_500L
                            elapsedMs < 180_000L -> 2_500L
                            else -> 4_000L
                        }
                        delay(waitInterval)
                        if (!connectivityObserver.isOnlineNow()) {
                            failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                            return false
                        }
                        when (val poll = GitHubCodespacesClient.getCodespace(token, codespace.name)) {
                            is ApiResult.Success -> {
                                val previousState = current.state
                                current = poll.data
                                session.codespace = current
                                if (previousState != current.state) {
                                    updateCodespaceInInventory(current)
                                    publishSessionTabs()
                                    appendDiag("[${current.repoShortName}] State transition: ${previousState.label} -> ${current.rawState}")
                                }
                            }
                            is ApiResult.Error -> {
                                if (poll.isNotFound) {
                                    handleMissingCodespace(codespace.name)
                                    return false
                                }
                                if (poll.isQuotaOrLimitError) {
                                    statePollJobs.remove(codespace.name)?.cancel()
                                    failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(poll.message))
                                    return false
                                }
                                if (poll.isNetworkError || !connectivityObserver.isOnlineNow() || isOfflineErrorText(poll.message)) {
                                    failSessionImmediately(
                                        if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(poll.message)) NO_INTERNET_MESSAGE else poll.message,
                                        offline = !connectivityObserver.isOnlineNow() || isOfflineErrorText(poll.message)
                                    )
                                    return false
                                }
                                if (poll.isRateLimited) {
                                    statePollJobs.remove(codespace.name)?.cancel()
                                    failSessionImmediately(maskSecrets(poll.message))
                                    return false
                                }
                            }
                        }
                        if (stoppingLoops > 18) {
                            when (val retryStart = GitHubCodespacesClient.startCodespace(token, codespace.name)) {
                                is ApiResult.Error -> {
                                    if (retryStart.isNotFound) {
                                        handleMissingCodespace(codespace.name)
                                        return false
                                    }
                                    if (retryStart.isQuotaOrLimitError) {
                                        statePollJobs.remove(codespace.name)?.cancel()
                                        failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(retryStart.message))
                                        return false
                                    }
                                }
                                is ApiResult.Success -> Unit
                            }
                            stoppingLoops = 0
                        }
                    }
                    return current.state == CodespaceState.AVAILABLE
                }

                if (!waitThroughStoppingAndStartIfNeeded("Stopping")) return@launch
                if (!waitUntilCodespaceAvailable(allowStartingProbePass = skipStateWait)) {
                    if (isActive && session.isConnecting && current.state != CodespaceState.AVAILABLE) {
                        val reason = "Codespace stayed in '${current.rawState}' past 30m readiness window."
                        failSessionImmediately(reason)
                    }
                    return@launch
                }

                var lastConnectError: Throwable? = null
                val maxTunnelAttempts = 40
                var consecutiveAuthFails = 0
                var attempt = 0
                while (attempt < maxTunnelAttempts && isActive && System.currentTimeMillis() < overallReadinessDeadlineMs) {
                    if (!connectivityObserver.isOnlineNow()) {
                        failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                        return@launch
                    }
                    attempt++
                    updateSessionStatus(
                        session,
                        if (attempt == 1) "Probing SSH..."
                        else "Connecting SSH (attempt $attempt • ${formatElapsedLabel(session.connectElapsedSec)})..."
                    )
                    val res = attemptOpenTunnelOnce(session, current, token)
                    if (res.isSuccess) {
                        lastConnectError = null
                        break
                    } else {
                        lastConnectError = res.exceptionOrNull()
                        val errDetail = maskSecrets(lastConnectError?.message ?: "SSH tunnel failed")
                        appendDiag("[${current.repoShortName}] Probe $attempt failed: $errDetail")
                        session.sshBridge.disconnect()
                        if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(errDetail)) {
                            failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                            return@launch
                        }
                        if (GitHubCodespacesClient.isQuotaLimitErrorText(errDetail)) {
                            statePollJobs.remove(codespace.name)?.cancel()
                            failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(errDetail))
                            return@launch
                        }
                        if (errDetail.contains("127.0.0.1", ignoreCase = true) ||
                            errDetail.contains("proxy", ignoreCase = true)
                        ) {
                            tunnelManager.checkProxyHealthy()
                        }
                        if (errDetail.contains("404", ignoreCase = true) ||
                            errDetail.contains("codespace not found", ignoreCase = true)
                        ) {
                            val checkMissing = withTimeoutOrNull(6_000L) {
                                GitHubCodespacesClient.getCodespace(token, codespace.name)
                            }
                            if (checkMissing is ApiResult.Error && checkMissing.isNotFound) {
                                handleMissingCodespace(codespace.name)
                                return@launch
                            }
                        }

                        // Refresh state before deciding backoff vs auth failure
                        when (val pollRes = withTimeoutOrNull(8_000L) {
                            GitHubCodespacesClient.getCodespace(token, codespace.name)
                        }) {
                            is ApiResult.Error -> {
                                if (pollRes.isNotFound) {
                                    handleMissingCodespace(codespace.name)
                                    return@launch
                                }
                                if (pollRes.isQuotaOrLimitError) {
                                    statePollJobs.remove(codespace.name)?.cancel()
                                    failSessionImmediately(GitHubCodespacesClient.formatQuotaLimitError(pollRes.message))
                                    return@launch
                                }
                                if (pollRes.isNetworkError || !connectivityObserver.isOnlineNow() || isOfflineErrorText(pollRes.message)) {
                                    failSessionImmediately(
                                        if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(pollRes.message)) NO_INTERNET_MESSAGE else pollRes.message,
                                        offline = !connectivityObserver.isOnlineNow() || isOfflineErrorText(pollRes.message)
                                    )
                                    return@launch
                                }
                            }
                            is ApiResult.Success -> {
                                current = pollRes.data
                                session.codespace = current
                                updateCodespaceInInventory(current)
                                publishSessionTabs()
                            }
                            null -> {
                                if (!connectivityObserver.isOnlineNow()) {
                                    failSessionImmediately(NO_INTERNET_MESSAGE, offline = true)
                                    return@launch
                                }
                            }
                        }

                        if (!waitThroughStoppingAndStartIfNeeded("Stopping")) return@launch

                        if (current.state != CodespaceState.AVAILABLE) {
                            consecutiveAuthFails = 0
                            val apiState = current.rawState.ifBlank { current.state.label }
                            updateSessionStatus(session, "Starting ($apiState)...")
                            if (!waitUntilCodespaceAvailable(allowStartingProbePass = false)) return@launch
                            continue
                        }

                        val isAuthErr = errDetail.contains("Auth fail", ignoreCase = true) ||
                            errDetail.contains("USERAUTH fail", ignoreCase = true) ||
                            errDetail.contains("publickey auth rejected", ignoreCase = true)
                        if (isAuthErr) {
                            consecutiveAuthFails++
                            if (consecutiveAuthFails >= 4) {
                                break
                            }
                        } else {
                            consecutiveAuthFails = 0
                        }

                        if (attempt < maxTunnelAttempts && System.currentTimeMillis() < overallReadinessDeadlineMs) {
                            val backoffMs = (attempt * 800L + 600L).coerceAtMost(3_500L)
                            updateSessionStatus(
                                session,
                                if (isAuthErr) {
                                    "Waiting for SSH key sync (attempt ${attempt + 1})..."
                                } else {
                                    "Waiting for sshd (${backoffMs}ms)..."
                                }
                            )
                            delay(backoffMs)
                        }
                    }
                }

                if (lastConnectError != null) {
                    val rawMsg = maskSecrets(lastConnectError.message ?: "SSH tunnel failed")
                    val reason = if (!connectivityObserver.isOnlineNow() || isOfflineErrorText(rawMsg)) {
                        NO_INTERNET_MESSAGE
                    } else {
                        rawMsg
                    }
                    failSessionImmediately(reason, offline = reason == NO_INTERNET_MESSAGE)
                    return@launch
                }

                refreshCodespaces()
                session.isConnected = true
                session.lastError = null
                store.saveLastActiveCodespace(current.name)
                enforceSafeIdleTimeoutIfNeeded(token, current, session)
                updateSessionStatus(session, "SSH ready — syncing credentials & workspace hooks...")

                // Sync local public keys, /root access, resolve live $HOME, and deliver key/token + startup sync
                withTimeoutOrNull(20_000L) {
                    session.sshBridge.authorizeLocalPublicKeysOnRemote(bootstrapManager.readAllPublicKeys())
                    session.sshBridge.ensureRootAccessBestEffort()
                    provisionPersistKeyAndStartupSync(session)
                }

                // Start live interactive xterm-256color PTY shell
                updateSessionStatus(session, "Starting shell...")
                startPtyForSession(session)

                // Run mandatory first-backup bootstrap & GitHub API verification in background if not yet verified
                viewModelScope.launch {
                    runMandatoryFirstBackupAndVerifyIfNeeded(session)
                }

                // Preload remote workspace files for SFTP tab
                loadRemoteDirectoryForSession(session, session.remoteWorkspacePath, fallbackToHome = true)
            } catch (_: CancellationException) {
                // Handled cleanly by cancel / restart / recreate caller
            } catch (e: Exception) {
                val reason = maskSecrets(e.message ?: "Connection failed")
                session.isConnecting = false
                session.isConnected = false
                session.isPtyRunning = false
                session.lastError = reason
                session.statusDetail = "Failed: $reason"
                session.sshBridge.disconnect()
                publishSessionTabs()
                _uiState.update { it.copy(errorBanner = reason) }
            } finally {
                tickerJob.cancel()
                if (session.connectJob === kotlin.coroutines.coroutineContext[Job]) {
                    session.connectJob = null
                }
            }
        }
    }

    private suspend fun attemptOpenTunnelOnce(
        session: ManagedSession,
        codespace: CodespaceInfo,
        token: String
    ): Result<String> {
        session.sshBridge.disconnect()
        bootstrapManager.ensureSshKeysHealthy()

        val resolvedIdentityPath: String?
        if (session.hasResolvedUser) {
            resolvedIdentityPath = session.resolvedIdentityPath
        } else {
            updateSessionStatus(session, "Resolving SSH config...")
            val cfg = withTimeoutOrNull(4_000L) {
                tunnelManager.resolveSshConfig(codespace.name, token, timeoutMs = 3_500L)
            }
            if (cfg != null) {
                session.remoteUsername = if (cfg.isExplicitUser) cfg.user else "vscode"
                session.hasResolvedUser = cfg.isExplicitUser
                session.resolvedIdentityPath = cfg.identityFile
                resolvedIdentityPath = cfg.identityFile
                if (cfg.errorMessage != null) {
                    appendDiag("SSH --config notice (${codespace.name}): ${cfg.errorMessage}")
                }
                appendDiag("SSH --config (${codespace.name}): user=${session.remoteUsername} host=${cfg.hostname ?: "-"} explicit=${cfg.isExplicitUser} identity=${cfg.identityFile ?: "default"}")
            } else {
                resolvedIdentityPath = session.resolvedIdentityPath
                if (!session.hasResolvedUser) {
                    session.remoteUsername = "vscode"
                }
                appendDiag("SSH --config timed out after 5s for ${codespace.name}; probing default user ${session.remoteUsername}")
            }
        }

        val sshPassphrase = store.getSshKeyPassphrase()
        val identities = bootstrapManager.readIdentityMaterials(preferredIdentityPath = resolvedIdentityPath).map { (name, pair) ->
            SshIdentityMaterial(
                name = name,
                privateKeyPem = pair.first,
                publicKeyLine = pair.second,
                passphrase = sshPassphrase
            )
        }
        val fallbackKey = bootstrapManager.readPrivateKey()
        if (identities.isEmpty() && fallbackKey.isBlank()) {
            return Result.failure(IllegalStateException("Local Ed25519 SSH key missing. Re-run setup from Account sheet."))
        }

        val candidateUsers = listOf(session.remoteUsername, "vscode", "codespace", "root", "node")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        var lastFailure: Throwable? = null
        val triedUsers = mutableListOf<String>()
        var didTryGhExecAuthorize = false

        for ((idx, candidateUser) in candidateUsers.withIndex()) {
            triedUsers.add(candidateUser)
            session.remoteUsername = candidateUser
            session.remoteHomePath = if (candidateUser == "root") "/root" else "/home/$candidateUser"
            session.remoteWorkspacePath = "/workspaces/${codespace.repoShortName}"
            session.currentRemotePath = session.remoteWorkspacePath

            if (idx > 0) {
                updateSessionStatus(session, "Retrying SSH auth as $candidateUser...")
                appendDiag("Falling back SSH auth user to '$candidateUser' for ${codespace.name}")
            }

            val proxy = tunnelManager.createStdioProxy(codespace.name, token) { errLine ->
                appendDiag("[${codespace.repoShortName}] $errLine")
                updateSessionStatus(session, "${codespace.repoShortName}: ${maskSecrets(errLine)}")
            }
            val result = withTimeoutOrNull(16_000L) {
                session.sshBridge.connectViaGhStdio(
                    username = candidateUser,
                    codespaceName = codespace.name,
                    privateKeyPem = fallbackKey,
                    stdioProxy = proxy,
                    identities = identities,
                    passphrase = sshPassphrase,
                    timeoutMs = 14_000L,
                    onStage = { stage ->
                        updateSessionStatus(session, stage)
                    }
                )
            }
            if (result == null) {
                val errTail = proxy.recentStderr()
                proxy.close()
                session.sshBridge.disconnect()
                val msg = if (errTail.isNotBlank()) "SSH probe timed out after 14s ($errTail)" else "SSH probe timed out after 14s"
                return Result.failure(IllegalStateException(maskSecrets(msg)))
            }
            if (result.isSuccess) {
                session.hasResolvedUser = true
                return result
            }

            val err = result.exceptionOrNull()
            lastFailure = err
            val msg = err?.message.orEmpty()
            val isAuthFail = msg.contains("Auth fail", ignoreCase = true) ||
                msg.contains("USERAUTH fail", ignoreCase = true)
            if (!isAuthFail) {
                return Result.failure(err ?: IllegalStateException("SSH tunnel failed"))
            }

            // On first auth failure: register all public keys on GitHub and attempt one-shot `gh codespace ssh` key injection
            if (!didTryGhExecAuthorize) {
                didTryGhExecAuthorize = true
                withTimeoutOrNull(8_000L) {
                    val synced = ensureAllPublicKeysRegisteredOnGitHub(token)
                    _uiState.update { it.copy(auth = it.auth.copy(sshKeyUploaded = synced || it.auth.sshKeyUploaded)) }
                }
                updateSessionStatus(session, "Authorizing SSH public key in container...")
                val allPubKeys = bootstrapManager.readAllPublicKeys()
                val ghExecRes = tunnelManager.authorizePublicKeysViaGhExec(
                    codespaceName = codespace.name,
                    token = token,
                    publicKeys = allPubKeys,
                    timeoutMs = 12_000L
                )
                if (ghExecRes.success) {
                    appendDiag("[${codespace.repoShortName}] Authorized ${allPubKeys.size} SSH key(s) via gh codespace ssh exec; retrying $candidateUser")
                    val retryProxy = tunnelManager.createStdioProxy(codespace.name, token) { errLine ->
                        appendDiag("[${codespace.repoShortName}] $errLine")
                        updateSessionStatus(session, "${codespace.repoShortName}: ${maskSecrets(errLine)}")
                    }
                    val retryResult = withTimeoutOrNull(16_000L) {
                        session.sshBridge.connectViaGhStdio(
                            username = candidateUser,
                            codespaceName = codespace.name,
                            privateKeyPem = fallbackKey,
                            stdioProxy = retryProxy,
                            identities = identities,
                            passphrase = sshPassphrase,
                            timeoutMs = 14_000L,
                            onStage = { stage -> updateSessionStatus(session, stage) }
                        )
                    }
                    if (retryResult != null && retryResult.isSuccess) {
                        session.hasResolvedUser = true
                        return retryResult
                    } else {
                        retryProxy.close()
                        session.sshBridge.disconnect()
                        retryResult?.exceptionOrNull()?.let { lastFailure = it }
                    }
                } else {
                    appendDiag("[${codespace.repoShortName}] gh codespace ssh exec key-sync notice: ${ghExecRes.errorMessage ?: "exit ${ghExecRes.exitCode}"}")
                }
            }
        }

        val rawErr = lastFailure?.message ?: "Auth fail for methods 'publickey,password'"
        val fpList = bootstrapManager.computeKeyFingerprints().joinToString(", ") { "${it.first}:${it.second}" }
        return Result.failure(
            IllegalStateException(
                "SSH publickey auth rejected for ${triedUsers.joinToString("/")} ($rawErr). Keys [$fpList]. Ensure key is in github.com/settings/keys or Account sheet, set SSH passphrase if encrypted, or tap Restart."
            )
        )
    }

    fun retryConnectActive(codespaceName: String? = _uiState.value.activeSessionName) {
        val name = codespaceName ?: return
        val session = sessions[name]
        val cs = session?.codespace ?: _uiState.value.codespaces.firstOrNull { it.name == name } ?: return
        connectToCodespace(cs, forceReconnect = true, skipStateWait = false)
    }

    fun forceProbeSshNow(codespaceName: String? = _uiState.value.activeSessionName) {
        val name = codespaceName ?: return
        val session = sessions[name]
        val cs = session?.codespace ?: _uiState.value.codespaces.firstOrNull { it.name == name } ?: return
        appendDiag("Forcing direct SSH probe for ${cs.repoShortName}...")
        connectToCodespace(cs, forceReconnect = true, skipStateWait = true)
    }

    fun cancelActiveConnection(codespaceName: String? = _uiState.value.activeSessionName) {
        val name = codespaceName ?: return
        val session = sessions[name] ?: return
        session.connectJob?.cancel()
        session.connectJob = null
        session.isConnecting = false
        session.isConnected = false
        session.isPtyRunning = false
        session.connectElapsedSec = 0
        session.lastError = "Connection cancelled"
        session.statusDetail = "Cancelled"
        publishSessionTabs()
        viewModelScope.launch {
            session.sshBridge.disconnect()
        }
    }

    fun restartCodespaceAndConnect(codespaceName: String? = _uiState.value.activeSessionName) {
        val name = codespaceName ?: return
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
        val session = sessions[name]
        val cs = session?.codespace ?: _uiState.value.codespaces.firstOrNull { it.name == name } ?: return

        session?.connectJob?.cancel()
        val activeSession = session ?: ManagedSession(cs).also { created ->
            sessions[cs.name] = created
            synchronized(sessionOrder) {
                if (!sessionOrder.contains(cs.name)) sessionOrder.add(cs.name)
            }
        }
        activeSession.isPtyRunning = false
        activeSession.isConnected = false
        activeSession.isConnecting = true
        activeSession.hasResolvedUser = false
        activeSession.resolvedIdentityPath = null
        activeSession.lastError = null
        activeSession.connectElapsedSec = 0
        activeSession.shellGeneration++
        activeSession.statusDetail = "Restarting Codespace container..."
        switchActiveSession(cs.name)

        activeSession.connectJob = viewModelScope.launch {
            try {
                activeSession.sshBridge.disconnect()
                tunnelManager.checkProxyHealthy()
                val latestRes = GitHubCodespacesClient.getCodespace(token, cs.name)
                if (latestRes is ApiResult.Error) {
                    if (latestRes.isNotFound) {
                        handleMissingCodespace(cs.name)
                        return@launch
                    }
                    if (latestRes.isQuotaOrLimitError) {
                        val msg = GitHubCodespacesClient.formatQuotaLimitError(latestRes.message)
                        activeSession.isConnecting = false
                        activeSession.lastError = msg
                        activeSession.statusDetail = msg
                        publishSessionTabs()
                        _uiState.update { it.copy(errorBanner = msg) }
                        return@launch
                    }
                }
                var latest = (latestRes as? ApiResult.Success)?.data ?: cs
                if (latest.state != CodespaceState.SHUTDOWN) {
                    if (latest.state != CodespaceState.STOPPING) {
                        updateSessionStatus(activeSession, "Stopping container before restart...")
                        val stopRes = GitHubCodespacesClient.stopCodespace(token, cs.name)
                        if (stopRes is ApiResult.Error && stopRes.isNotFound) {
                            handleMissingCodespace(cs.name)
                            return@launch
                        }
                    }
                    repeat(35) {
                        if (!isActive) return@launch
                        val poll = GitHubCodespacesClient.getCodespace(token, cs.name)
                        if (poll is ApiResult.Success) {
                            latest = poll.data
                            activeSession.codespace = latest
                            publishSessionTabs()
                            updateSessionStatus(activeSession, "Waiting for ${latest.rawState.ifBlank { latest.state.label }} to finish...")
                            if (latest.state == CodespaceState.SHUTDOWN) {
                                return@repeat
                            }
                        } else if (poll is ApiResult.Error) {
                            if (poll.isNotFound) {
                                handleMissingCodespace(cs.name)
                                return@launch
                            }
                            if (poll.isQuotaOrLimitError) {
                                val msg = GitHubCodespacesClient.formatQuotaLimitError(poll.message)
                                activeSession.isConnecting = false
                                activeSession.lastError = msg
                                activeSession.statusDetail = msg
                                publishSessionTabs()
                                _uiState.update { it.copy(errorBanner = msg) }
                                return@launch
                            }
                        }
                        delay(2_000L)
                    }
                    refreshCodespaces()
                }
                updateSessionStatus(activeSession, "Starting fresh container...")
                val startRes = GitHubCodespacesClient.startCodespace(token, cs.name)
                if (startRes is ApiResult.Success) {
                    latest = startRes.data
                    activeSession.codespace = latest
                    enforceSafeIdleTimeoutIfNeeded(token, latest, activeSession)
                } else if (startRes is ApiResult.Error) {
                    if (startRes.isNotFound) {
                        handleMissingCodespace(cs.name)
                        return@launch
                    }
                    if (startRes.isQuotaOrLimitError || startRes.code in listOf(401, 402, 403, 422) || startRes.isRateLimited) {
                        val msg = if (startRes.isQuotaOrLimitError) {
                            GitHubCodespacesClient.formatQuotaLimitError(startRes.message)
                        } else {
                            maskSecrets(startRes.message)
                        }
                        activeSession.isConnecting = false
                        activeSession.lastError = msg
                        activeSession.statusDetail = msg
                        publishSessionTabs()
                        _uiState.update { it.copy(errorBanner = msg) }
                        return@launch
                    }
                }
                refreshCodespaces()
                delay(1_500L)
                connectToCodespace(latest, forceReconnect = true, skipStateWait = false)
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                activeSession.isConnecting = false
                activeSession.statusDetail = e.message ?: "Restart failed"
                publishSessionTabs()
                _uiState.update { it.copy(errorBanner = "Restart failed: ${e.message}") }
            }
        }
    }

    fun recreateActiveCodespace(codespaceName: String? = _uiState.value.activeSessionName) {
        val name = codespaceName ?: return
        val token = _uiState.value.auth.token
        if (token.isBlank()) return
        if (!requireOnlineOrShowError(showBanner = true)) return
        val session = sessions[name]
        val cs = session?.codespace ?: _uiState.value.codespaces.firstOrNull { it.name == name } ?: return
        if (!cs.repoFullName.contains("/")) {
            _uiState.update { it.copy(errorBanner = "Cannot recreate: repository metadata missing") }
            return
        }

        session?.connectJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isCreatingCodespace = true, statusBanner = "Recreating ${cs.repoShortName}...") }
            session?.let {
                it.isConnecting = true
                it.isConnected = false
                it.isPtyRunning = false
                updateSessionStatus(it, "Deleting wedged container...")
                it.sshBridge.disconnect()
            }

            when (val del = GitHubCodespacesClient.deleteCodespace(token, cs.name)) {
                is ApiResult.Error -> {
                    if (!del.isNotFound) {
                        session?.let {
                            it.isConnecting = false
                            updateSessionStatus(it, "Delete failed")
                        }
                        _uiState.update {
                            it.copy(isCreatingCodespace = false, errorBanner = "Failed to delete Codespace: ${del.message}")
                        }
                        return@launch
                    }
                    // 404 means the stale container is already gone; proceed cleanly to create a fresh one
                }
                is ApiResult.Success -> Unit
            }

            sessions.remove(cs.name)
            synchronized(sessionOrder) { sessionOrder.remove(cs.name) }
            publishSessionTabs()

            withTimeoutOrNull(10_000L) {
                syncCodespaceSecretsBestEffort(token, cs.repoFullName)
            }
            pendingBootstrapVerifyRepos.add(cs.repoFullName.trim().lowercase())
            val injRes = GitHubCodespacesClient.injectPersistenceIntoRepo(
                token = token,
                repoFullName = cs.repoFullName,
                targetBranch = cs.branch.takeIf { it.isNotBlank() },
                onStep = { step ->
                    _uiState.update { it.copy(persistStatusMessage = step) }
                }
            )
            when (injRes) {
                is ApiResult.Error -> {
                    appendDiag("Recreate persistence inject notice for ${cs.repoFullName}: ${injRes.message}")
                }
                is ApiResult.Success -> {
                    val s = injRes.data
                    val commitTag = s.commitSha?.take(7)?.let { " [commit $it]" }.orEmpty()
                    if (s.filesUpdated > 0) {
                        appendDiag("Recreate injected ${s.filesUpdated}/${s.totalFiles} persistence files into ${s.repoFullName}@${s.branch}$commitTag: ${s.writtenPaths.joinToString(", ")}")
                    } else {
                        appendDiag("Recreate verified ${s.totalFiles} persistence files on ${s.repoFullName}@${s.branch}$commitTag")
                    }
                }
            }

            when (
                val createdRes = GitHubCodespacesClient.createCodespace(
                    token = token,
                    repoFullName = cs.repoFullName,
                    ref = cs.branch.takeIf { it.isNotBlank() },
                    machine = cs.machineCode.takeIf { it.isNotBlank() }
                )
            ) {
                is ApiResult.Error -> {
                    val msg = if (createdRes.isQuotaOrLimitError) {
                        GitHubCodespacesClient.formatQuotaLimitError(createdRes.message)
                    } else {
                        "Recreate failed: ${createdRes.message}"
                    }
                    _uiState.update {
                        it.copy(isCreatingCodespace = false, errorBanner = msg)
                    }
                }
                is ApiResult.Success -> {
                    val fresh = createdRes.data
                    sessions[fresh.name]?.sshBridge?.disconnect()
                    tunnelManager.checkProxyHealthy()
                    _uiState.update {
                        it.copy(isCreatingCodespace = false, statusBanner = "Created fresh ${fresh.displayName}")
                    }
                    refreshCodespaces()
                    enforceSafeIdleTimeoutIfNeeded(token, fresh)
                    connectToCodespace(fresh, forceReconnect = true)
                }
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

    fun disconnectSession(codespaceName: String, skipBackup: Boolean = false) {
        val removed = sessions.remove(codespaceName) ?: return
        removed.connectJob?.cancel()
        synchronized(sessionOrder) { sessionOrder.remove(codespaceName) }
        viewModelScope.launch {
            if (!skipBackup && removed.sshBridge.isConnected) {
                withTimeoutOrNull(7_000L) {
                    val ws = shellQuote(removed.remoteWorkspacePath)
                    removed.sshBridge.executeCommand(
                        "if [ -f $ws/.devcontainer/backup.sh ]; then bash $ws/.devcontainer/backup.sh --quiet --reason=disconnect; fi"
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

    private suspend fun syncCodespaceSecretsBestEffort(token: String, repoFullName: String?) {
        val persistKey = store.getOrCreatePersistKey()
        val syncRes = GitHubCodespacesClient.syncCodespaceSecrets(
            token = token,
            persistKey = persistKey,
            repoFullName = repoFullName
        )
        val scopeLabel = repoFullName?.substringAfterLast('/') ?: "user"
        appendDiag("[$scopeLabel] Codespaces secrets API sync: persistKey=${syncRes.persistKeySynced}, gitToken=${syncRes.tokenSynced}")
        if (syncRes.notes.isNotEmpty() && (!syncRes.persistKeySynced || !syncRes.tokenSynced)) {
            appendDiag("[$scopeLabel] Codespaces secrets note (SSH credential fallback active): ${syncRes.notes.first()}")
        }
    }

    private suspend fun resolveAndUpdateRemoteIdentity(session: ManagedSession) {
        if (!session.sshBridge.isConnected) return
        var resolvedUser: String? = null
        var resolvedHome: String? = null
        session.sshBridge.executeCommand("printf '__CS_ENV__:%s|%s\n' \"$(id -un 2>/dev/null || echo vscode)\" \"\${HOME:-}\"") { line, _ ->
            if (line.startsWith("__CS_ENV__:")) {
                val parts = line.removePrefix("__CS_ENV__:").split("|", limit = 2)
                resolvedUser = parts.getOrNull(0)?.trim()?.takeIf { it.isNotBlank() }
                resolvedHome = parts.getOrNull(1)?.trim()?.takeIf { it.startsWith("/") }
            }
        }
        val updatedUser = resolvedUser ?: session.remoteUsername
        val updatedHome = resolvedHome ?: if (updatedUser == "root") "/root" else "/home/$updatedUser"
        session.remoteUsername = updatedUser
        session.remoteHomePath = updatedHome
        session.hasResolvedUser = true
        if (_uiState.value.activeSessionName == session.codespace.name) {
            _uiState.update { it.copy(remoteHomePath = updatedHome) }
        }
        publishSessionTabs()
    }

    private suspend fun provisionPersistSecretsViaStdin(session: ManagedSession) {
        if (!session.sshBridge.isConnected) return
        val passkey = store.getOrCreatePersistKey().replace("\n", "").replace("\r", "")
        val gitToken = _uiState.value.auth.token.trim().replace("\n", "").replace("\r", "")
        val payload = "$passkey\n$gitToken\n".toByteArray(Charsets.UTF_8)
        val script = """
            IFS= read -r _k || true
            IFS= read -r _t || true
            _H="${'$'}{HOME:-}"
            [ -n "${'$'}_H" ] && [ "${'$'}_H" != "/" ] || _H="$(getent passwd "$(id -u)" 2>/dev/null | cut -d: -f6 || echo /home/vscode)"
            umask 077
            mkdir -p "${'$'}_H/.config/codespace-persist"
            if [ -n "${'$'}_k" ]; then
              printf '%s' "${'$'}_k" > "${'$'}_H/.config/codespace-persist/key"
              chmod 600 "${'$'}_H/.config/codespace-persist/key"
            fi
            if [ -n "${'$'}_t" ]; then
              printf '%s' "${'$'}_t" > "${'$'}_H/.config/codespace-persist/git-token"
              chmod 600 "${'$'}_H/.config/codespace-persist/git-token"
            fi
            cat > "${'$'}_H/.config/codespace-persist/git-cred-helper.sh" <<'EOF'
#!/usr/bin/env bash
_tok="${'$'}{CODESPACE_GIT_TOKEN:-${'$'}{GITHUB_TOKEN:-}}"
if [ -z "${'$'}{_tok}" ] && [ -r "${'$'}{HOME}/.config/codespace-persist/git-token" ]; then
  _tok="$(tr -d '\r\n' < "${'$'}{HOME}/.config/codespace-persist/git-token" 2>/dev/null || true)"
fi
if [ -n "${'$'}{_tok}" ]; then
  printf 'username=x-access-token\npassword=%s\n' "${'$'}{_tok}"
fi
EOF
            chmod 700 "${'$'}_H/.config/codespace-persist/git-cred-helper.sh"
            if command -v git >/dev/null 2>&1; then
              git config --global credential.helper "${'$'}_H/.config/codespace-persist/git-cred-helper.sh" 2>/dev/null || true
            fi
        """.trimIndent()
        session.sshBridge.executeCommandWithStdin("bash -s", payload) { _, _ -> }
    }

    private suspend fun provisionPersistKeyAndStartupSync(session: ManagedSession) {
        if (!session.sshBridge.isConnected) return
        resolveAndUpdateRemoteIdentity(session)
        provisionPersistSecretsViaStdin(session)

        val ws = shellQuote(session.remoteWorkspacePath)
        val fallbackRestore = TerminalCommandHelper.buildFallbackBackupRestoreSnippet(session.remoteWorkspacePath)
        val cmd = buildString {
            append("if [ -f $ws/.devcontainer/boot.sh ]; then bash $ws/.devcontainer/boot.sh >/tmp/codespace-boot.log 2>&1 || true; fi; ")
            append(fallbackRestore)
            append("; _D=\"stopped\"; if [ -f /tmp/codespace-persist-daemon.pid ] && kill -0 \"\$(cat /tmp/codespace-persist-daemon.pid 2>/dev/null || true)\" 2>/dev/null; then _D=\"auto-300s\"; fi; ")
            append("if [ -f $ws/.persist/manifest.json ]; then ")
            append("_TS=\$(sed -n 's/.*\"updatedAt\":[[:space:]]*\"\\([^\"]*\\)\".*/\\1/p' $ws/.persist/manifest.json | head -n1); ")
            append("printf 'PERSIST_STATUS:%s|%s\\n' \"\$_D\" \"\${_TS:-ready}\"; ")
            append("else printf 'PERSIST_STATUS:%s|armed\\n' \"\$_D\"; fi")
        }
        val statusOut = mutableListOf<String>()
        withTimeoutOrNull(14_000L) {
            session.sshBridge.executeCommand(cmd) { line, _ ->
                if (line.startsWith("PERSIST_STATUS:")) {
                    statusOut.add(line.removePrefix("PERSIST_STATUS:").trim())
                }
            }
        }
        val parsed = statusOut.lastOrNull()
        if (!parsed.isNullOrBlank()) {
            val parts = parsed.split("|", limit = 2)
            val daemonLabel = parts.getOrNull(0).orEmpty()
            val updatedAt = parts.getOrNull(1).orEmpty()
            val summary = if (updatedAt.isNotBlank() && updatedAt != "ready" && updatedAt != "armed") {
                "Persist $daemonLabel • Last snapshot $updatedAt"
            } else {
                "Persist $daemonLabel ($updatedAt)"
            }
            _uiState.update { it.copy(persistStatusMessage = summary) }
        }
    }

    private suspend fun runMandatoryFirstBackupAndVerifyIfNeeded(session: ManagedSession) {
        val token = _uiState.value.auth.token
        val repoFull = session.codespace.repoFullName.trim()
        val branch = session.codespace.branch.trim().ifBlank { "main" }
        val repoKey = "${repoFull.lowercase()}@$branch"
        if (token.isBlank() || !repoFull.contains("/")) return
        if (!session.sshBridge.isConnected) return

        val forceBootstrap = pendingBootstrapVerifyRepos.contains(repoFull.lowercase())
        if (!forceBootstrap && verifiedSnapshotRepos.contains(repoKey)) return

        val preCheck = GitHubCodespacesClient.verifyPersistSnapshotOnRemote(token, repoFull, branch)
        if (!forceBootstrap && preCheck is ApiResult.Success && preCheck.data.isComplete) {
            verifiedSnapshotRepos.add(repoKey)
            return
        }

        val ws = session.remoteWorkspacePath
        if (!checkRemoteFileExists(session, "$ws/.devcontainer/backup.sh")) {
            val injRes = injectPersistenceInActiveWorkspaceSuspend(session, runStartupSync = false)
            if (injRes.isFailure) return
        }

        _uiState.update {
            it.copy(persistStatusMessage = "Running initial encrypted backup & verifying GitHub snapshot...")
        }
        provisionPersistSecretsViaStdin(session)
        val cmd = "cd ${shellQuote(ws)} && bash .devcontainer/backup.sh --reason=manual"
        val outLines = mutableListOf<String>()
        val backupExit = withTimeoutOrNull(90_000L) {
            session.sshBridge.executeCommand(cmd) { line, _ ->
                val cleanLine = maskSecrets(line)
                if (cleanLine.isNotBlank()) outLines.add(cleanLine)
            }.getOrNull()
        }
        val lastBackupMsg = outLines.lastOrNull() ?: "exit=$backupExit"
        appendDiag("[${session.codespace.repoShortName}] First backup run: $lastBackupMsg")

        var verified: gh.codespace.ssh.network.PersistRemoteVerification? = null
        repeat(5) { idx ->
            when (val verifyRes = GitHubCodespacesClient.verifyPersistSnapshotOnRemote(token, repoFull, branch)) {
                is ApiResult.Success -> {
                    verified = verifyRes.data
                    if (verifyRes.data.isComplete) return@repeat
                }
                is ApiResult.Error -> Unit
            }
            if (idx < 4) delay(1_500L)
        }

        val finalState = verified
        if (finalState != null && finalState.isComplete) {
            pendingBootstrapVerifyRepos.remove(repoFull.lowercase())
            verifiedSnapshotRepos.add(repoKey)
            val sha7 = finalState.commitSha?.take(7).orEmpty()
            val msg = "Verified snapshot on $repoFull@$branch [$sha7] (secretsEncrypted=true)"
            appendDiag("[${session.codespace.repoShortName}] $msg")
            _uiState.update {
                it.copy(
                    persistStatusMessage = "Persist active • Verified snapshot [$sha7] (secretsEncrypted=true)",
                    statusBanner = msg
                )
            }
        } else {
            val detail = buildString {
                append("syncCommit=${finalState?.hasSyncCommit ?: false}")
                append(", manifest=${finalState?.manifestFound ?: false}")
                append(", secretsEncrypted=${finalState?.secretsEncrypted ?: false}")
            }
            appendDiag("[${session.codespace.repoShortName}] Initial backup verification incomplete ($detail)")
            _uiState.update {
                it.copy(persistStatusMessage = "Backup ran ($detail)")
            }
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
                val count = result.getOrNull() ?: CodespacePersistenceTemplates.buildTemplateFiles(null, session.codespace.repoPrivate).size
                appendDiag("[${session.codespace.repoShortName}] Persistence installed & armed ($count files)")
                session.emulator.feedLocalText("\r\n\u001b[32m[Persistence installed ($count files): .devcontainer + .persist armed]\u001b[0m\r\n")
                if (_uiState.value.activeSessionName == session.codespace.name) {
                    _terminalSnapshot.value = session.emulator.snapshot()
                }
                _uiState.update {
                    it.copy(
                        isPersistSyncing = false,
                        persistStatusMessage = "Installed $count files & active",
                        statusBanner = "Installed $count backup/restore files in ${session.codespace.repoShortName}"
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
    ): Result<Int> {
        val token = _uiState.value.auth.token
        val repoFull = session.codespace.repoFullName
        if (token.isNotBlank() && repoFull.contains("/")) {
            when (
                val repoRes = GitHubCodespacesClient.injectPersistenceIntoRepo(
                    token = token,
                    repoFullName = repoFull,
                    targetBranch = session.codespace.branch
                )
            ) {
                is ApiResult.Success -> {
                    val s = repoRes.data
                    val commitTag = s.commitSha?.take(7)?.let { " @ $it" }.orEmpty()
                    appendDiag("[${session.codespace.repoShortName}] Repo persistence verified (${s.filesUpdated}/${s.totalFiles} updated)$commitTag")
                }
                is ApiResult.Error -> {
                    appendDiag("[${session.codespace.repoShortName}] Repo API persistence skipped (${repoRes.message}); syncing directly via SSH")
                }
            }
        }

        val ws = session.remoteWorkspacePath
        // Retire conflicting legacy scripts before writing unified .devcontainer scripts
        session.sshBridge.executeCommand(
            "rm -f ${shellQuote("$ws/.persist/sync.sh")} ${shellQuote("$ws/.persist/auto-backup.sh")} ${shellQuote("$ws/.persist/sync.log")} ${shellQuote("$ws/.devcontainer/setup-ssh.sh")} ${shellQuote("$ws/.devcontainer/post-start.sh")} 2>/dev/null || true"
        ) { _, _ -> }
        val existingRes = mutableListOf<String>()
        session.sshBridge.executeCommand(
            "if [ -f ${shellQuote("$ws/.devcontainer/devcontainer.json")} ]; then cat ${shellQuote("$ws/.devcontainer/devcontainer.json")}; fi"
        ) { line, isErr -> if (!isErr) existingRes.add(line) }
        val existingJson = existingRes.joinToString("\n").ifBlank { null }
        val files = CodespacePersistenceTemplates.buildTemplateFiles(
            existingDevcontainerJson = existingJson,
            isPrivateRepo = session.codespace.repoPrivate
        )
        require(files.isNotEmpty()) { "Persistence template list is empty" }
        var writtenCount = 0
        for (file in files) {
            require(file.content.isNotBlank()) { "Persistence template ${file.path} is empty" }
            val targetPath = "$ws/${file.path}"
            val b64 = Base64.getEncoder().encodeToString(file.content.toByteArray(Charsets.UTF_8))
            val parent = shellQuote(targetPath.substringBeforeLast('/'))
            val quotedTarget = shellQuote(targetPath)
            val chmodPart = if (file.path.endsWith(".sh")) " && chmod +x $quotedTarget" else ""
            val writeCmd = "mkdir -p $parent && printf '%s' '$b64' | base64 -d > $quotedTarget$chmodPart && test -s $quotedTarget"
            var errLine: String? = null
            val execRes = session.sshBridge.executeCommand(writeCmd) { line, isErr ->
                if (isErr && errLine == null) errLine = line
            }
            if (execRes.isFailure || execRes.getOrDefault(-1) != 0) {
                return Result.failure(
                    IllegalStateException(
                        execRes.exceptionOrNull()?.message ?: errLine ?: "Write/verify failed for ${file.path}"
                    )
                )
            }
            writtenCount++
        }
        if (runStartupSync) {
            provisionPersistKeyAndStartupSync(session)
        } else {
            provisionPersistKeyOnly(session)
        }
        return Result.success(writtenCount)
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
            val fallbackRestore = TerminalCommandHelper.buildFallbackBackupRestoreSnippet(ws)
            val cmd = "bash ${shellQuote("$ws/.devcontainer/restore.sh")} --force && ($fallbackRestore)"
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
        provisionPersistSecretsViaStdin(session)
    }

    private suspend fun checkRemoteFileExists(session: ManagedSession, path: String): Boolean {
        val out = mutableListOf<String>()
        session.sshBridge.executeCommand("if [ -f ${shellQuote(path)} ]; then echo YES; fi") { l, _ -> out.add(l) }
        return out.any { it.trim() == "YES" }
    }

    private fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\"'\"'") + "'"

    private fun updateSessionStatus(session: ManagedSession, detail: String) {
        if (session.statusDetail == detail) return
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
                statusDetail = s.statusDetail,
                rawState = s.codespace.rawState,
                connectElapsedSec = s.connectElapsedSec,
                lastError = s.lastError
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
                scheduleTerminalSnapshotEmit(session)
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
            session.isConnecting = false
            session.connectElapsedSec = 0
            session.lastError = null
            session.statusDetail = "Shell ready (${session.remoteUsername})"
            publishSessionTabs()
        }.onFailure { err ->
            val msg = err.message ?: "Shell launch failed"
            session.isPtyRunning = false
            session.isConnecting = false
            session.isConnected = session.sshBridge.isConnected
            session.lastError = msg
            session.statusDetail = "PTY error: $msg"
            appendDiag("[${session.codespace.repoShortName}] PTY launch failed: $msg")
            session.emulator.feedLocalText("\r\n\u001b[31m[Shell launch failed: $msg]\u001b[0m\r\n")
            if (_uiState.value.activeSessionName == session.codespace.name) {
                _terminalSnapshot.value = session.emulator.snapshot()
            }
            publishSessionTabs()
            _uiState.update { it.copy(errorBanner = "Shell launch failed: $msg") }
        }
    }

    private fun scheduleTerminalSnapshotEmit(session: ManagedSession) {
        if (_uiState.value.activeSessionName != session.codespace.name) return
        val nowMs = System.nanoTime() / 1_000_000L
        if (nowMs - lastSnapshotEmitMs >= 14L) {
            lastSnapshotEmitMs = nowMs
            pendingSnapshotSessionName = null
            _terminalSnapshot.value = session.emulator.snapshot()
        } else {
            pendingSnapshotSessionName = session.codespace.name
            if (snapshotCoalesceJob?.isActive != true) {
                snapshotCoalesceJob = viewModelScope.launch {
                    delay(14L)
                    val targetName = pendingSnapshotSessionName ?: return@launch
                    pendingSnapshotSessionName = null
                    val target = sessions[targetName] ?: return@launch
                    if (_uiState.value.activeSessionName == targetName) {
                        lastSnapshotEmitMs = System.nanoTime() / 1_000_000L
                        _terminalSnapshot.value = target.emulator.snapshot()
                    }
                }
            }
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
        val alreadySentForGen = session.lastSentShellGen == session.shellGeneration &&
            session.lastSentPtyCols == cols &&
            session.lastSentPtyRows == rows
        if (session.isPtyRunning && (changed || (forceSync && !alreadySentForGen))) {
            session.lastSentShellGen = session.shellGeneration
            session.lastSentPtyCols = cols
            session.lastSentPtyRows = rows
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
        val normalized = rawText.replace("\r\n", "\n")
        val payload = if (session.emulator.isBracketedPasteMode) {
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

    fun openRemoteCodeEditor(entry: RemoteEntry) {
        if (entry.isDirectory) return
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        if (!RemoteFileTypeClassifier.isEditableCodeOrTextFile(entry.name, entry.sizeBytes)) {
            _uiState.update { it.copy(errorBanner = "${entry.name} is a binary/media file; use Open Externally or Download.") }
            return
        }
        _uiState.update {
            it.copy(
                codeEditor = CodeEditorState(
                    remotePath = entry.fullPath,
                    fileName = entry.name,
                    isLoading = true
                )
            )
        }
        viewModelScope.launch {
            session.sshBridge.readTextFile(entry.fullPath)
                .onSuccess { loaded ->
                    _uiState.update { state ->
                        val current = state.codeEditor
                        if (current?.remotePath == entry.fullPath) {
                            state.copy(
                                codeEditor = current.copy(
                                    initialContent = loaded,
                                    content = loaded,
                                    isLoading = false,
                                    errorMessage = null
                                )
                            )
                        } else {
                            state
                        }
                    }
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        val current = state.codeEditor
                        if (current?.remotePath == entry.fullPath) {
                            state.copy(
                                codeEditor = current.copy(
                                    isLoading = false,
                                    errorMessage = err.message ?: "Unable to read ${entry.name}"
                                )
                            )
                        } else {
                            state
                        }
                    }
                }
        }
    }

    fun openNewRemoteCodeEditor(fileName: String) {
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        val cleaned = fileName.trim()
        if (cleaned.isEmpty() || cleaned.contains('/')) {
            _uiState.update { it.copy(errorBanner = "Enter a valid file name without '/'") }
            return
        }
        val dir = session.currentRemotePath
        val fullPath = if (dir == "/") "/$cleaned" else "$dir/$cleaned"
        _uiState.update {
            it.copy(
                codeEditor = CodeEditorState(
                    remotePath = fullPath,
                    fileName = cleaned,
                    initialContent = "",
                    content = "",
                    isNewFile = true,
                    isLoading = false,
                    errorMessage = null
                )
            )
        }
    }

    fun updateCodeEditorContent(newContent: String) {
        _uiState.update { state ->
            val current = state.codeEditor ?: return@update state
            state.copy(codeEditor = current.copy(content = newContent, errorMessage = null))
        }
    }

    fun toggleCodeEditorWordWrap() {
        _uiState.update { state ->
            val current = state.codeEditor ?: return@update state
            state.copy(codeEditor = current.copy(wordWrap = !current.wordWrap))
        }
    }

    fun saveCodeEditorFile() {
        val editor = _uiState.value.codeEditor ?: return
        if (editor.isLoading || editor.isSaving) return
        val sessionName = _uiState.value.activeSessionName ?: run {
            _uiState.update {
                it.copy(codeEditor = editor.copy(errorMessage = "Codespace SSH session is disconnected"))
            }
            return
        }
        val session = sessions[sessionName] ?: return
        _uiState.update {
            it.copy(codeEditor = editor.copy(isSaving = true, errorMessage = null))
        }
        viewModelScope.launch {
            session.sshBridge.writeTextFile(editor.remotePath, editor.content)
                .onSuccess { writtenBytes ->
                    _uiState.update { state ->
                        val latest = state.codeEditor
                        val updatedEditor = if (latest?.remotePath == editor.remotePath) {
                            latest.copy(
                                initialContent = editor.content,
                                isNewFile = false,
                                isSaving = false,
                                errorMessage = null
                            )
                        } else {
                            latest
                        }
                        state.copy(
                            codeEditor = updatedEditor,
                            statusBanner = "Saved ${editor.fileName} (${writtenBytes} B)"
                        )
                    }
                    loadRemoteDirectoryForSession(session, session.currentRemotePath, fallbackToHome = false)
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        val latest = state.codeEditor
                        if (latest?.remotePath == editor.remotePath) {
                            state.copy(
                                codeEditor = latest.copy(
                                    isSaving = false,
                                    errorMessage = err.message ?: "Failed to save ${editor.fileName}"
                                )
                            )
                        } else {
                            state
                        }
                    }
                }
        }
    }

    fun closeCodeEditor() {
        _uiState.update { it.copy(codeEditor = null) }
    }

    fun setLocalFolderUri(treeUri: Uri): Boolean {
        val grantedRw = runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            appContext.contentResolver.takePersistableUriPermission(treeUri, flags)
            true
        }.getOrElse {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            false
        }

        val tree = DocumentFile.fromTreeUri(appContext, treeUri)
        if (tree == null || !tree.exists() || !tree.canRead()) {
            _uiState.update {
                it.copy(
                    errorBanner = "Android blocked access to that folder. Create/open a subfolder (like Downloads/Codespace) or pick files directly."
                )
            }
            return false
        }

        store.saveLocalFolderUri(treeUri.toString())
        val writable = grantedRw && tree.canWrite()
        _uiState.update {
            it.copy(
                localFolderWritable = writable,
                localPickedOnlyMode = false,
                statusBanner = if (writable) "Linked folder: ${tree.name ?: "Android Folder"}"
                else "Linked read-only folder (downloads will use Save As / Downloads)"
            )
        }
        loadLocalFolder(treeUri)
        return true
    }

    fun stagePickedFilesToLocalPane(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val picked = uris.map { uri ->
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                LocalDocumentItem(
                    uri = uri,
                    name = resolveDisplayName(uri),
                    sizeBytes = resolveFileSize(uri),
                    mimeType = appContext.contentResolver.getType(uri) ?: "*/*",
                    isDirectory = false
                )
            }
            _uiState.update { state ->
                val merged = if (state.localPickedOnlyMode) {
                    (state.localItems + picked).distinctBy { it.uri.toString() }
                } else {
                    picked
                }
                state.copy(
                    localPickedOnlyMode = true,
                    localFolderName = "Picked Files (${merged.size})",
                    localItems = merged.sortedBy { it.name.lowercase() },
                    statusBanner = "Staged ${picked.size} file(s) — tap to push to Codespace"
                )
            }
        }
    }

    fun hasAllFilesStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readGranted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            val writeGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
            readGranted && writeGranted
        }
    }

    fun refreshAllFilesPermissionState() {
        val granted = hasAllFilesStorageAccess()
        val prevGranted = _uiState.value.hasAllFilesAccess
        _uiState.update { it.copy(hasAllFilesAccess = granted) }
        if (granted && (!prevGranted || (_uiState.value.localDirectoryPath.isBlank() && !_uiState.value.localPickedOnlyMode))) {
            jumpToLocalDownloads()
        }
    }

    fun loadLocalFilePath(path: String) {
        if (!hasAllFilesStorageAccess()) {
            _uiState.update { it.copy(hasAllFilesAccess = false) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(path)
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) {
                val fallback = Environment.getExternalStorageDirectory()
                if (fallback.exists() && fallback.canRead() && path != fallback.absolutePath) {
                    loadLocalFilePath(fallback.absolutePath)
                } else {
                    _uiState.update {
                        it.copy(errorBanner = "Cannot open folder: $path")
                    }
                }
                return@launch
            }
            val writable = dir.canWrite()
            val children = (dir.listFiles() ?: emptyArray())
                .map { file ->
                    LocalDocumentItem(
                        uri = Uri.fromFile(file),
                        name = file.name,
                        sizeBytes = if (file.isDirectory) 0L else file.length(),
                        mimeType = if (file.isDirectory) "resource/folder" else guessMimeType(file.name),
                        isDirectory = file.isDirectory
                    )
                }
                .sortedWith(compareByDescending<LocalDocumentItem> { it.isDirectory }.thenBy { it.name.lowercase() })

            val rootPath = Environment.getExternalStorageDirectory().absolutePath
            val displayLabel = when {
                dir.absolutePath == rootPath -> "/storage/emulated/0"
                dir.absolutePath.startsWith(rootPath) -> dir.absolutePath.removePrefix(rootPath).ifBlank { "/" }
                else -> dir.absolutePath
            }

            _uiState.update {
                it.copy(
                    hasAllFilesAccess = true,
                    localDirectoryPath = dir.absolutePath,
                    localFolderUri = Uri.fromFile(dir).toString(),
                    localFolderName = displayLabel,
                    localFolderWritable = writable,
                    localPickedOnlyMode = false,
                    localItems = children
                )
            }
        }
    }

    fun navigateLocalUp() {
        val current = _uiState.value.localDirectoryPath
        if (current.isBlank()) return
        val rootPath = Environment.getExternalStorageDirectory().absolutePath
        if (current == rootPath) return
        val parent = File(current).parentFile ?: return
        if (parent.absolutePath.length >= rootPath.length || parent.canRead()) {
            loadLocalFilePath(parent.absolutePath)
        }
    }

    fun jumpToLocalInternalStorage() {
        val root = Environment.getExternalStorageDirectory()
        loadLocalFilePath(root.absolutePath)
    }

    fun jumpToLocalDownloads() {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val target = if (downloads.exists() && downloads.canRead()) downloads else Environment.getExternalStorageDirectory()
        loadLocalFilePath(target.absolutePath)
    }

    fun jumpToLocalDocuments() {
        val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val target = if (docs.exists() && docs.canRead()) docs else Environment.getExternalStorageDirectory()
        loadLocalFilePath(target.absolutePath)
    }

    fun refreshLocalFolder() {
        val state = _uiState.value
        if (state.hasAllFilesAccess && state.localDirectoryPath.isNotBlank() && !state.localPickedOnlyMode) {
            loadLocalFilePath(state.localDirectoryPath)
            return
        }
        val uriStr = state.localFolderUri
        if (uriStr.isNotBlank() && !state.localPickedOnlyMode) {
            loadLocalFolder(Uri.parse(uriStr))
        }
    }

    private fun loadLocalFolder(treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val tree = DocumentFile.fromTreeUri(appContext, treeUri)
            if (tree == null || !tree.exists() || !tree.canRead()) {
                _uiState.update {
                    it.copy(
                        localFolderUri = "",
                        localFolderName = "No Android folder selected",
                        localFolderWritable = true,
                        localPickedOnlyMode = false,
                        localItems = emptyList()
                    )
                }
                return@launch
            }
            val writable = tree.canWrite()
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
                    localFolderWritable = writable,
                    localPickedOnlyMode = false,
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
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        val doc = if (treeUri.scheme == "file") {
            val filePath = treeUri.path ?: return
            DocumentFile.fromFile(File(filePath))
        } else {
            DocumentFile.fromTreeUri(appContext, treeUri)
        } ?: return
        val folderName = doc.name?.ifBlank { "folder" } ?: "folder"
        val remoteDir = session.currentRemotePath
        val transferId = UUID.randomUUID().toString()
        upsertTransfer(
            TransferRecord(
                id = transferId,
                fileName = "$folderName/ (scanning...)",
                remotePath = "$remoteDir/$folderName",
                direction = TransferDirection.UPLOAD,
                bytesTransferred = 0L,
                totalBytes = 0L,
                status = TransferStatus.IN_PROGRESS,
                detail = "Scanning local folder..."
            )
        )
        viewModelScope.launch {
            session.sshBridge.uploadFolder(appContext, doc, remoteDir) { prog ->
                updateTransferFolderProgress(
                    id = transferId,
                    bytesTransferred = prog.bytesTransferred,
                    totalBytes = prog.totalBytes,
                    fileNameLabel = "$folderName/ (${prog.completedFiles}/${prog.totalFiles})",
                    detail = prog.currentFileName
                )
            }.onSuccess { result ->
                if (result.failedFiles.isEmpty()) {
                    completeTransfer(
                        transferId,
                        result.totalBytes,
                        "Uploaded ${result.transferredFiles} file(s) from $folderName/ to ${result.targetLocation}"
                    )
                } else if (result.transferredFiles > 0) {
                    val summary = "Uploaded ${result.transferredFiles}/${result.totalFiles} files (${result.failedFiles.size} failed)"
                    completeTransfer(transferId, result.totalBytes, summary)
                    appendDiag("[Upload Folder] Failed items: ${result.failedFiles.joinToString("; ")}")
                } else {
                    failTransfer(transferId, "Folder upload failed: ${result.failedFiles.first()}")
                }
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
                refreshLocalFolder()
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Download failed")
            }
        }
    }

    fun downloadRemoteFolderToDefault(entry: RemoteEntry) {
        if (!entry.isDirectory) return
        val state = _uiState.value
        if (state.hasAllFilesAccess && state.localDirectoryPath.isNotBlank() && !state.localPickedOnlyMode) {
            downloadRemoteFolderToFileDirectory(entry, state.localDirectoryPath)
            return
        }
        val uriStr = state.localFolderUri
        if (uriStr.isNotBlank() && state.localFolderWritable && !state.localPickedOnlyMode) {
            downloadRemoteFolderToTreeUri(entry, Uri.parse(uriStr))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            downloadRemoteFolderToDownloadsPublic(entry)
        } else {
            _uiState.update { it.copy(errorBanner = "Choose a writable Android folder to save ${entry.name}/") }
        }
    }

    fun downloadRemoteFolderToTreeUri(entry: RemoteEntry, treeUri: Uri) {
        if (!entry.isDirectory) return
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        viewModelScope.launch {
            val baseTree = withContext(Dispatchers.IO) { DocumentFile.fromTreeUri(appContext, treeUri) }
            if (baseTree == null || !baseTree.exists() || !baseTree.canWrite()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    _uiState.update { it.copy(statusBanner = "Folder was read-only; saving ${entry.name}/ to Downloads/Codespace") }
                    downloadRemoteFolderToDownloadsPublic(entry)
                } else {
                    _uiState.update { it.copy(errorBanner = "Selected Android folder is not writable") }
                }
                return@launch
            }

            val rootFolderDoc: DocumentFile = withContext(Dispatchers.IO) {
                baseTree.findFile(entry.name)?.takeIf { it.isDirectory }
                    ?: baseTree.createDirectory(entry.name)
            } ?: run {
                _uiState.update { it.copy(errorBanner = "Cannot create folder ${entry.name} in destination") }
                return@launch
            }

            val transferId = UUID.randomUUID().toString()
            val targetLabel = "${baseTree.name ?: "Android Folder"}/${entry.name}"
            upsertTransfer(
                TransferRecord(
                    id = transferId,
                    fileName = "${entry.name}/ (scanning...)",
                    remotePath = entry.fullPath,
                    direction = TransferDirection.DOWNLOAD,
                    bytesTransferred = 0L,
                    totalBytes = 0L,
                    status = TransferStatus.IN_PROGRESS,
                    detail = "Scanning remote folder..."
                )
            )

            val dirCache = ConcurrentHashMap<String, DocumentFile>()
            dirCache[""] = rootFolderDoc

            fun ensureSafDir(relSubdir: String): DocumentFile? {
                if (relSubdir.isBlank()) return rootFolderDoc
                dirCache[relSubdir]?.let { return it }
                var currentPath = ""
                var currentDoc: DocumentFile = rootFolderDoc
                for (segment in relSubdir.split('/').filter { it.isNotBlank() }) {
                    currentPath = if (currentPath.isEmpty()) segment else "$currentPath/$segment"
                    val cached = dirCache[currentPath]
                    if (cached != null) {
                        currentDoc = cached
                    } else {
                        val existing = currentDoc.findFile(segment)
                        val created = when {
                            existing != null && existing.isDirectory -> existing
                            existing != null -> {
                                existing.delete()
                                currentDoc.createDirectory(segment)
                            }
                            else -> currentDoc.createDirectory(segment)
                        } ?: return null
                        dirCache[currentPath] = created
                        currentDoc = created
                    }
                }
                return currentDoc
            }

            session.sshBridge.downloadFolder(
                remoteFolderPath = entry.fullPath,
                targetLocationLabel = targetLabel,
                onPrepareSubdir = { relSubdir -> ensureSafDir(relSubdir) },
                onOpenFileOutput = { relFilePath, fileName ->
                    val parentRel = relFilePath.substringBeforeLast('/', "")
                    val parentDoc = ensureSafDir(parentRel) ?: return@downloadFolder null
                    parentDoc.findFile(fileName)?.delete()
                    val created = parentDoc.createFile(guessMimeType(fileName), fileName) ?: return@downloadFolder null
                    appContext.contentResolver.openOutputStream(created.uri, "w")
                },
                onProgress = { prog ->
                    updateTransferFolderProgress(
                        id = transferId,
                        bytesTransferred = prog.bytesTransferred,
                        totalBytes = prog.totalBytes,
                        fileNameLabel = "${entry.name}/ (${prog.completedFiles}/${prog.totalFiles})",
                        detail = prog.currentFileName
                    )
                }
            ).onSuccess { result ->
                if (result.failedFiles.isEmpty()) {
                    completeTransfer(
                        transferId,
                        result.totalBytes,
                        "Downloaded ${result.transferredFiles} file(s) to $targetLabel"
                    )
                } else if (result.transferredFiles > 0) {
                    val summary = "Downloaded ${result.transferredFiles}/${result.totalFiles} files to $targetLabel (${result.failedFiles.size} failed)"
                    completeTransfer(transferId, result.totalBytes, summary)
                    appendDiag("[Download Folder] Failed items: ${result.failedFiles.joinToString("; ")}")
                } else {
                    failTransfer(transferId, "Folder download failed: ${result.failedFiles.first()}")
                }
                if (treeUri.toString() == _uiState.value.localFolderUri) {
                    loadLocalFolder(treeUri)
                }
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Folder download failed")
            }
        }
    }

    private fun downloadRemoteFolderToFileDirectory(entry: RemoteEntry, dirPath: String) {
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        viewModelScope.launch {
            val baseDir = File(dirPath)
            if (!baseDir.exists() || !baseDir.isDirectory || !baseDir.canWrite()) {
                _uiState.update { it.copy(errorBanner = "Local directory is not writable: $dirPath") }
                return@launch
            }
            val destRoot = File(baseDir, entry.name)
            withContext(Dispatchers.IO) { destRoot.mkdirs() }

            val transferId = UUID.randomUUID().toString()
            val targetLabel = "${baseDir.name}/${entry.name}"
            upsertTransfer(
                TransferRecord(
                    id = transferId,
                    fileName = "${entry.name}/ (scanning...)",
                    remotePath = entry.fullPath,
                    direction = TransferDirection.DOWNLOAD,
                    bytesTransferred = 0L,
                    totalBytes = 0L,
                    status = TransferStatus.IN_PROGRESS,
                    detail = "Scanning remote folder..."
                )
            )

            session.sshBridge.downloadFolder(
                remoteFolderPath = entry.fullPath,
                targetLocationLabel = targetLabel,
                onPrepareSubdir = { relSubdir ->
                    val dir = if (relSubdir.isBlank()) destRoot else File(destRoot, relSubdir)
                    dir.mkdirs()
                },
                onOpenFileOutput = { relFilePath, _ ->
                    val outFile = File(destRoot, relFilePath)
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream()
                },
                onProgress = { prog ->
                    updateTransferFolderProgress(
                        id = transferId,
                        bytesTransferred = prog.bytesTransferred,
                        totalBytes = prog.totalBytes,
                        fileNameLabel = "${entry.name}/ (${prog.completedFiles}/${prog.totalFiles})",
                        detail = prog.currentFileName
                    )
                }
            ).onSuccess { result ->
                if (result.failedFiles.isEmpty()) {
                    completeTransfer(
                        transferId,
                        result.totalBytes,
                        "Downloaded ${result.transferredFiles} file(s) to $targetLabel"
                    )
                } else if (result.transferredFiles > 0) {
                    val summary = "Downloaded ${result.transferredFiles}/${result.totalFiles} files to $targetLabel (${result.failedFiles.size} failed)"
                    completeTransfer(transferId, result.totalBytes, summary)
                    appendDiag("[Download Folder] Failed items: ${result.failedFiles.joinToString("; ")}")
                } else {
                    failTransfer(transferId, "Folder download failed: ${result.failedFiles.first()}")
                }
                loadLocalFilePath(dirPath)
            }.onFailure { err ->
                failTransfer(transferId, err.message ?: "Folder download failed")
            }
        }
    }

    fun downloadRemoteFolderToDownloadsPublic(entry: RemoteEntry) {
        if (!entry.isDirectory) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _uiState.update { it.copy(errorBanner = "Choose a destination folder on Android 8/9") }
            return
        }
        val name = _uiState.value.activeSessionName ?: run {
            _uiState.update { it.copy(errorBanner = "Connect a Codespace first") }
            return
        }
        val session = sessions[name] ?: return
        val transferId = UUID.randomUUID().toString()
        val targetLabel = "Downloads/Codespace/${entry.name}"
        upsertTransfer(
            TransferRecord(
                id = transferId,
                fileName = "${entry.name}/ (scanning...)",
                remotePath = entry.fullPath,
                direction = TransferDirection.DOWNLOAD,
                bytesTransferred = 0L,
                totalBytes = 0L,
                status = TransferStatus.IN_PROGRESS,
                detail = "Scanning remote folder..."
            )
        )

        val pendingUris = ConcurrentHashMap<String, Uri>()
        viewModelScope.launch {
            session.sshBridge.downloadFolder(
                remoteFolderPath = entry.fullPath,
                targetLocationLabel = targetLabel,
                onPrepareSubdir = { _ -> },
                onOpenFileOutput = { relFilePath, fileName ->
                    val parentRel = relFilePath.substringBeforeLast('/', "")
                    val mediaRelPath = if (parentRel.isBlank()) {
                        "${Environment.DIRECTORY_DOWNLOADS}/Codespace/${entry.name}"
                    } else {
                        "${Environment.DIRECTORY_DOWNLOADS}/Codespace/${entry.name}/$parentRel"
                    }
                    val resolvedMime = guessMimeType(fileName).let { if (it == "*/*") "application/octet-stream" else it }
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                        put(MediaStore.Downloads.RELATIVE_PATH, mediaRelPath)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = appContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return@downloadFolder null
                    val stream = runCatching { appContext.contentResolver.openOutputStream(uri, "w") }.getOrNull()
                    if (stream == null) {
                        runCatching { appContext.contentResolver.delete(uri, null, null) }
                        return@downloadFolder null
                    }
                    pendingUris[relFilePath] = uri
                    stream
                },
                onFinalizeFile = { relFilePath, success ->
                    val uri = pendingUris.remove(relFilePath) ?: return@downloadFolder
                    if (success) {
                        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                        runCatching { appContext.contentResolver.update(uri, done, null, null) }
                    } else {
                        runCatching { appContext.contentResolver.delete(uri, null, null) }
                    }
                },
                onProgress = { prog ->
                    updateTransferFolderProgress(
                        id = transferId,
                        bytesTransferred = prog.bytesTransferred,
                        totalBytes = prog.totalBytes,
                        fileNameLabel = "${entry.name}/ (${prog.completedFiles}/${prog.totalFiles})",
                        detail = prog.currentFileName
                    )
                }
            ).onSuccess { result ->
                if (result.failedFiles.isEmpty()) {
                    completeTransfer(
                        transferId,
                        result.totalBytes,
                        "Downloaded ${result.transferredFiles} file(s) to $targetLabel"
                    )
                } else if (result.transferredFiles > 0) {
                    val summary = "Downloaded ${result.transferredFiles}/${result.totalFiles} files to $targetLabel (${result.failedFiles.size} failed)"
                    completeTransfer(transferId, result.totalBytes, summary)
                    appendDiag("[Download Folder] Failed items: ${result.failedFiles.joinToString("; ")}")
                } else {
                    failTransfer(transferId, "Folder download failed: ${result.failedFiles.first()}")
                }
            }.onFailure { err ->
                pendingUris.values.forEach { uri ->
                    runCatching { appContext.contentResolver.delete(uri, null, null) }
                }
                pendingUris.clear()
                failTransfer(transferId, err.message ?: "Folder download failed")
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
        val state = _uiState.value
        val files = entries.filter { !it.isDirectory }
        val dirs = entries.filter { it.isDirectory }
        if (state.hasAllFilesAccess && state.localDirectoryPath.isNotBlank() && !state.localPickedOnlyMode) {
            if (files.isNotEmpty()) downloadMultipleToFileDirectory(files, state.localDirectoryPath)
            dirs.forEach { downloadRemoteFolderToFileDirectory(it, state.localDirectoryPath) }
            return
        }
        val uriStr = state.localFolderUri
        if (uriStr.isBlank() || !state.localFolderWritable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (files.isNotEmpty()) downloadRemoteEntriesToDownloadsPublic(files)
                dirs.forEach { downloadRemoteFolderToDownloadsPublic(it) }
            } else {
                _uiState.update { it.copy(errorBanner = "Grant storage access or choose a writable Android folder first") }
            }
            return
        }
        val treeUri = Uri.parse(uriStr)
        if (files.isNotEmpty()) downloadMultipleToTreeUri(files, treeUri)
        dirs.forEach { downloadRemoteFolderToTreeUri(it, treeUri) }
    }

    private fun downloadMultipleToFileDirectory(entries: List<RemoteEntry>, dirPath: String) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val fileEntries = entries.filter { !it.isDirectory }
        if (fileEntries.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Select one or more files to download") }
            return
        }
        viewModelScope.launch {
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory || !dir.canWrite()) {
                _uiState.update { it.copy(errorBanner = "Local directory is not writable: $dirPath") }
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
                val destFile = File(dir, entry.name)
                session.sshBridge.downloadToUri(appContext, entry.fullPath, Uri.fromFile(destFile)) { transferred ->
                    updateTransferProgress(transferId, transferred)
                }.onSuccess { total ->
                    completeTransfer(transferId, total, "Saved ${entry.name} to ${dir.name}")
                }.onFailure { err ->
                    failTransfer(transferId, err.message ?: "Download failed")
                }
            }
            loadLocalFilePath(dirPath)
        }
    }

    fun downloadRemoteEntriesToDownloadsPublic(entries: List<RemoteEntry>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _uiState.update { it.copy(errorBanner = "Choose a destination folder on Android 8/9") }
            return
        }
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val fileEntries = entries.filter { !it.isDirectory }
        val dirEntries = entries.filter { it.isDirectory }
        if (fileEntries.isEmpty() && dirEntries.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Select one or more items to download") }
            return
        }
        if (fileEntries.isNotEmpty()) {
            viewModelScope.launch {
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
                    val destUri = withContext(Dispatchers.IO) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, entry.name)
                            put(MediaStore.Downloads.MIME_TYPE, guessMimeType(entry.name))
                            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Codespace")
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        appContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    }
                    if (destUri == null) {
                        failTransfer(transferId, "Cannot create ${entry.name} in Downloads/Codespace")
                        continue
                    }
                    session.sshBridge.downloadToUri(appContext, entry.fullPath, destUri) { transferred ->
                        updateTransferProgress(transferId, transferred)
                    }.onSuccess { total ->
                        withContext(Dispatchers.IO) {
                            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                            runCatching { appContext.contentResolver.update(destUri, done, null, null) }
                        }
                        completeTransfer(transferId, total, "Saved to Downloads/Codespace/${entry.name}")
                    }.onFailure { err ->
                        withContext(Dispatchers.IO) {
                            runCatching { appContext.contentResolver.delete(destUri, null, null) }
                        }
                        failTransfer(transferId, err.message ?: "Download failed")
                    }
                }
            }
        }
        dirEntries.forEach { downloadRemoteFolderToDownloadsPublic(it) }
    }

    fun downloadMultipleToTreeUri(entries: List<RemoteEntry>, treeUri: Uri) {
        val name = _uiState.value.activeSessionName ?: return
        val session = sessions[name] ?: return
        val fileEntries = entries.filter { !it.isDirectory }
        val dirEntries = entries.filter { it.isDirectory }
        if (fileEntries.isEmpty() && dirEntries.isEmpty()) {
            _uiState.update { it.copy(errorBanner = "Select one or more items to download") }
            return
        }
        if (fileEntries.isNotEmpty()) {
            viewModelScope.launch {
                val tree = withContext(Dispatchers.IO) { DocumentFile.fromTreeUri(appContext, treeUri) }
                if (tree == null || !tree.exists() || !tree.canWrite()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        _uiState.update { it.copy(statusBanner = "Folder was read-only; saving to Downloads/Codespace instead") }
                        downloadRemoteEntriesToDownloadsPublic(fileEntries)
                    } else {
                        _uiState.update { it.copy(errorBanner = "Selected Android folder is not writable") }
                    }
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
        dirEntries.forEach { downloadRemoteFolderToTreeUri(it, treeUri) }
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

    fun testCodespaceDiagnostics(codespace: CodespaceInfo) {
        val token = _uiState.value.auth.token
        if (token.isBlank()) {
            appendDiag("Diagnostics aborted: sign in to GitHub first.")
            return
        }
        if (!connectivityObserver.isOnlineNow()) {
            appendDiag("Diagnostics aborted: No internet connection.")
            _uiState.update { it.copy(isOnline = false, errorBanner = NO_INTERNET_MESSAGE) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningDiagnostics = true) }
            appendDiag("=== Diagnostics: ${codespace.repoShortName} (${codespace.name}) ===")
            try {
                val (proxyPort, proxyOk) = tunnelManager.checkProxyHealthy()
                appendDiag("Proxy Port: 127.0.0.1:$proxyPort (accepting=$proxyOk)")

                val (userRes, scopes) = GitHubCodespacesClient.inspectTokenAndUser(token)
                val userSummary = when (userRes) {
                    is ApiResult.Success -> userRes.data.login
                    is ApiResult.Error -> "error(${userRes.code}: ${userRes.message})"
                }
                appendDiag("Token Scopes: ${scopes.ifBlank { "(none / fine-grained)" }} | user=$userSummary")

                val keysHealthy = withContext(Dispatchers.IO) { bootstrapManager.ensureSshKeysHealthy() }
                val fingerprints = withContext(Dispatchers.IO) { bootstrapManager.computeKeyFingerprints() }
                val fpText = if (fingerprints.isEmpty()) "none" else fingerprints.joinToString(", ") { "${it.first}=${it.second}" }
                appendDiag("SSH Key Fingerprint: $fpText (healthy=$keysHealthy)")

                val ghVer = withContext(Dispatchers.IO) {
                    bootstrapManager.checkGhVersionQuick().getOrElse { "failed: ${it.message}" }
                }
                appendDiag("gh CLI: $ghVer")

                val listRes = tunnelManager.runGhCommand(
                    args = listOf("codespace", "list"),
                    token = token,
                    timeoutMs = 12_000L
                )
                val listDetail = if (listRes.success) {
                    val count = listRes.output.lineSequence().count { it.isNotBlank() }
                    "ok ($count line(s), proxy=${listRes.proxyPort})"
                } else {
                    "exit=${listRes.exitCode} (proxy=${listRes.proxyPort}): ${listRes.errorMessage ?: listRes.output}"
                }
                appendDiag("gh codespace list: $listDetail")

                val cfg = tunnelManager.resolveSshConfig(codespace.name, token, timeoutMs = 10_000L)
                appendDiag(
                    "gh --config: user=${cfg.user} host=${cfg.hostname ?: "-"} explicit=${cfg.isExplicitUser} id=${cfg.identityFile ?: "default"}" +
                        (cfg.errorMessage?.let { " | err=$it" } ?: "")
                )

                val probeRes = tunnelManager.runGhCommand(
                    args = listOf("codespace", "ssh", "-c", codespace.name, "--", "echo OK"),
                    token = token,
                    timeoutMs = 12_000L
                )
                appendDiag(
                    TerminalCommandHelper.formatGhSshProbeDiagnostic(
                        success = probeRes.success,
                        exitCode = probeRes.exitCode,
                        output = probeRes.output,
                        errorMessage = probeRes.errorMessage
                    )
                )
                val liveSession = sessions[codespace.name]
                if (liveSession?.sshBridge?.isConnected == true) {
                    val liveLines = mutableListOf<String>()
                    val liveExit = withTimeoutOrNull(5_000L) {
                        liveSession.sshBridge.executeCommand("echo OK") { line, _ ->
                            liveLines.add(line)
                        }.getOrNull()
                    }
                    val liveSummary = if (liveExit == 0) {
                        "exit=0: ${liveLines.joinToString(" ").ifBlank { "OK" }}"
                    } else {
                        "exit=${liveExit ?: "timeout"}"
                    }
                    appendDiag("JSch SSH session echo OK: $liveSummary")
                }
                _uiState.update { it.copy(statusBanner = "Diagnostics completed for ${codespace.repoShortName}") }
            } catch (e: Exception) {
                appendDiag("Diagnostics error: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                _uiState.update { it.copy(isRunningDiagnostics = false) }
            }
        }
    }

    fun copyToClipboard(label: String, content: String) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, content))
        _uiState.update { it.copy(statusBanner = "Copied $label") }
    }

    fun clearDiagnostics() {
        _uiState.update { it.copy(diagnostics = emptyList()) }
    }

    private fun maskSecrets(text: String): String {
        return GitHubCodespacesClient.redactSensitive(
            text,
            _uiState.value.auth.token,
            store.getOrCreatePersistKey()
        )
    }

    private fun appendDiag(line: String) {
        val masked = maskSecrets(line)
        _uiState.update { state ->
            val updated = (state.diagnostics + masked).takeLast(60)
            state.copy(diagnostics = updated)
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "file") {
            return File(uri.path ?: "").name.ifBlank { "upload.bin" }
        }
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
        if (uri.scheme == "file") {
            return File(uri.path ?: "").takeIf { it.exists() }?.length() ?: 0L
        }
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

    private fun updateTransferFolderProgress(
        id: String,
        bytesTransferred: Long,
        totalBytes: Long,
        fileNameLabel: String,
        detail: String
    ) {
        _uiState.update { state ->
            state.copy(
                transfers = state.transfers.map {
                    if (it.id == id) {
                        it.copy(
                            fileName = fileNameLabel,
                            bytesTransferred = bytesTransferred,
                            totalBytes = totalBytes,
                            detail = detail
                        )
                    } else {
                        it
                    }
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

    companion object {
        private const val NO_INTERNET_MESSAGE = "No internet connection"
    }
}
