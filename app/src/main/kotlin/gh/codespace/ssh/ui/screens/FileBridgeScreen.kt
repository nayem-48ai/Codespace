package gh.codespace.ssh.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gh.codespace.ssh.data.LocalDocumentItem
import gh.codespace.ssh.data.RemoteEntry
import gh.codespace.ssh.data.TransferDirection
import gh.codespace.ssh.data.TransferRecord
import gh.codespace.ssh.data.TransferStatus
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel

@Composable
fun FileBridgeScreen(
    uiState: CodespaceUiState,
    viewModel: CodespaceViewModel,
    onOpenCodespaces: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedPane by remember { mutableIntStateOf(0) } // 0 = Codespace SFTP, 1 = Android Files
    var pendingDownloadEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    val activeSession = uiState.activeSession
    val isSshConnected = activeSession?.isConnected == true

    val multiUploadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.uploadMultipleUris(uris)
    }

    val folderUploadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        treeUri?.let { viewModel.uploadFolderUri(it) }
    }

    val downloadCreator = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destUri: Uri? ->
        val entry = pendingDownloadEntry
        pendingDownloadEntry = null
        if (destUri != null && entry != null) {
            viewModel.downloadRemoteToUri(entry, destUri)
        }
    }

    val localFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        treeUri?.let { viewModel.setLocalFolderUri(it) }
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("New Remote Folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createRemoteFolder(newFolderName)
                    newFolderName = ""
                    showNewFolderDialog = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            }
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = maxWidth >= 840.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // Multi-Codespace Switcher when >= 1 session exists
            if (uiState.sessionTabs.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(uiState.sessionTabs, key = { it.codespaceName }) { tab ->
                            FilterChip(
                                selected = tab.codespaceName == uiState.activeSessionName,
                                onClick = { viewModel.switchActiveSession(tab.codespaceName) },
                                leadingIcon = {
                                    Surface(
                                        color = if (tab.isConnected) EmeraldMint else AmberGlow,
                                        shape = CircleShape,
                                        modifier = Modifier.size(8.dp)
                                    ) {}
                                },
                                label = {
                                    Text(
                                        text = tab.repoShortName,
                                        fontFamily = MonoFontFamily,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }
            }

            if (uiState.transfers.isNotEmpty()) {
                TransferQueueBanner(transfers = uiState.transfers.take(2))
            }

            if (!isWide) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    val labels = listOf("Codespace SFTP", "Android Storage")
                    labels.forEachIndexed { idx, label ->
                        SegmentedButton(
                            selected = selectedPane == idx,
                            onClick = { selectedPane = idx },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = labels.size),
                            modifier = Modifier.testTag("file_pane_tab_$idx")
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (isWide) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    RemoteSftpPane(
                        uiState = uiState,
                        isSshConnected = isSshConnected,
                        isConnecting = activeSession?.isConnecting == true,
                        viewModel = viewModel,
                        onOpenCodespaces = onOpenCodespaces,
                        onUploadFilesClick = { multiUploadPicker.launch(arrayOf("*/*")) },
                        onUploadFolderClick = { folderUploadPicker.launch(null) },
                        onNewFolderClick = { showNewFolderDialog = true },
                        onDownloadEntry = { entry ->
                            pendingDownloadEntry = entry
                            downloadCreator.launch(entry.name)
                        },
                        modifier = Modifier.weight(1f)
                    )
                    LocalAndroidPane(
                        uiState = uiState,
                        isSshConnected = isSshConnected,
                        viewModel = viewModel,
                        onPickFolder = { localFolderPicker.launch(null) },
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                when (selectedPane) {
                    0 -> RemoteSftpPane(
                        uiState = uiState,
                        isSshConnected = isSshConnected,
                        isConnecting = activeSession?.isConnecting == true,
                        viewModel = viewModel,
                        onOpenCodespaces = onOpenCodespaces,
                        onUploadFilesClick = { multiUploadPicker.launch(arrayOf("*/*")) },
                        onUploadFolderClick = { folderUploadPicker.launch(null) },
                        onNewFolderClick = { showNewFolderDialog = true },
                        onDownloadEntry = { entry ->
                            pendingDownloadEntry = entry
                            downloadCreator.launch(entry.name)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    else -> LocalAndroidPane(
                        uiState = uiState,
                        isSshConnected = isSshConnected,
                        viewModel = viewModel,
                        onPickFolder = { localFolderPicker.launch(null) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferQueueBanner(transfers: List<TransferRecord>) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            transfers.forEach { t ->
                val prefix = if (t.direction == TransferDirection.UPLOAD) "UP" else "DOWN"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$prefix • ${t.fileName}",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = when (t.status) {
                            TransferStatus.IN_PROGRESS -> formatBytes(t.bytesTransferred)
                            TransferStatus.COMPLETED -> "Done"
                            TransferStatus.FAILED -> "Failed"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when (t.status) {
                            TransferStatus.COMPLETED -> MaterialTheme.colorScheme.secondary
                            TransferStatus.FAILED -> MaterialTheme.colorScheme.error
                            TransferStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
                        }
                    )
                }
                if (t.status == TransferStatus.IN_PROGRESS) {
                    if (t.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { (t.bytesTransferred.toFloat() / t.totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteSftpPane(
    uiState: CodespaceUiState,
    isSshConnected: Boolean,
    isConnecting: Boolean,
    viewModel: CodespaceViewModel,
    onOpenCodespaces: () -> Unit,
    onUploadFilesClick: () -> Unit,
    onUploadFolderClick: () -> Unit,
    onNewFolderClick: () -> Unit,
    onDownloadEntry: (RemoteEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        IconButton(
                            onClick = { viewModel.navigateRemoteUp() },
                            enabled = isSshConnected && uiState.remotePath != "/",
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Parent folder")
                        }
                        Text(
                            text = uiState.remotePath,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { viewModel.loadRemoteDirectory() },
                        enabled = isSshConnected,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        if (uiState.isLoadingRemoteFiles) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh remote directory")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(
                        onClick = { viewModel.loadRemoteDirectory(uiState.remoteHomePath) },
                        enabled = isSshConnected,
                        label = { Text("~ (Home)") }
                    )
                    AssistChip(
                        onClick = { viewModel.loadRemoteDirectory(uiState.remoteWorkspacePath) },
                        enabled = isSshConnected,
                        label = { Text(uiState.remoteWorkspacePath, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onUploadFilesClick,
                        enabled = isSshConnected,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("sftp_upload_button")
                    ) {
                        Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Files")
                    }
                    FilledTonalButton(
                        onClick = onUploadFolderClick,
                        enabled = isSshConnected,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.DriveFolderUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Folder")
                    }
                    OutlinedButton(
                        onClick = onNewFolderClick,
                        enabled = isSshConnected,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.CreateNewFolder, contentDescription = "New remote folder", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (!isSshConnected) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isConnecting) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            Text(
                                text = uiState.activeSession?.statusDetail ?: "Opening SFTP tunnel...",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    } else {
                        Text("Connect a Codespace to Browse Files", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Select any Codespace to establish the encrypted SSH/SFTP tunnel automatically and transfer .apk, .apks, .zip, or project folders.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onOpenCodespaces, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Text("Select Codespace")
                        }
                    }
                }
            }
        } else if (uiState.remoteEntries.isEmpty() && !uiState.isLoadingRemoteFiles) {
            EmptyBridgeCard(
                title = "Empty Directory",
                body = "No files in ${uiState.remotePath}. Tap Files or Folder above to upload .apk, .apks, .zip, or projects."
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(uiState.remoteEntries, key = { it.fullPath }) { entry ->
                    Card(
                        onClick = {
                            if (entry.isDirectory) viewModel.loadRemoteDirectory(entry.fullPath)
                            else onDownloadEntry(entry)
                        },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                                contentDescription = if (entry.isDirectory) "Folder" else "File",
                                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = if (entry.isDirectory) entry.permissions else "${formatBytes(entry.sizeBytes)} • ${entry.permissions}",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!entry.isDirectory) {
                                IconButton(
                                    onClick = { onDownloadEntry(entry) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Filled.Download, contentDescription = "Download ${entry.name}")
                                }
                            }
                            IconButton(
                                onClick = { viewModel.deleteRemoteEntry(entry) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    Icons.Filled.DeleteOutline,
                                    contentDescription = "Delete ${entry.name}",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalAndroidPane(
    uiState: CodespaceUiState,
    isSshConnected: Boolean,
    viewModel: CodespaceViewModel,
    onPickFolder: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Android Folder: ${uiState.localFolderName}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPickFolder,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("pick_local_folder_button")
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Choose Folder")
                    }
                    IconButton(
                        onClick = { viewModel.refreshLocalFolder() },
                        enabled = uiState.localFolderUri.isNotBlank(),
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh local folder")
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (uiState.localItems.isEmpty()) {
            EmptyBridgeCard(
                title = "Select Downloads or Project Folder",
                body = "Grant Android folder access to Download or any local directory, then tap Push to send .apk, .apks, .zip, or project folders straight over SFTP."
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(uiState.localItems, key = { it.uri.toString() }) { item: LocalDocumentItem ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (item.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                                contentDescription = if (item.isDirectory) "Folder" else "File",
                                tint = if (item.isDirectory) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = if (item.isDirectory) "Directory" else formatBytes(item.sizeBytes),
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    if (item.isDirectory) viewModel.uploadFolderUri(item.uri)
                                    else viewModel.uploadUriToRemote(item.uri)
                                },
                                enabled = isSshConnected,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Push")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyBridgeCard(title: String, body: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.1f MB", mb)
    return String.format("%.2f GB", mb / 1024.0)
}
