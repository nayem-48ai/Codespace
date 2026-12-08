package gh.codespace.ssh.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.codespace.ssh.data.CodespaceInfo
import gh.codespace.ssh.data.CodespaceState
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.CodeSurface
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel
import gh.codespace.ssh.viewmodel.SessionTabSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodespacesScreen(
    uiState: CodespaceUiState,
    viewModel: CodespaceViewModel,
    onOpenTerminal: () -> Unit,
    onOpenFiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showAccountSheet by remember { mutableStateOf(false) }

    if (showCreateDialog) {
        CreateCodespaceDialog(
            uiState = uiState,
            onDismiss = { showCreateDialog = false },
            onCreate = { repo, branch ->
                showCreateDialog = false
                viewModel.createCodespace(repo, branch, autoConnect = true)
                onOpenTerminal()
            }
        )
    }

    if (showAccountSheet) {
        ModalBottomSheet(onDismissRequest = { showAccountSheet = false }) {
            AccountEnvironmentSheet(
                uiState = uiState,
                onRebootstrap = {
                    showAccountSheet = false
                    viewModel.runBootstrapAndRestore(forceReinstall = true)
                },
                onSignOut = {
                    showAccountSheet = false
                    viewModel.signOut()
                }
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Signed-in Header Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "@${uiState.auth.user?.login ?: "github"}",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "${uiState.codespaces.size} codespaces • ${uiState.sessionTabs.count { it.isConnected }} active tunnels",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(
                                onClick = { viewModel.refreshCodespaces() },
                                enabled = !uiState.isLoadingCodespaces,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("refresh_codespaces_button")
                            ) {
                                if (uiState.isLoadingCodespaces) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                } else {
                                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh codespaces")
                                }
                            }
                            IconButton(
                                onClick = {
                                    viewModel.loadRepositoriesForCreation()
                                    showCreateDialog = true
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("create_codespace_button")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = "Create new codespace")
                            }
                            IconButton(
                                onClick = { showAccountSheet = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("account_info_button")
                            ) {
                                Icon(Icons.Filled.Info, contentDescription = "Account and runtime status")
                            }
                        }
                    }
                }
            }

            // Active Multi-Codespace Sessions Strip
            if (uiState.sessionTabs.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Active Sessions",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        uiState.sessionTabs.forEach { tab ->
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
                                onDisconnect = { viewModel.disconnectSession(tab.codespaceName) }
                            )
                        }
                    }
                }
            }

            // Search Bar
            if (uiState.codespaces.size > 3) {
                item {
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

            // Codespaces List
            if (filteredCodespaces.isEmpty() && !uiState.isLoadingCodespaces) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text("No Codespaces Found", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Create a cloud environment for any of your GitHub repositories and connect straight to its interactive terminal.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    viewModel.loadRepositoriesForCreation()
                                    showCreateDialog = true
                                },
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
                        onOpenFiles = {
                            if (sessionTab?.isConnected == true) {
                                viewModel.switchActiveSession(cs.name)
                                onOpenFiles()
                            } else {
                                viewModel.connectToCodespace(cs) {
                                    onOpenFiles()
                                }
                            }
                        }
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
    onDisconnect: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            1.dp,
            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tab.repoShortName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${tab.remoteUsername}@${tab.codespaceName} • ${tab.statusDetail}",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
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
    onOpenFiles: () -> Unit
) {
    val stateColor = when (cs.state) {
        CodespaceState.AVAILABLE -> EmeraldMint
        CodespaceState.STARTING, CodespaceState.REBUILDING -> AmberGlow
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("codespace_card_${cs.name}")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Surface(
                    color = stateColor.copy(alpha = 0.16f),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = sessionTab?.takeIf { it.isPtyRunning }?.let { "Connected" } ?: cs.state.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = stateColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "${cs.cpus} vCPU • ${cs.memoryGb} GB RAM • ${cs.storageGb} GB disk • ${cs.machineName}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onConnect,
                    enabled = sessionTab?.isConnecting != true,
                    modifier = Modifier
                        .weight(1f)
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
                        Text(sessionTab.statusDetail, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Icon(Icons.Filled.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                sessionTab?.isConnected == true -> "Open Terminal"
                                cs.state == CodespaceState.SHUTDOWN -> "Wake & Connect"
                                else -> "Connect Terminal"
                            }
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onOpenFiles,
                    enabled = sessionTab?.isConnecting != true,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "SFTP files", modifier = Modifier.size(18.dp))
                }

                if (cs.state == CodespaceState.AVAILABLE) {
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop codespace", modifier = Modifier.size(18.dp))
                    }
                } else if (cs.state == CodespaceState.SHUTDOWN) {
                    OutlinedButton(
                        onClick = onStart,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Start codespace", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateCodespaceDialog(
    uiState: CodespaceUiState,
    onDismiss: () -> Unit,
    onCreate: (repoFullName: String, branch: String?) -> Unit
) {
    var repoText by remember { mutableStateOf("") }
    var branchText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New GitHub Codespace") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    LazyColumn(modifier = Modifier.height(180.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(uiState.repositories, key = { it.fullName }) { repo ->
                            FilterChip(
                                selected = repoText == repo.fullName,
                                onClick = {
                                    repoText = repo.fullName
                                    branchText = repo.defaultBranch
                                },
                                label = { Text(repo.fullName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(repoText, branchText.ifBlank { null }) },
                enabled = repoText.contains("/") && !uiState.isCreatingCodespace
            ) {
                Text("Create & Connect")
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
    onRebootstrap: () -> Unit,
    onSignOut: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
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

        if (uiState.diagnostics.isNotEmpty()) {
            Text("Recent Tunnel Logs", style = MaterialTheme.typography.labelLarge)
            Surface(
                color = CodeSurface,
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
