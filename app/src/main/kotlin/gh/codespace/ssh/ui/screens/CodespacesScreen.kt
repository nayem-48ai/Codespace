package gh.codespace.ssh.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.CodespaceMachine
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel
import gh.codespace.ssh.viewmodel.SessionTabSummary
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CodespacesScreen(
    uiState: CodespaceUiState,
    viewModel: CodespaceViewModel,
    showCreateDialog: Boolean,
    onDismissCreateDialog: () -> Unit,
    onOpenCreateDialog: () -> Unit,
    showAccountSheet: Boolean,
    onDismissAccountSheet: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenFiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var deleteConfirmTarget by remember { mutableStateOf<CodespaceInfo?>(null) }
    var diagnosticsTarget by remember { mutableStateOf<CodespaceInfo?>(null) }

    deleteConfirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteConfirmTarget = null },
            title = { Text("Delete Codespace?") },
            text = {
                Text(
                    "Permanently delete ${target.displayName} (${target.repoFullName.ifBlank { target.name }}) from GitHub? Any uncommitted container changes not synced to Git or .persist will be lost."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        deleteConfirmTarget = null
                        viewModel.deleteCodespace(target.name)
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTarget = null }) { Text("Cancel") }
            }
        )
    }

    uiState.changeMachineTarget?.let { target ->
        ChangeMachineTypeDialog(
            codespace = target,
            uiState = uiState,
            onRetryLoad = { viewModel.openChangeMachineDialog(target) },
            onDismiss = { viewModel.dismissChangeMachineDialog() },
            onConfirm = { machineName, restartAfterUpdate ->
                viewModel.changeCodespaceMachine(
                    codespace = target,
                    machineName = machineName,
                    restartIfActive = restartAfterUpdate
                )
            }
        )
    }

    if (showCreateDialog) {
        CreateCodespaceDialog(
            uiState = uiState,
            onDismiss = onDismissCreateDialog,
            onLoadRepoOptions = { repo, branch ->
                viewModel.loadRepoCreateOptions(repo, branch)
            },
            onConnectExistingCodespace = { existing ->
                onDismissCreateDialog()
                viewModel.connectToCodespace(existing) {
                    onOpenTerminal()
                }
            },
            onCreateExisting = { repo, branch, machine, devcontainerPath, location, autoInjectPersist, allowDuplicate ->
                onDismissCreateDialog()
                viewModel.createCodespace(
                    repoFullName = repo,
                    branch = branch,
                    machine = machine,
                    devcontainerPath = devcontainerPath,
                    location = location,
                    autoInjectPersist = autoInjectPersist,
                    autoConnect = true,
                    allowDuplicate = allowDuplicate
                )
                onOpenTerminal()
            },
            onCreateNewRepo = { repoName, isPrivate, machine, location, autoInjectPersist ->
                onDismissCreateDialog()
                viewModel.createRepoAndCodespace(
                    repoName = repoName,
                    isPrivate = isPrivate,
                    machine = machine,
                    location = location,
                    autoInjectPersist = autoInjectPersist,
                    autoConnect = true
                )
                onOpenTerminal()
            }
        )
    }

    if (showAccountSheet) {
        ModalBottomSheet(
            onDismissRequest = onDismissAccountSheet,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            AccountEnvironmentSheet(
                uiState = uiState,
                initialPersistKey = remember(showAccountSheet) { viewModel.getPersistKey() },
                initialSshPassphrase = remember(showAccountSheet) { viewModel.getSshKeyPassphrase() },
                appPublicKeysText = remember(showAccountSheet) { viewModel.getAppPublicKeysForDisplay() },
                onSavePersistKey = { newKey -> viewModel.savePersistKey(newKey) },
                onSaveSshPassphrase = { pass -> viewModel.saveSshKeyPassphrase(pass) },
                onImportCustomKey = { priv, pub, pass -> viewModel.importCustomSshKey(priv, pub, pass) },
                onCopyPublicKeys = { keysText -> viewModel.copyToClipboard("SSH Public Keys", keysText) },
                onRebootstrap = {
                    onDismissAccountSheet()
                    viewModel.runBootstrapAndRestore(forceReinstall = true)
                },
                onSignOut = {
                    onDismissAccountSheet()
                    viewModel.signOut()
                }
            )
        }
    }

    diagnosticsTarget?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { diagnosticsTarget = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            DiagnosticsSheet(
                codespace = target,
                uiState = uiState,
                onRerun = { viewModel.testCodespaceDiagnostics(target) },
                onCopyLogs = {
                    viewModel.copyToClipboard(
                        "Diagnostics",
                        uiState.diagnostics.joinToString("\n")
                    )
                },
                onClearLogs = { viewModel.clearDiagnostics() },
                onClose = { diagnosticsTarget = null }
            )
        }
    }

    val filteredCodespaces = remember(uiState.codespaces, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) uiState.codespaces
        else uiState.codespaces.filter {
            it.repoFullName.lowercase().contains(q) ||
                it.displayName.lowercase().contains(q) ||
                it.name.lowercase().contains(q) ||
                it.branch.lowercase().contains(q)
        }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!uiState.isOnline) {
                item(key = "offline_banner") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("codespaces_offline_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.WifiOff,
                                contentDescription = "No internet connection",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "No internet connection",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = "Reconnect Wi-Fi or mobile data to refresh or connect.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.refreshCodespaces() },
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Retry", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            if (uiState.sessionTabs.isNotEmpty()) {
                item(key = "active_sessions_header") {
                    Text(
                        text = "ACTIVE TUNNELS (${uiState.sessionTabs.size})",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                }
                items(uiState.sessionTabs, key = { "session_${it.codespaceName}" }) { tab ->
                    ActiveSessionCard(
                        tab = tab,
                        isSelected = tab.codespaceName == uiState.activeSessionName,
                        onOpenTerminal = {
                            viewModel.switchActiveSession(tab.codespaceName)
                            onOpenTerminal()
                        },
                        onOpenFiles = {
                            viewModel.switchActiveSession(tab.codespaceName)
                            onOpenFiles()
                        },
                        onDisconnect = { viewModel.disconnectSession(tab.codespaceName) },
                        modifier = Modifier.animateItem()
                    )
                }
            }

            if (uiState.codespaces.size > 3) {
                item(key = "search_bar") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Filter by repository, name, or branch...") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (filteredCodespaces.isEmpty() && !uiState.isLoadingCodespaces) {
                item(key = "empty_codespaces") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text("No Codespaces Found", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Create a cloud environment for any GitHub repository and launch directly into its full interactive terminal.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = onOpenCreateDialog,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Create Codespace")
                            }
                        }
                    }
                }
            } else {
                items(filteredCodespaces, key = { it.name }) { cs ->
                    val sessionTab = uiState.sessionTabs.firstOrNull { it.codespaceName == cs.name }
                    CodespaceCard(
                        cs = cs,
                        sessionTab = sessionTab,
                        onConnect = {
                            viewModel.connectToCodespace(cs) {
                                onOpenTerminal()
                            }
                        },
                        onStart = { viewModel.startCodespaceOnly(cs.name) },
                        onStop = { viewModel.stopCodespace(cs.name) },
                        onRestart = { viewModel.restartCodespaceAndConnect(cs.name) },
                        onDelete = { deleteConfirmTarget = cs },
                        onOpenFiles = {
                            if (sessionTab?.isConnected == true) {
                                viewModel.switchActiveSession(cs.name)
                                onOpenFiles()
                            } else {
                                viewModel.connectToCodespace(cs) {
                                    onOpenFiles()
                                }
                            }
                        },
                        onInjectPersist = {
                            viewModel.injectPersistenceForRepo(cs.repoFullName, cs.branch)
                        },
                        onChangeMachine = {
                            viewModel.openChangeMachineDialog(cs)
                        },
                        onTestDiagnostics = {
                            diagnosticsTarget = cs
                            viewModel.testCodespaceDiagnostics(cs)
                        },
                        isPersistBusy = uiState.isPersistSyncing,
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveSessionCard(
    tab: SessionTabSummary,
    isSelected: Boolean,
    onOpenTerminal: () -> Unit,
    onOpenFiles: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasError = !tab.isConnecting && !tab.isConnected && !tab.isPtyRunning
    Card(
        onClick = onOpenTerminal,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            1.dp,
            when {
                hasError -> MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                isSelected -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("active_tunnel_card_${tab.codespaceName}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (tab.isConnecting) {
                    CircularProgressIndicator(
                        strokeWidth = 1.5.dp,
                        color = AmberGlow,
                        modifier = Modifier.size(10.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(
                                color = when {
                                    tab.isPtyRunning || tab.isConnected -> EmeraldMint
                                    else -> MaterialTheme.colorScheme.error
                                },
                                shape = CircleShape
                            )
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tab.repoShortName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${tab.remoteUsername}@${tab.codespaceName} • ${tab.lastError ?: tab.statusDetail}",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenTerminal, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.Filled.Terminal, contentDescription = "Open terminal for ${tab.repoShortName}")
                }
                IconButton(onClick = onOpenFiles, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "Open SFTP files for ${tab.repoShortName}")
                }
                IconButton(onClick = onDisconnect, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.Filled.Close, contentDescription = "Disconnect ${tab.repoShortName}")
                }
            }
        }
    }
}

@Composable
private fun CodespaceCard(
    cs: CodespaceInfo,
    sessionTab: SessionTabSummary?,
    onConnect: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onDelete: () -> Unit,
    onOpenFiles: () -> Unit,
    onInjectPersist: () -> Unit,
    onChangeMachine: () -> Unit,
    onTestDiagnostics: () -> Unit,
    isPersistBusy: Boolean,
    modifier: Modifier = Modifier
) {
    var showOverflowMenu by remember { mutableStateOf(false) }

    val stateColor = when {
        sessionTab?.isPtyRunning == true -> EmeraldMint
        sessionTab?.isConnecting == true -> AmberGlow
        cs.state == CodespaceState.AVAILABLE -> EmeraldMint
        cs.state == CodespaceState.STARTING || cs.state == CodespaceState.REBUILDING || cs.state == CodespaceState.STOPPING -> AmberGlow
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
            .fillMaxWidth()
            .testTag("codespace_card_${cs.name}")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp)
                ) {
                    Text(
                        text = cs.repoFullName.ifBlank { cs.displayName },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${cs.displayName} (${cs.branch})",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (cs.repoPrivate) Icons.Filled.Lock else Icons.Filled.Public,
                        contentDescription = if (cs.repoPrivate) "Private repository" else "Public repository",
                        tint = if (cs.repoPrivate) EmeraldMint else AmberGlow,
                        modifier = Modifier.size(15.dp)
                    )
                    Surface(
                        color = stateColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, stateColor.copy(alpha = 0.35f)),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(stateColor, CircleShape)
                            )
                            Text(
                                text = when {
                                    sessionTab?.isPtyRunning == true -> "Live"
                                    sessionTab?.isConnecting == true -> "Connecting"
                                    else -> cs.state.label
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = stateColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("codespace_menu_${cs.name}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = "Container actions for ${cs.displayName}",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            if (cs.state == CodespaceState.SHUTDOWN) {
                                DropdownMenuItem(
                                    text = { Text("Start Codespace") },
                                    leadingIcon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onStart()
                                    }
                                )
                            } else if (cs.state == CodespaceState.AVAILABLE || cs.state == CodespaceState.STARTING) {
                                DropdownMenuItem(
                                    text = { Text("Stop Codespace") },
                                    leadingIcon = { Icon(Icons.Filled.Stop, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onStop()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Change Machine Type") },
                                leadingIcon = { Icon(Icons.Filled.Memory, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    onChangeMachine()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Restart Container") },
                                leadingIcon = { Icon(Icons.Filled.RestartAlt, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    onRestart()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Test Connection / Diagnostics") },
                                leadingIcon = { Icon(Icons.Filled.NetworkCheck, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    onTestDiagnostics()
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Delete Codespace",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }
            }

            Text(
                text = "${cs.cpus} vCPU • ${cs.memoryGb} GB RAM • ${cs.storageGb} GB disk • ${cs.machineName} • ${cs.idleTimeoutMinutes}m idle",
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onConnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("connect_cs_${cs.name}")
            ) {
                if (sessionTab?.isConnecting == true) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${sessionTab.statusDetail} (Tap to view)",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Icon(Icons.Filled.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            sessionTab?.isConnected == true -> "Open Terminal"
                            cs.state == CodespaceState.SHUTDOWN -> "Wake & Connect"
                            cs.state == CodespaceState.STARTING -> "Connect (${cs.rawState})"
                            else -> "Open Terminal"
                        },
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenFiles,
                    enabled = sessionTab?.isConnecting != true,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "SFTP files", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Files", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }

                if (cs.repoFullName.contains("/")) {
                    OutlinedButton(
                        onClick = onInjectPersist,
                        enabled = !isPersistBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(1.25f)
                            .minimumInteractiveComponentSize()
                            .testTag("inject_persist_cs_${cs.name}")
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = "Sync persistence backup scripts", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sync .persist", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }

                if (cs.state == CodespaceState.AVAILABLE || cs.state == CodespaceState.STARTING) {
                    OutlinedButton(
                        onClick = onStop,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(0.9f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop codespace", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop", maxLines = 1, softWrap = false)
                    }
                } else if (cs.state == CodespaceState.SHUTDOWN) {
                    OutlinedButton(
                        onClick = onStart,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(0.9f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Start codespace", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChangeMachineTypeDialog(
    codespace: CodespaceInfo,
    uiState: CodespaceUiState,
    onRetryLoad: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (machineName: String, restartIfActive: Boolean) -> Unit
) {
    var selectedMachineName by remember(codespace.name, uiState.changeMachineOptions) {
        val initial = uiState.changeMachineOptions.firstOrNull {
            it.name == codespace.machineCode || it.displayName == codespace.machineName
        }?.name ?: uiState.changeMachineOptions.firstOrNull()?.name ?: codespace.machineCode
        mutableStateOf(initial)
    }
    var restartImmediately by remember(codespace.name) {
        mutableStateOf(codespace.state == CodespaceState.AVAILABLE || codespace.state == CodespaceState.STARTING)
    }
    val selectedObj = uiState.changeMachineOptions.firstOrNull { it.name == selectedMachineName }
    val isSameAsCurrent = selectedMachineName.isBlank() ||
        (selectedMachineName == codespace.machineCode && codespace.machineCode.isNotBlank()) ||
        (selectedObj != null && selectedObj.displayName == codespace.machineName && codespace.machineCode.isBlank())

    AlertDialog(
        onDismissRequest = { if (!uiState.isUpdatingMachine) onDismiss() },
        title = { Text("Change Machine Type") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${codespace.repoFullName.ifBlank { codespace.displayName }} • Current: ${codespace.machineName} (${codespace.cpus} vCPU, ${codespace.memoryGb} GB RAM)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                when {
                    uiState.isLoadingChangeMachines -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            Text("Loading available machine tiers...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    uiState.changeMachineError != null -> {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = uiState.changeMachineError,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                OutlinedButton(onClick = onRetryLoad) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                    uiState.changeMachineOptions.isEmpty() -> {
                        Text(
                            text = "No alternative machine specifications returned by GitHub for this Codespace.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    else -> {
                        uiState.changeMachineOptions.forEach { machine ->
                            val isSelected = selectedMachineName == machine.name
                            val isCurrent = (machine.name == codespace.machineCode && codespace.machineCode.isNotBlank()) ||
                                (machine.displayName == codespace.machineName)
                            Surface(
                                onClick = { selectedMachineName = machine.name },
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("machine_option_${machine.name}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = { selectedMachineName = machine.name }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = machine.displayName,
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (isCurrent) {
                                                Surface(
                                                    color = EmeraldMint.copy(alpha = 0.16f),
                                                    shape = RoundedCornerShape(999.dp),
                                                    border = BorderStroke(1.dp, EmeraldMint.copy(alpha = 0.45f))
                                                ) {
                                                    Text(
                                                        text = "Current",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = EmeraldMint,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = "${machine.cpus} vCPU • ${machine.memoryGb} GB RAM • ${machine.storageGb} GB disk • ${machine.operatingSystem}",
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (codespace.state == CodespaceState.AVAILABLE || codespace.state == CodespaceState.STARTING) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Restart to Apply", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Hardware updates take effect after stopping and restarting the container.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = restartImmediately,
                            onCheckedChange = { restartImmediately = it }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedMachineName, restartImmediately) },
                enabled = !uiState.isLoadingChangeMachines && !uiState.isUpdatingMachine && !isSameAsCurrent,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                if (uiState.isUpdatingMachine) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (restartImmediately && (codespace.state == CodespaceState.AVAILABLE || codespace.state == CodespaceState.STARTING)) "Apply & Restart" else "Apply Machine")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !uiState.isUpdatingMachine) { Text("Cancel") }
        }
    )
}

@Composable
private fun CreateCodespaceDialog(
    uiState: CodespaceUiState,
    onDismiss: () -> Unit,
    onLoadRepoOptions: (repoFullName: String, branch: String?) -> Unit,
    onConnectExistingCodespace: (CodespaceInfo) -> Unit,
    onCreateExisting: (repoFullName: String, branch: String?, machine: String?, devcontainerPath: String?, location: String?, autoInjectPersist: Boolean, allowDuplicate: Boolean) -> Unit,
    onCreateNewRepo: (repoName: String, isPrivate: Boolean, machine: String?, location: String?, autoInjectPersist: Boolean) -> Unit
) {
    var createNewRepoMode by remember { mutableStateOf(false) }
    var repoText by remember { mutableStateOf("") }
    var branchText by remember { mutableStateOf("") }
    var newRepoName by remember { mutableStateOf("") }
    var newRepoPrivate by remember { mutableStateOf(true) }
    var autoInjectPersist by remember { mutableStateOf(true) }
    var selectedMachineName by remember { mutableStateOf<String?>(null) }
    var selectedDevcontainerPath by remember { mutableStateOf<String?>(null) }
    var selectedLocation by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(createNewRepoMode, repoText, branchText) {
        if (!createNewRepoMode && repoText.trim().contains("/")) {
            delay(250L)
            selectedMachineName = null
            selectedDevcontainerPath = null
            onLoadRepoOptions(repoText.trim(), branchText.trim().takeIf { it.isNotBlank() })
        }
    }

    val selectedRepoInfo = remember(uiState.repositories, repoText) {
        uiState.repositories.firstOrNull { it.fullName.equals(repoText.trim(), ignoreCase = true) }
    }
    val existingCodespace = remember(uiState.codespaces, createNewRepoMode, repoText, branchText) {
        if (createNewRepoMode || !repoText.contains("/")) {
            null
        } else {
            val cleanRepo = repoText.trim()
            val cleanBranch = branchText.trim()
            uiState.codespaces.firstOrNull { cs ->
                cs.repoFullName.equals(cleanRepo, ignoreCase = true) &&
                    (cleanBranch.isEmpty() || cs.branch.equals(cleanBranch, ignoreCase = true))
            }
        }
    }
    val showPublicRepoWarning = autoInjectPersist && (
        (createNewRepoMode && !newRepoPrivate) || (!createNewRepoMode && selectedRepoInfo?.isPrivate == false)
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New GitHub Codespace") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !createNewRepoMode,
                        onClick = { createNewRepoMode = false },
                        label = { Text("Existing Repo") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = createNewRepoMode,
                        onClick = { createNewRepoMode = true },
                        label = { Text("New Repo") },
                        modifier = Modifier.weight(1f)
                    )
                }

                if (createNewRepoMode) {
                    OutlinedTextField(
                        value = newRepoName,
                        onValueChange = { newRepoName = it },
                        label = { Text("New Repository Name") },
                        placeholder = { Text("my-codespace-workspace") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (newRepoPrivate) "Private Repository (Recommended)" else "Public Repository",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = if (newRepoPrivate) "Keeps workspace history private." else "Anyone on GitHub can view repo files.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = newRepoPrivate,
                            onCheckedChange = { newRepoPrivate = it }
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = repoText,
                        onValueChange = { repoText = it },
                        label = { Text("Repository (owner/repo)") },
                        placeholder = { Text("owner/repository") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = branchText,
                        onValueChange = { branchText = it },
                        label = { Text("Branch (optional)") },
                        placeholder = { Text("default branch") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (uiState.isLoadingRepos) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Text("Loading repositories...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (uiState.repositories.isNotEmpty()) {
                        Text("Your Repositories", style = MaterialTheme.typography.labelLarge)
                        LazyColumn(
                            modifier = Modifier.height(140.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(uiState.repositories, key = { it.fullName }) { repo ->
                                FilterChip(
                                    selected = repoText == repo.fullName,
                                    onClick = {
                                        repoText = repo.fullName
                                        branchText = repo.defaultBranch
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (repo.isPrivate) Icons.Filled.Lock else Icons.Filled.Public,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    },
                                    label = { Text(repo.fullName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                // Machine Type, Devcontainer & Region Configuration
                Text("Machine Type", style = MaterialTheme.typography.labelLarge)
                if (!createNewRepoMode) {
                    when {
                        uiState.isLoadingMachines -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                Text("Loading machine tiers...", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        uiState.availableMachines.isNotEmpty() -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                uiState.availableMachines.forEach { machine ->
                                    val isSelected = selectedMachineName == machine.name
                                    Surface(
                                        onClick = {
                                            selectedMachineName = if (isSelected) null else machine.name
                                        },
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("create_machine_${machine.name}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            RadioButton(
                                                selected = isSelected,
                                                onClick = { selectedMachineName = if (isSelected) null else machine.name }
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = machine.displayName,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${machine.cpus} vCPU • ${machine.memoryGb} GB RAM • ${machine.storageGb} GB${if (machine.prebuildAvailability.isNotBlank() && machine.prebuildAvailability != "none") " • prebuild:${machine.prebuildAvailability}" else ""}",
                                                    fontFamily = MonoFontFamily,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        repoText.contains("/") && uiState.machinesError != null -> {
                            Text(
                                text = "Using GitHub default machine (${uiState.machinesError})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        else -> {
                            Text(
                                text = "Select or enter owner/repo to choose CPU/RAM machine specs (or leave Auto).",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (uiState.availableDevcontainers.isNotEmpty()) {
                        Text("Devcontainer Config", style = MaterialTheme.typography.labelLarge)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = selectedDevcontainerPath == null,
                                onClick = { selectedDevcontainerPath = null },
                                label = { Text("Auto") }
                            )
                            uiState.availableDevcontainers.forEach { dc ->
                                FilterChip(
                                    selected = selectedDevcontainerPath == dc.path,
                                    onClick = { selectedDevcontainerPath = dc.path },
                                    label = { Text(dc.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                        }
                    }
                } else {
                    val quickTiers = remember {
                        listOf(
                            null to "Auto",
                            "basicLinux32gb" to "2-core 8GB",
                            "standardLinux32gb" to "4-core 16GB",
                            "premiumLinux" to "8-core 32GB"
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        quickTiers.forEach { (code, label) ->
                            FilterChip(
                                selected = selectedMachineName == code,
                                onClick = { selectedMachineName = code },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Text("Region (optional)", style = MaterialTheme.typography.labelLarge)
                val regions = remember {
                    listOf(
                        null to "Auto",
                        "UsEast" to "US East",
                        "UsWest" to "US West",
                        "EuropeWest" to "EU West",
                        "SouthEastAsia" to "SE Asia"
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    regions.forEach { (locCode, locLabel) ->
                        FilterChip(
                            selected = selectedLocation == locCode,
                            onClick = { selectedLocation = locCode },
                            label = { Text(locLabel) }
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Enable .persist Cloud Backup",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = "Auto-sync .persist/ snapshots on boot, exit & every 5 min with encrypted secrets and Dockerfile tools.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoInjectPersist,
                            onCheckedChange = { autoInjectPersist = it },
                            modifier = Modifier.testTag("create_auto_inject_switch")
                        )
                    }
                }

                Text(
                    text = "Idle auto-stop preset: 15 min (protects monthly GitHub quota).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (existingCodespace != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Existing Codespace Found",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${existingCodespace.displayName} (${existingCodespace.branch}) • ${existingCodespace.state.label}. Open it directly to avoid duplicates.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                if (showPublicRepoWarning) {
                    Surface(
                        color = AmberGlow.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, AmberGlow.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = AmberGlow,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Public repo warning: Auth tokens & SSH keys are AES-256 encrypted using CODESPACE_PERSIST_KEY (or skipped automatically if no key is configured). Prefer Private repos when possible.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val canConfirm = if (createNewRepoMode) {
                newRepoName.trim().isNotEmpty() && !newRepoName.contains("/") && !newRepoName.contains(" ")
            } else {
                repoText.contains("/")
            }
            if (existingCodespace != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            onCreateExisting(
                                repoText.trim(),
                                branchText.ifBlank { null },
                                selectedMachineName,
                                selectedDevcontainerPath,
                                selectedLocation,
                                autoInjectPersist,
                                true
                            )
                        },
                        enabled = !uiState.isCreatingCodespace
                    ) {
                        Text("Create Another", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = { onConnectExistingCodespace(existingCodespace) }
                    ) {
                        Text("Open Existing", maxLines = 1, softWrap = false)
                    }
                }
            } else {
                Button(
                    onClick = {
                        if (createNewRepoMode) {
                            onCreateNewRepo(
                                newRepoName.trim(),
                                newRepoPrivate,
                                selectedMachineName,
                                selectedLocation,
                                autoInjectPersist
                            )
                        } else {
                            onCreateExisting(
                                repoText.trim(),
                                branchText.ifBlank { null },
                                selectedMachineName,
                                selectedDevcontainerPath,
                                selectedLocation,
                                autoInjectPersist,
                                false
                            )
                        }
                    },
                    enabled = canConfirm && !uiState.isCreatingCodespace
                ) {
                    Text("Create & Connect")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun AccountEnvironmentSheet(
    uiState: CodespaceUiState,
    initialPersistKey: String,
    initialSshPassphrase: String,
    appPublicKeysText: String,
    onSavePersistKey: (String) -> Unit,
    onSaveSshPassphrase: (String) -> Unit,
    onImportCustomKey: (privateKeyPem: String, publicKeyLine: String, passphrase: String) -> Unit,
    onCopyPublicKeys: (String) -> Unit,
    onRebootstrap: () -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var showKey by remember { mutableStateOf(false) }
    var passkeyText by remember(initialPersistKey) { mutableStateOf(initialPersistKey) }
    var sshPassphraseText by remember(initialSshPassphrase) { mutableStateOf(initialSshPassphrase) }
    var showSshPassphrase by remember { mutableStateOf(false) }
    var showImportKeyForm by remember { mutableStateOf(false) }
    var customPrivKeyText by remember { mutableStateOf("") }
    var customPubKeyText by remember { mutableStateOf("") }
    var showAboutDeveloperDialog by remember { mutableStateOf(false) }

    val telegramHandle = "@Tnayem48"
    val telegramUrl = "https://t.me/Tnayem48"

    fun openTelegramProfile() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(telegramUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            clipboardManager.setText(AnnotatedString(telegramUrl))
            Toast.makeText(
                context,
                "Telegram link copied ($telegramHandle)",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    if (showAboutDeveloperDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDeveloperDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text("About Developer")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Codespace SSH for Android — portable GitHub Codespaces terminal, SFTP file bridge, and automated .persist backup workspace.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        onClick = { openTelegramProfile() },
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("developer_telegram_link")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Telegram: $telegramHandle",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = telegramUrl,
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(telegramUrl))
                                    Toast.makeText(
                                        context,
                                        "Copied $telegramHandle ($telegramUrl)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ContentCopy,
                                    contentDescription = "Copy Telegram link",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open Telegram",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { openTelegramProfile() },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open Telegram")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAboutDeveloperDialog = false },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text("Close")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Account & Runtime", style = MaterialTheme.typography.titleLarge)

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "GitHub: @${uiState.auth.user?.login ?: "unknown"}",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = EmeraldMint, modifier = Modifier.size(18.dp))
                    Text(
                        text = uiState.bootstrap.ghVersion.ifBlank { "gh CLI & Ed25519 SSH Active" },
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // CODESPACE_PERSIST_KEY management for cross-device encrypted secret recovery
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text("Backup Passkey (CODESPACE_PERSIST_KEY)", style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    text = "Used automatically on connect to encrypt/decrypt auth.json, .ssh & CLI credentials in .persist/secrets.enc. Copy this key to restore secrets on another phone.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = if (showKey) passkeyText else "•".repeat(passkeyText.length.coerceAtMost(28)),
                    onValueChange = { if (showKey) passkeyText = it },
                    readOnly = !showKey,
                    singleLine = true,
                    label = { Text("AES-256 Passkey") },
                    trailingIcon = {
                        Row {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = if (showKey) "Hide passkey" else "Show passkey"
                                )
                            }
                            IconButton(onClick = { clipboardManager.setText(AnnotatedString(passkeyText)) }) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy passkey")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (showKey && passkeyText.trim() != initialPersistKey) {
                    Button(
                        onClick = { onSavePersistKey(passkeyText) },
                        enabled = passkeyText.trim().length >= 8,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save Passkey")
                    }
                }
            }
        }

        // SSH Identity, Passphrase & Custom Key Import
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.VpnKey, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text("SSH Identity & Key Passphrase", style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    text = if (uiState.auth.sshKeyUploaded) {
                        "Public keys synced to GitHub. Optionally copy keys for manual GitHub setup, set a passphrase for encrypted keys, or import your Termux/local id_ed25519."
                    } else {
                        "Copy the app's public key into github.com/settings/keys if your token lacks write:public_key scope, or import your own private key below."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (appPublicKeysText.isNotBlank()) {
                                clipboardManager.setText(AnnotatedString(appPublicKeysText))
                                onCopyPublicKeys(appPublicKeysText)
                            }
                        },
                        enabled = appPublicKeysText.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Copy Pub Keys", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { showImportKeyForm = !showImportKeyForm },
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (showImportKeyForm) "Hide Import" else "Import Key", maxLines = 1, softWrap = false)
                    }
                }

                OutlinedTextField(
                    value = sshPassphraseText,
                    onValueChange = { sshPassphraseText = it },
                    singleLine = true,
                    label = { Text("SSH Key Passphrase (optional)") },
                    placeholder = { Text("Leave blank for unencrypted keys") },
                    visualTransformation = if (showSshPassphrase) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showSshPassphrase = !showSshPassphrase }) {
                            Icon(
                                imageVector = if (showSshPassphrase) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showSshPassphrase) "Hide passphrase" else "Show passphrase"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (sshPassphraseText != initialSshPassphrase) {
                    Button(
                        onClick = { onSaveSshPassphrase(sshPassphraseText) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (sshPassphraseText.isEmpty()) "Clear SSH Passphrase" else "Save SSH Passphrase")
                    }
                }

                if (showImportKeyForm) {
                    OutlinedTextField(
                        value = customPrivKeyText,
                        onValueChange = { customPrivKeyText = it },
                        label = { Text("OpenSSH Private Key (-----BEGIN ... PRIVATE KEY-----)") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customPubKeyText,
                        onValueChange = { customPubKeyText = it },
                        label = { Text("Public Key (.pub, optional)") },
                        placeholder = { Text("ssh-ed25519 AAAAC3...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onImportCustomKey(customPrivKeyText, customPubKeyText, sshPassphraseText)
                            customPrivKeyText = ""
                            customPubKeyText = ""
                            showImportKeyForm = false
                        },
                        enabled = customPrivKeyText.contains("PRIVATE KEY"),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                    ) {
                        Text("Import Private Key & Sync to GitHub")
                    }
                }
            }
        }

        if (uiState.isPersistSyncing || uiState.persistStatusMessage.isNotBlank()) {
            if (uiState.isPersistSyncing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (uiState.persistStatusMessage.isNotBlank()) {
                Text(
                    text = uiState.persistStatusMessage,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        if (uiState.diagnostics.isNotEmpty()) {
            Text("Recent Tunnel Logs", style = MaterialTheme.typography.labelLarge)
            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = uiState.diagnostics.takeLast(8).joinToString("\n"),
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        Surface(
            onClick = { showAboutDeveloperDialog = true },
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("about_developer_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text("About Developer", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Telegram $telegramHandle • Tap for info & contact",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open developer info",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onRebootstrap,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Update gh")
            }
            Button(
                onClick = onSignOut,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("sign_out_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Sign Out")
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun DiagnosticsSheet(
    codespace: CodespaceInfo,
    uiState: CodespaceUiState,
    onRerun: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Connection Diagnostics", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${codespace.repoShortName} (${codespace.name})",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Filled.Close, contentDescription = "Close diagnostics")
            }
        }

        if (uiState.isRunningDiagnostics) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Surface(
            color = MaterialTheme.colorScheme.background,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
        ) {
            val scrollState = rememberScrollState()
            Text(
                text = if (uiState.diagnostics.isEmpty()) {
                    "No diagnostic output yet."
                } else {
                    uiState.diagnostics.joinToString("\n")
                },
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(10.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onRerun,
                enabled = !uiState.isRunningDiagnostics,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Re-run", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = onCopyLogs,
                enabled = uiState.diagnostics.isNotEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy", maxLines = 1, softWrap = false)
            }
            TextButton(
                onClick = onClearLogs,
                enabled = uiState.diagnostics.isNotEmpty() && !uiState.isRunningDiagnostics,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Clear")
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}
