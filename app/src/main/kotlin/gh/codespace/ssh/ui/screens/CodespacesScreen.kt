package gh.codespace.ssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel
import gh.codespace.ssh.viewmodel.SessionTabSummary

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

    if (showCreateDialog) {
        CreateCodespaceDialog(
            uiState = uiState,
            onDismiss = onDismissCreateDialog,
            onConnectExistingCodespace = { existing ->
                onDismissCreateDialog()
                viewModel.connectToCodespace(existing) {
                    onOpenTerminal()
                }
            },
            onCreateExisting = { repo, branch, autoInjectPersist, allowDuplicate ->
                onDismissCreateDialog()
                viewModel.createCodespace(
                    repoFullName = repo,
                    branch = branch,
                    autoInjectPersist = autoInjectPersist,
                    autoConnect = true,
                    allowDuplicate = allowDuplicate
                )
                onOpenTerminal()
            },
            onCreateNewRepo = { repoName, isPrivate, autoInjectPersist ->
                onDismissCreateDialog()
                viewModel.createRepoAndCodespace(
                    repoName = repoName,
                    isPrivate = isPrivate,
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
                onSavePersistKey = { newKey -> viewModel.savePersistKey(newKey) },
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
    onTestDiagnostics: () -> Unit,
    isPersistBusy: Boolean,
    modifier: Modifier = Modifier
) {
    var showOverflowMenu by remember { mutableStateOf(false) }

    val stateColor = when (cs.state) {
        CodespaceState.AVAILABLE -> EmeraldMint
        CodespaceState.STARTING, CodespaceState.REBUILDING -> AmberGlow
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
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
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
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (cs.repoPrivate) Icons.Filled.Lock else Icons.Filled.Public,
                        contentDescription = if (cs.repoPrivate) "Private repository" else "Public repository",
                        tint = if (cs.repoPrivate) EmeraldMint else AmberGlow,
                        modifier = Modifier.size(15.dp)
                    )
                    Surface(
                        color = stateColor.copy(alpha = 0.16f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = when {
                                sessionTab?.isPtyRunning == true -> "Live"
                                sessionTab?.isConnecting == true -> "Connecting"
                                else -> cs.state.label
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = stateColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier
                                .size(36.dp)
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
                text = "${cs.cpus} vCPU • ${cs.memoryGb} GB RAM • ${cs.storageGb} GB disk • ${cs.machineName}",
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
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "SFTP files", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Files", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }

                if (cs.repoFullName.contains("/")) {
                    OutlinedButton(
                        onClick = onInjectPersist,
                        enabled = !isPersistBusy,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1.25f)
                            .minimumInteractiveComponentSize()
                            .testTag("inject_persist_cs_${cs.name}")
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = "Sync persistence backup scripts", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Sync .persist", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }

                if (cs.state == CodespaceState.AVAILABLE || cs.state == CodespaceState.STARTING) {
                    OutlinedButton(
                        onClick = onStop,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(0.9f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop codespace", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Stop", maxLines = 1, softWrap = false)
                    }
                } else if (cs.state == CodespaceState.SHUTDOWN) {
                    OutlinedButton(
                        onClick = onStart,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(0.9f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Start codespace", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Start", maxLines = 1, softWrap = false)
                    }
                }
            }

            OutlinedButton(
                onClick = onTestDiagnostics,
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("test_diag_cs_${cs.name}")
            ) {
                Icon(Icons.Filled.NetworkCheck, contentDescription = "Test connection and run diagnostics", modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Test Connection / Diagnostics", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun CreateCodespaceDialog(
    uiState: CodespaceUiState,
    onDismiss: () -> Unit,
    onConnectExistingCodespace: (CodespaceInfo) -> Unit,
    onCreateExisting: (repoFullName: String, branch: String?, autoInjectPersist: Boolean, allowDuplicate: Boolean) -> Unit,
    onCreateNewRepo: (repoName: String, isPrivate: Boolean, autoInjectPersist: Boolean) -> Unit
) {
    var createNewRepoMode by remember { mutableStateOf(false) }
    var repoText by remember { mutableStateOf("") }
    var branchText by remember { mutableStateOf("") }
    var newRepoName by remember { mutableStateOf("") }
    var newRepoPrivate by remember { mutableStateOf(true) }
    var autoInjectPersist by remember { mutableStateOf(false) }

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
                                text = "Optional: sync .persist/ snapshots on shell exit & every 15 min without touching workspace files.",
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
                            onCreateNewRepo(newRepoName.trim(), newRepoPrivate, autoInjectPersist)
                        } else {
                            onCreateExisting(repoText.trim(), branchText.ifBlank { null }, autoInjectPersist, false)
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
    onSavePersistKey: (String) -> Unit,
    onRebootstrap: () -> Unit,
    onSignOut: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var showKey by remember { mutableStateOf(false) }
    var passkeyText by remember(initialPersistKey) { mutableStateOf(initialPersistKey) }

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
