package gh.codespace.ssh.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gh.codespace.ssh.data.LocalDocumentItem
import gh.codespace.ssh.data.RemoteEntry
import gh.codespace.ssh.data.RemoteFileTypeClassifier
import gh.codespace.ssh.data.TransferDirection
import gh.codespace.ssh.data.TransferRecord
import gh.codespace.ssh.data.TransferStatus
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileBridgeScreen(
    uiState: CodespaceUiState,
    viewModel: CodespaceViewModel,
    onOpenCodespaces: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isDualPane by rememberSaveable { mutableStateOf(true) }
    var singlePaneIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Remote SFTP, 1 = Local Android
    var showSessionMenu by remember { mutableStateOf(false) }

    var selectedRemotePaths by remember { mutableStateOf(setOf<String>()) }
    var selectedLocalUris by remember { mutableStateOf(setOf<String>()) }

    var activeActionEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var pendingDownloadEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var pendingDownloadFolder by remember { mutableStateOf<RemoteEntry?>(null) }
    var pendingDownloadBatch by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<RemoteEntry?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var compressTargets by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var compressNameInput by remember { mutableStateOf("") }
    var deleteConfirmTargets by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var showFolderAccessHelper by remember { mutableStateOf(false) }

    val activeSession = uiState.activeSession
    val isSshConnected = activeSession?.isConnected == true

    // Prune stale selection when remote directory refreshes
    LaunchedEffect(uiState.remoteEntries) {
        val visiblePaths = uiState.remoteEntries.map { it.fullPath }.toSet()
        selectedRemotePaths = selectedRemotePaths.intersect(visiblePaths)
    }
    LaunchedEffect(uiState.localItems) {
        val visibleUris = uiState.localItems.map { it.uri.toString() }.toSet()
        selectedLocalUris = selectedLocalUris.intersect(visibleUris)
    }

    val multiUploadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.uploadMultipleUris(uris)
    }

    val stageFilesPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.stagePickedFilesToLocalPane(uris)
    }

    val folderUploadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            viewModel.uploadFolderUri(treeUri)
        }
    }

    val folderDownloadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        val folder = pendingDownloadFolder
        pendingDownloadFolder = null
        if (treeUri != null && folder != null) {
            viewModel.downloadRemoteFolderToTreeUri(folder, treeUri)
        }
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

    val batchDownloadTreePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        val batch = pendingDownloadBatch
        pendingDownloadBatch = emptyList()
        if (treeUri != null && batch.isNotEmpty()) {
            viewModel.downloadMultipleToTreeUri(batch, treeUri)
            selectedRemotePaths = emptySet()
        } else if (batch.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewModel.downloadRemoteEntriesToDownloadsPublic(batch)
            selectedRemotePaths = emptySet()
        }
    }

    val manageAllFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshAllFilesPermissionState()
    }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshAllFilesPermissionState()
    }

    val localFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            val ok = viewModel.setLocalFolderUri(treeUri)
            if (!ok) showFolderAccessHelper = true
        }
    }

    fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appSettingsIntent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            val resolved = runCatching {
                manageAllFilesLauncher.launch(appSettingsIntent)
            }
            if (resolved.isFailure) {
                runCatching { manageAllFilesLauncher.launch(fallbackIntent) }
            }
        } else {
            val perms = buildList {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }.toTypedArray()
            legacyStoragePermissionLauncher.launch(perms)
        }
    }

    fun launchSmartFolderPicker() {
        localFolderPicker.launch(downloadsInitialTreeUri())
    }

    fun openContentUri(uri: Uri, mimeType: String) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(viewIntent, "Open with").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }

    fun triggerSmartDownload(entries: List<RemoteEntry>) {
        if (entries.isEmpty()) return
        val canWriteLocalPane = (uiState.hasAllFilesAccess && uiState.localDirectoryPath.isNotBlank() && !uiState.localPickedOnlyMode) ||
            (uiState.localFolderUri.isNotBlank() && uiState.localFolderWritable && !uiState.localPickedOnlyMode)
        if (canWriteLocalPane) {
            viewModel.downloadRemoteEntriesToLocalFolder(entries)
            selectedRemotePaths = emptySet()
        } else if (entries.size == 1 && entries.first().isDirectory) {
            val folder = entries.first()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                viewModel.downloadRemoteFolderToDefault(folder)
                selectedRemotePaths = emptySet()
            } else {
                pendingDownloadFolder = folder
                folderDownloadPicker.launch(downloadsInitialTreeUri())
            }
        } else if (entries.size == 1) {
            pendingDownloadEntry = entries.first()
            downloadCreator.launch(entries.first().name)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewModel.downloadRemoteEntriesToDownloadsPublic(entries)
            selectedRemotePaths = emptySet()
        } else {
            pendingDownloadBatch = entries
            batchDownloadTreePicker.launch(downloadsInitialTreeUri())
        }
    }

    // Dialogs & Contextual Sheet
    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("New Remote Folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createRemoteFolder(newFolderName)
                        newFolderName = ""
                        showNewFolderDialog = false
                    },
                    enabled = newFolderName.isNotBlank()
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showNewFileDialog) {
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            title = { Text("New Code / Text File") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "In ${uiState.remotePath}",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newFileName,
                        onValueChange = { newFileName = it },
                        label = { Text("File name (e.g. app.py, index.html, .env)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("new_remote_file_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = newFileName.trim()
                        newFileName = ""
                        showNewFileDialog = false
                        viewModel.openNewRemoteCodeEditor(target)
                    },
                    enabled = newFileName.isNotBlank() && !newFileName.contains('/'),
                    modifier = Modifier.testTag("create_new_remote_file_confirm")
                ) { Text("Create & Edit") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = false }) { Text("Cancel") }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("New name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameRemoteEntry(target, renameInput)
                        renameTarget = null
                    },
                    enabled = renameInput.isNotBlank() && renameInput != target.name
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (compressTargets.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { compressTargets = emptyList() },
            title = { Text("Compress ${compressTargets.size} item(s)") },
            text = {
                OutlinedTextField(
                    value = compressNameInput,
                    onValueChange = { compressNameInput = it },
                    label = { Text("Archive name (.zip / .tar.gz)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.compressRemoteEntries(compressTargets, compressNameInput)
                        compressTargets = emptyList()
                        selectedRemotePaths = emptySet()
                    },
                    enabled = compressNameInput.isNotBlank()
                ) { Text("Compress") }
            },
            dismissButton = {
                TextButton(onClick = { compressTargets = emptyList() }) { Text("Cancel") }
            }
        )
    }

    if (deleteConfirmTargets.isNotEmpty()) {
        val count = deleteConfirmTargets.size
        val desc = if (count == 1) deleteConfirmTargets.first().name else "$count selected items"
        AlertDialog(
            onDismissRequest = { deleteConfirmTargets = emptyList() },
            title = { Text("Delete $desc?") },
            text = { Text("This permanently deletes the selected item(s) from the Codespace.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        viewModel.deleteMultipleRemoteEntries(deleteConfirmTargets)
                        deleteConfirmTargets = emptyList()
                        selectedRemotePaths = emptySet()
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTargets = emptyList() }) { Text("Cancel") }
            }
        )
    }

    if (showFolderAccessHelper) {
        AlertDialog(
            onDismissRequest = { showFolderAccessHelper = false },
            title = { Text("Enable Storage Access") },
            text = {
                Text(
                    "Grant All Files Access to browse /storage/emulated/0, Downloads, and Documents directly, or pick individual files using the system picker."
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            showFolderAccessHelper = false
                            stageFilesPicker.launch(arrayOf("*/*"))
                        }
                    ) { Text("Pick Files") }
                    Button(
                        onClick = {
                            showFolderAccessHelper = false
                            requestStorageAccess()
                        }
                    ) { Text("Grant Storage Access") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showFolderAccessHelper = false }) { Text("Close") }
            }
        )
    }

    uiState.codeEditor?.let { editor ->
        RemoteCodeEditorDialog(
            editorState = editor,
            onContentChange = { viewModel.updateCodeEditorContent(it) },
            onToggleWrap = { viewModel.toggleCodeEditorWordWrap() },
            onSave = { viewModel.saveCodeEditorFile() },
            onOpenExternally = if (!editor.isNewFile) {
                {
                    val fallbackEntry = uiState.remoteEntries.firstOrNull { it.fullPath == editor.remotePath }
                        ?: RemoteEntry(
                            name = editor.fileName,
                            fullPath = editor.remotePath,
                            isDirectory = false,
                            sizeBytes = 0L,
                            permissions = "-rw-r--r--",
                            modifiedEpochSec = 0L
                        )
                    viewModel.closeCodeEditor()
                    viewModel.openRemoteFileWithPreview(fallbackEntry) { uri, mime ->
                        openContentUri(uri, mime)
                    }
                }
            } else {
                null
            },
            onClose = { viewModel.closeCodeEditor() }
        )
    }

    activeActionEntry?.let { entry ->
        ModalBottomSheet(
            onDismissRequest = { activeActionEntry = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            val hasWritableLocalTarget =
                (uiState.hasAllFilesAccess && uiState.localDirectoryPath.isNotBlank() && !uiState.localPickedOnlyMode) ||
                    (uiState.localFolderUri.isNotBlank() && uiState.localFolderWritable && !uiState.localPickedOnlyMode)
            RemoteEntryActionSheet(
                entry = entry,
                hasLocalFolder = hasWritableLocalTarget,
                localFolderName = uiState.localFolderName,
                onEditInCodeEditor = {
                    activeActionEntry = null
                    viewModel.openRemoteCodeEditor(entry)
                },
                onDownloadToPane = {
                    activeActionEntry = null
                    triggerSmartDownload(listOf(entry))
                },
                onDownloadSaveAs = {
                    activeActionEntry = null
                    pendingDownloadEntry = entry
                    downloadCreator.launch(entry.name)
                },
                onDownloadFolderDefault = {
                    activeActionEntry = null
                    if (hasWritableLocalTarget || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        viewModel.downloadRemoteFolderToDefault(entry)
                    } else {
                        pendingDownloadFolder = entry
                        folderDownloadPicker.launch(downloadsInitialTreeUri())
                    }
                },
                onDownloadFolderAs = {
                    activeActionEntry = null
                    pendingDownloadFolder = entry
                    folderDownloadPicker.launch(downloadsInitialTreeUri())
                },
                onOpen = {
                    activeActionEntry = null
                    viewModel.openRemoteFileWithPreview(entry) { uri, mime ->
                        openContentUri(uri, mime)
                    }
                },
                onRename = {
                    activeActionEntry = null
                    renameTarget = entry
                    renameInput = entry.name
                },
                onExtract = {
                    activeActionEntry = null
                    viewModel.extractRemoteArchive(entry)
                },
                onCompress = {
                    activeActionEntry = null
                    compressTargets = listOf(entry)
                    compressNameInput = entry.name.substringBeforeLast('.').ifBlank { entry.name }
                },
                onDelete = {
                    activeActionEntry = null
                    deleteConfirmTargets = listOf(entry)
                }
            )
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Slim Unified File Bridge Toolbar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Active Codespace Session Dropdown
                Box(modifier = Modifier.weight(1f)) {
                    Surface(
                        onClick = {
                            if (uiState.sessionTabs.isNotEmpty()) showSessionMenu = true
                            else onOpenCodespaces()
                        },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(
                                        color = if (isSshConnected) EmeraldMint else AmberGlow,
                                        shape = CircleShape
                                    )
                            )
                            Text(
                                text = activeSession?.repoShortName ?: "Connect Codespace",
                                fontFamily = MonoFontFamily,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Switch active Codespace",
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showSessionMenu,
                        onDismissRequest = { showSessionMenu = false }
                    ) {
                        uiState.sessionTabs.forEach { tab ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = tab.repoShortName,
                                        fontFamily = MonoFontFamily,
                                        fontWeight = if (tab.codespaceName == uiState.activeSessionName) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .background(
                                                color = if (tab.isConnected) EmeraldMint else AmberGlow,
                                                shape = CircleShape
                                            )
                                    )
                                },
                                onClick = {
                                    viewModel.switchActiveSession(tab.codespaceName)
                                    showSessionMenu = false
                                }
                            )
                        }
                    }
                }

                IconButton(
                    onClick = { isDualPane = !isDualPane },
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("toggle_dual_pane_button")
                ) {
                    Icon(
                        imageVector = if (isDualPane) Icons.Filled.ViewStream else Icons.Filled.ViewAgenda,
                        contentDescription = if (isDualPane) "Switch to single pane" else "Switch to dual-pane split view",
                        tint = if (isDualPane) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp)
                    )
                }

                IconButton(
                    onClick = { multiUploadPicker.launch(arrayOf("*/*")) },
                    enabled = isSshConnected,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("sftp_upload_button")
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = "Upload files", modifier = Modifier.size(19.dp))
                }

                IconButton(
                    onClick = { folderUploadPicker.launch(downloadsInitialTreeUri()) },
                    enabled = isSshConnected,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("sftp_upload_folder_button")
                ) {
                    Icon(Icons.Filled.DriveFolderUpload, contentDescription = "Upload folder", modifier = Modifier.size(19.dp))
                }

                IconButton(
                    onClick = { showNewFileDialog = true },
                    enabled = isSshConnected,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("sftp_new_file_button")
                ) {
                    Icon(Icons.Filled.NoteAdd, contentDescription = "New remote file", modifier = Modifier.size(19.dp))
                }

                IconButton(
                    onClick = { showNewFolderDialog = true },
                    enabled = isSshConnected,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = "New remote folder", modifier = Modifier.size(19.dp))
                }
            }
        }

        // Collapsible Slim Transfer Progress Banner
        val activeOrRecentTransfers = uiState.transfers.take(2)
        AnimatedVisibility(
            visible = activeOrRecentTransfers.isNotEmpty() &&
                activeOrRecentTransfers.any { it.status == TransferStatus.IN_PROGRESS },
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            TransferQueueBanner(transfers = activeOrRecentTransfers)
        }

        // Main Split or Single Pane Workspace
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val isWide = maxWidth >= 840.dp

            if (isDualPane) {
                if (isWide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        RemoteSftpPane(
                            uiState = uiState,
                            isSshConnected = isSshConnected,
                            isConnecting = activeSession?.isConnecting == true,
                            selectedPaths = selectedRemotePaths,
                            onToggleSelect = { path ->
                                selectedRemotePaths = if (path in selectedRemotePaths) selectedRemotePaths - path else selectedRemotePaths + path
                            },
                            onSelectAll = {
                                selectedRemotePaths = if (selectedRemotePaths.size == uiState.remoteEntries.size) emptySet()
                                else uiState.remoteEntries.map { it.fullPath }.toSet()
                            },
                            onClearSelection = { selectedRemotePaths = emptySet() },
                            onEntryOpen = { entry ->
                                when {
                                    entry.isDirectory -> viewModel.loadRemoteDirectory(entry.fullPath)
                                    RemoteFileTypeClassifier.isEditableCodeOrTextFile(entry.name, entry.sizeBytes) ->
                                        viewModel.openRemoteCodeEditor(entry)
                                    else -> activeActionEntry = entry
                                }
                            },
                            onEntryMenu = { entry -> activeActionEntry = entry },
                            onBatchDownload = { entries -> triggerSmartDownload(entries) },
                            onBatchCompress = { entries ->
                                compressTargets = entries
                                compressNameInput = if (entries.size == 1) entries.first().name.substringBeforeLast('.') else "bundle"
                            },
                            onBatchDelete = { entries -> deleteConfirmTargets = entries },
                            viewModel = viewModel,
                            onOpenCodespaces = onOpenCodespaces,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(1.dp)
                                .background(MaterialTheme.colorScheme.outline)
                        )
                        LocalAndroidPane(
                            uiState = uiState,
                            isSshConnected = isSshConnected,
                            selectedUris = selectedLocalUris,
                            onToggleSelect = { uriStr ->
                                selectedLocalUris = if (uriStr in selectedLocalUris) selectedLocalUris - uriStr else selectedLocalUris + uriStr
                            },
                            onSelectAll = {
                                selectedLocalUris = if (selectedLocalUris.size == uiState.localItems.size) emptySet()
                                else uiState.localItems.map { it.uri.toString() }.toSet()
                            },
                            onClearSelection = { selectedLocalUris = emptySet() },
                            viewModel = viewModel,
                            onGrantStorageAccess = { requestStorageAccess() },
                            onPickFolder = { launchSmartFolderPicker() },
                            onPickFiles = { stageFilesPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        RemoteSftpPane(
                            uiState = uiState,
                            isSshConnected = isSshConnected,
                            isConnecting = activeSession?.isConnecting == true,
                            selectedPaths = selectedRemotePaths,
                            onToggleSelect = { path ->
                                selectedRemotePaths = if (path in selectedRemotePaths) selectedRemotePaths - path else selectedRemotePaths + path
                            },
                            onSelectAll = {
                                selectedRemotePaths = if (selectedRemotePaths.size == uiState.remoteEntries.size) emptySet()
                                else uiState.remoteEntries.map { it.fullPath }.toSet()
                            },
                            onClearSelection = { selectedRemotePaths = emptySet() },
                            onEntryOpen = { entry ->
                                when {
                                    entry.isDirectory -> viewModel.loadRemoteDirectory(entry.fullPath)
                                    RemoteFileTypeClassifier.isEditableCodeOrTextFile(entry.name, entry.sizeBytes) ->
                                        viewModel.openRemoteCodeEditor(entry)
                                    else -> activeActionEntry = entry
                                }
                            },
                            onEntryMenu = { entry -> activeActionEntry = entry },
                            onBatchDownload = { entries -> triggerSmartDownload(entries) },
                            onBatchCompress = { entries ->
                                compressTargets = entries
                                compressNameInput = if (entries.size == 1) entries.first().name.substringBeforeLast('.') else "bundle"
                            },
                            onBatchDelete = { entries -> deleteConfirmTargets = entries },
                            viewModel = viewModel,
                            onOpenCodespaces = onOpenCodespaces,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outline)
                        LocalAndroidPane(
                            uiState = uiState,
                            isSshConnected = isSshConnected,
                            selectedUris = selectedLocalUris,
                            onToggleSelect = { uriStr ->
                                selectedLocalUris = if (uriStr in selectedLocalUris) selectedLocalUris - uriStr else selectedLocalUris + uriStr
                            },
                            onSelectAll = {
                                selectedLocalUris = if (selectedLocalUris.size == uiState.localItems.size) emptySet()
                                else uiState.localItems.map { it.uri.toString() }.toSet()
                            },
                            onClearSelection = { selectedLocalUris = emptySet() },
                            viewModel = viewModel,
                            onGrantStorageAccess = { requestStorageAccess() },
                            onPickFolder = { launchSmartFolderPicker() },
                            onPickFiles = { stageFilesPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        val labels = listOf("Codespace SFTP", "Android Storage")
                        labels.forEachIndexed { idx, label ->
                            SegmentedButton(
                                selected = singlePaneIndex == idx,
                                onClick = { singlePaneIndex = idx },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = labels.size),
                                modifier = Modifier.testTag("file_pane_tab_$idx")
                            ) {
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    if (singlePaneIndex == 0) {
                        RemoteSftpPane(
                            uiState = uiState,
                            isSshConnected = isSshConnected,
                            isConnecting = activeSession?.isConnecting == true,
                            selectedPaths = selectedRemotePaths,
                            onToggleSelect = { path ->
                                selectedRemotePaths = if (path in selectedRemotePaths) selectedRemotePaths - path else selectedRemotePaths + path
                            },
                            onSelectAll = {
                                selectedRemotePaths = if (selectedRemotePaths.size == uiState.remoteEntries.size) emptySet()
                                else uiState.remoteEntries.map { it.fullPath }.toSet()
                            },
                            onClearSelection = { selectedRemotePaths = emptySet() },
                            onEntryOpen = { entry ->
                                when {
                                    entry.isDirectory -> viewModel.loadRemoteDirectory(entry.fullPath)
                                    RemoteFileTypeClassifier.isEditableCodeOrTextFile(entry.name, entry.sizeBytes) ->
                                        viewModel.openRemoteCodeEditor(entry)
                                    else -> activeActionEntry = entry
                                }
                            },
                            onEntryMenu = { entry -> activeActionEntry = entry },
                            onBatchDownload = { entries -> triggerSmartDownload(entries) },
                            onBatchCompress = { entries ->
                                compressTargets = entries
                                compressNameInput = if (entries.size == 1) entries.first().name.substringBeforeLast('.') else "bundle"
                            },
                            onBatchDelete = { entries -> deleteConfirmTargets = entries },
                            viewModel = viewModel,
                            onOpenCodespaces = onOpenCodespaces,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    } else {
                        LocalAndroidPane(
                            uiState = uiState,
                            isSshConnected = isSshConnected,
                            selectedUris = selectedLocalUris,
                            onToggleSelect = { uriStr ->
                                selectedLocalUris = if (uriStr in selectedLocalUris) selectedLocalUris - uriStr else selectedLocalUris + uriStr
                            },
                            onSelectAll = {
                                selectedLocalUris = if (selectedLocalUris.size == uiState.localItems.size) emptySet()
                                else uiState.localItems.map { it.uri.toString() }.toSet()
                            },
                            onClearSelection = { selectedLocalUris = emptySet() },
                            viewModel = viewModel,
                            onGrantStorageAccess = { requestStorageAccess() },
                            onPickFolder = { launchSmartFolderPicker() },
                            onPickFiles = { stageFilesPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferQueueBanner(transfers: List<TransferRecord>) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            transfers.forEach { t ->
                val prefix = if (t.direction == TransferDirection.UPLOAD) "↑" else "↓"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$prefix ${t.fileName}",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = when (t.status) {
                            TransferStatus.IN_PROGRESS -> {
                                if (t.totalBytes > 0L) {
                                    "${formatBytes(t.bytesTransferred)} / ${formatBytes(t.totalBytes)}"
                                } else {
                                    formatBytes(t.bytesTransferred)
                                }
                            }
                            TransferStatus.COMPLETED -> "Done"
                            TransferStatus.FAILED -> "Failed"
                        },
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = when (t.status) {
                            TransferStatus.COMPLETED -> EmeraldMint
                            TransferStatus.FAILED -> MaterialTheme.colorScheme.error
                            TransferStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
                        }
                    )
                }
                if (t.status == TransferStatus.IN_PROGRESS && t.detail.isNotBlank()) {
                    Text(
                        text = t.detail,
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (t.status == TransferStatus.IN_PROGRESS) {
                    if (t.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { (t.bytesTransferred.toFloat() / t.totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteSftpPane(
    uiState: CodespaceUiState,
    isSshConnected: Boolean,
    isConnecting: Boolean,
    selectedPaths: Set<String>,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onEntryOpen: (RemoteEntry) -> Unit,
    onEntryMenu: (RemoteEntry) -> Unit,
    onBatchDownload: (List<RemoteEntry>) -> Unit,
    onBatchCompress: (List<RemoteEntry>) -> Unit,
    onBatchDelete: (List<RemoteEntry>) -> Unit,
    viewModel: CodespaceViewModel,
    onOpenCodespaces: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedEntries = remember(uiState.remoteEntries, selectedPaths) {
        uiState.remoteEntries.filter { it.fullPath in selectedPaths }
    }

    Column(modifier = modifier.background(MaterialTheme.colorScheme.background)) {
        // Slim 38dp Breadcrumb & Quick-Jump Header
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                        .clickable(enabled = isSshConnected && uiState.remotePath != "/") {
                            viewModel.navigateRemoteUp()
                        }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Parent folder",
                        tint = if (isSshConnected && uiState.remotePath != "/") MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(17.dp)
                    )
                }

                Text(
                    text = uiState.remotePath,
                    fontFamily = MonoFontFamily,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                QuickJumpChip("~", enabled = isSshConnected) {
                    viewModel.loadRemoteDirectory(uiState.remoteHomePath)
                }
                QuickJumpChip("WS", enabled = isSshConnected) {
                    viewModel.loadRemoteDirectory(uiState.remoteWorkspacePath)
                }
                QuickJumpChip("/root", enabled = isSshConnected) {
                    viewModel.loadRemoteDirectory("/root")
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                        .clickable(enabled = isSshConnected) { viewModel.loadRemoteDirectory() }
                ) {
                    if (uiState.isLoadingRemoteFiles) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh remote directory",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        // File List Body
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (!isSshConnected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isConnecting) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                            Text(
                                text = uiState.activeSession?.statusDetail ?: "Opening SFTP tunnel...",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            Text(
                                "Connect a Codespace to browse remote files",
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
                Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Empty directory (${uiState.remotePath})",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(uiState.remoteEntries, key = { it.fullPath }) { entry ->
                        val isSelected = entry.fullPath in selectedPaths
                        val (icon, iconTint) = resolveFileIcon(entry.name, entry.isDirectory)

                        Row(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .height(50.dp)
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.background
                                )
                                .combinedClickable(
                                    onClick = {
                                        if (selectedPaths.isNotEmpty()) {
                                            onToggleSelect(entry.fullPath)
                                        } else {
                                            onEntryOpen(entry)
                                        }
                                    },
                                    onLongClick = { onToggleSelect(entry.fullPath) }
                                )
                                .padding(start = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clickable { onToggleSelect(entry.fullPath) }
                            ) {
                                if (selectedPaths.isNotEmpty()) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                        contentDescription = if (isSelected) "Deselect ${entry.name}" else "Select ${entry.name}",
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = if (entry.isDirectory) "Folder" else "File",
                                        tint = iconTint,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.width(6.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (entry.isDirectory) FontWeight.Medium else FontWeight.Normal,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (entry.isDirectory) {
                                        "${entry.permissions} • ${formatShortDate(entry.modifiedEpochSec)}"
                                    } else {
                                        "${formatBytes(entry.sizeBytes)} • ${entry.permissions}"
                                    },
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = { onEntryMenu(entry) },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = "Actions for ${entry.name}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }

        // Contextual Multi-Select Action Bar
        AnimatedVisibility(
            visible = selectedEntries.isNotEmpty(),
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${selectedEntries.size} selected",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onSelectAll, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Filled.SelectAll, contentDescription = "Select all", modifier = Modifier.size(18.dp))
                        }
                        if (selectedEntries.isNotEmpty()) {
                            IconButton(onClick = { onBatchDownload(selectedEntries) }, modifier = Modifier.size(38.dp)) {
                                Icon(Icons.Filled.Download, contentDescription = "Download selected", tint = EmeraldMint, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(onClick = { onBatchCompress(selectedEntries) }, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Filled.Archive, contentDescription = "Compress selected", tint = AmberGlow, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { onBatchDelete(selectedEntries) }, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete selected", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onClearSelection, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear selection", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalAndroidPane(
    uiState: CodespaceUiState,
    isSshConnected: Boolean,
    selectedUris: Set<String>,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    viewModel: CodespaceViewModel,
    onGrantStorageAccess: () -> Unit,
    onPickFolder: () -> Unit,
    onPickFiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedItems = remember(uiState.localItems, selectedUris) {
        uiState.localItems.filter { it.uri.toString() in selectedUris }
    }
    val hasDirectAccess = uiState.hasAllFilesAccess

    Column(modifier = modifier.background(MaterialTheme.colorScheme.background)) {
        // Slim 38dp Local Folder Bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (hasDirectAccess && !uiState.localPickedOnlyMode && uiState.localDirectoryPath.isNotBlank()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 34.dp, minHeight = 36.dp)
                            .clickable { viewModel.navigateLocalUp() }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Parent Android directory",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Filled.FolderOpen,
                        contentDescription = null,
                        tint = EmeraldMint,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Text(
                    text = if (hasDirectAccess) uiState.localFolderName else "Android: ${uiState.localFolderName}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (hasDirectAccess) {
                    QuickJumpChip(
                        label = "Downloads",
                        enabled = true,
                        modifier = Modifier.testTag("local_jump_downloads"),
                        onClick = { viewModel.jumpToLocalDownloads() }
                    )
                    QuickJumpChip(
                        label = "Documents",
                        enabled = true,
                        modifier = Modifier.testTag("local_jump_documents"),
                        onClick = { viewModel.jumpToLocalDocuments() }
                    )
                    QuickJumpChip(
                        label = "Internal",
                        enabled = true,
                        modifier = Modifier.testTag("local_jump_internal"),
                        onClick = { viewModel.jumpToLocalInternalStorage() }
                    )
                } else {
                    QuickJumpChip(
                        label = "Access",
                        enabled = true,
                        modifier = Modifier.testTag("grant_storage_chip"),
                        onClick = onGrantStorageAccess
                    )
                    QuickJumpChip(
                        label = "Files",
                        enabled = true,
                        modifier = Modifier.testTag("pick_local_files_button"),
                        onClick = onPickFiles
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 34.dp, minHeight = 36.dp)
                        .clickable(enabled = (hasDirectAccess || uiState.localFolderUri.isNotBlank()) && !uiState.localPickedOnlyMode) {
                            viewModel.refreshLocalFolder()
                        }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh local folder",
                        tint = if ((hasDirectAccess || uiState.localFolderUri.isNotBlank()) && !uiState.localPickedOnlyMode) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (!hasDirectAccess && uiState.localItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Grant full storage access to browse /storage/emulated/0, Downloads, and Documents directly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onGrantStorageAccess,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("grant_storage_access_button")
                            ) {
                                Text("Grant Storage Access")
                            }
                            TextButton(
                                onClick = onPickFiles,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Pick Files")
                            }
                        }
                    }
                }
            } else if (uiState.localItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Directory is empty (${uiState.localFolderName})",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!hasDirectAccess) {
                            TextButton(onClick = onPickFolder) {
                                Text("Switch SAF Folder")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(uiState.localItems, key = { it.uri.toString() }) { item ->
                        val uriStr = item.uri.toString()
                        val isSelected = uriStr in selectedUris
                        val (icon, iconTint) = resolveFileIcon(item.name, item.isDirectory)

                        Row(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .height(50.dp)
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.background
                                )
                                .combinedClickable(
                                    onClick = {
                                        if (selectedUris.isNotEmpty()) {
                                            onToggleSelect(uriStr)
                                        } else if (item.isDirectory && item.uri.scheme == "file") {
                                            item.uri.path?.let { path ->
                                                viewModel.loadLocalFilePath(path)
                                            }
                                        } else if (isSshConnected) {
                                            if (item.isDirectory) viewModel.uploadFolderUri(item.uri)
                                            else viewModel.uploadUriToRemote(item.uri)
                                        }
                                    },
                                    onLongClick = { onToggleSelect(uriStr) }
                                )
                                .padding(start = 8.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clickable { onToggleSelect(uriStr) }
                            ) {
                                if (selectedUris.isNotEmpty()) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                        contentDescription = if (isSelected) "Deselect ${item.name}" else "Select ${item.name}",
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = if (item.isDirectory) "Folder" else "File",
                                        tint = iconTint,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.width(6.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (item.isDirectory) FontWeight.Medium else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (item.isDirectory) "Android Directory" else formatBytes(item.sizeBytes),
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }

                            IconButton(
                                onClick = {
                                    if (item.isDirectory) viewModel.uploadFolderUri(item.uri)
                                    else viewModel.uploadUriToRemote(item.uri)
                                },
                                enabled = isSshConnected,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CloudUpload,
                                    contentDescription = "Push ${item.name} to Codespace",
                                    tint = if (isSshConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = selectedItems.isNotEmpty(),
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${selectedItems.size} local selected",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = EmeraldMint
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onSelectAll, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Filled.SelectAll, contentDescription = "Select all local", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = {
                                viewModel.uploadLocalItems(selectedItems)
                                onClearSelection()
                            },
                            enabled = isSshConnected,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = "Push selected to Codespace", tint = EmeraldMint, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onClearSelection, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear local selection", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickJumpChip(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(5.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.height(26.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        ) {
            Text(
                text = label,
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RemoteEntryActionSheet(
    entry: RemoteEntry,
    hasLocalFolder: Boolean,
    localFolderName: String,
    onEditInCodeEditor: () -> Unit,
    onDownloadToPane: () -> Unit,
    onDownloadSaveAs: () -> Unit,
    onDownloadFolderDefault: () -> Unit,
    onDownloadFolderAs: () -> Unit,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onExtract: () -> Unit,
    onCompress: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    var copiedBanner by remember(entry.fullPath) { mutableStateOf<String?>(null) }

    fun copyToClipboard(label: String, text: String, toastMessage: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        copiedBanner = toastMessage
        Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
    }

    val lower = entry.name.lowercase()
    val isArchive = !entry.isDirectory && (
        lower.endsWith(".zip") || lower.endsWith(".apks") ||
            lower.endsWith(".tar") || lower.endsWith(".tar.gz") ||
            lower.endsWith(".tgz") || lower.endsWith(".tar.bz2") || lower.endsWith(".tar.xz")
        )
    val isEditableText = !entry.isDirectory && RemoteFileTypeClassifier.isEditableCodeOrTextFile(entry.name, entry.sizeBytes)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { copyToClipboard("File name", entry.name, "Copied file name") }
                .minimumInteractiveComponentSize()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("copy_remote_entry_name"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = "Copy file name",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { copyToClipboard("File path", entry.fullPath, "Copied path") }
                .minimumInteractiveComponentSize()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("copy_remote_entry_path"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = entry.fullPath,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = "Copy file path",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
        copiedBanner?.let { banner ->
            Text(
                text = banner,
                style = MaterialTheme.typography.labelSmall,
                color = EmeraldMint,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

        if (entry.isDirectory) {
            ActionSheetRow(
                icon = Icons.Filled.Download,
                label = if (hasLocalFolder) "Download Folder to $localFolderName" else "Download Folder",
                tint = EmeraldMint,
                modifier = Modifier.testTag("action_download_folder"),
                onClick = onDownloadFolderDefault
            )
            ActionSheetRow(
                icon = Icons.Filled.FolderOpen,
                label = "Download Folder As...",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("action_download_folder_as"),
                onClick = onDownloadFolderAs
            )
        } else {
            if (isEditableText) {
                ActionSheetRow(
                    icon = Icons.Filled.Code,
                    label = "Edit in Code Editor",
                    tint = EmeraldMint,
                    onClick = onEditInCodeEditor
                )
            }
            if (hasLocalFolder) {
                ActionSheetRow(
                    icon = Icons.Filled.Download,
                    label = "Download to $localFolderName",
                    tint = EmeraldMint,
                    onClick = onDownloadToPane
                )
            }
            ActionSheetRow(
                icon = Icons.Filled.Download,
                label = if (hasLocalFolder) "Save As..." else "Download to Android",
                tint = MaterialTheme.colorScheme.primary,
                onClick = onDownloadSaveAs
            )
            ActionSheetRow(
                icon = Icons.AutoMirrored.Filled.OpenInNew,
                label = if (isEditableText) "Open Externally" else "Open / Preview",
                tint = MaterialTheme.colorScheme.primary,
                onClick = onOpen
            )
        }
        if (isArchive) {
            ActionSheetRow(
                icon = Icons.Filled.Unarchive,
                label = "Extract Archive Here",
                tint = AmberGlow,
                onClick = onExtract
            )
        }
        ActionSheetRow(
            icon = Icons.Filled.DriveFileRenameOutline,
            label = "Rename",
            tint = MaterialTheme.colorScheme.onSurface,
            onClick = onRename
        )
        ActionSheetRow(
            icon = Icons.Filled.Archive,
            label = "Compress to Archive",
            tint = AmberGlow,
            onClick = onCompress
        )
        ActionSheetRow(
            icon = Icons.Filled.DeleteOutline,
            label = "Delete",
            tint = MaterialTheme.colorScheme.error,
            onClick = onDelete
        )
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun ActionSheetRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun resolveFileIcon(name: String, isDirectory: Boolean): Pair<ImageVector, Color> {
    if (isDirectory) return Icons.Filled.Folder to MaterialTheme.colorScheme.primary
    val lower = name.lowercase()
    return when {
        lower.endsWith(".apk") || lower.endsWith(".apks") ->
            Icons.Filled.Android to EmeraldMint
        lower.endsWith(".zip") || lower.endsWith(".tar") || lower.endsWith(".gz") ||
            lower.endsWith(".tgz") || lower.endsWith(".xz") || lower.endsWith(".bz2") ->
            Icons.Filled.FolderZip to AmberGlow
        lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") || lower.endsWith(".svg") ->
            Icons.Filled.Image to MaterialTheme.colorScheme.tertiary
        lower.endsWith(".kt") || lower.endsWith(".kts") || lower.endsWith(".java") ||
            lower.endsWith(".py") || lower.endsWith(".ts") || lower.endsWith(".tsx") ||
            lower.endsWith(".js") || lower.endsWith(".jsx") || lower.endsWith(".json") ||
            lower.endsWith(".sh") || lower.endsWith(".yml") || lower.endsWith(".yaml") ||
            lower.endsWith(".toml") || lower.endsWith(".xml") || lower.endsWith(".md") ->
            Icons.Filled.Code to MaterialTheme.colorScheme.primary
        else -> Icons.Filled.Description to MaterialTheme.colorScheme.onSurfaceVariant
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

private fun formatShortDate(epochSec: Long): String {
    if (epochSec <= 0L) return ""
    val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
    return fmt.format(Date(epochSec * 1000L))
}

private fun downloadsInitialTreeUri(): Uri? = runCatching {
    DocumentsContract.buildDocumentUri(
        "com.android.externalstorage.documents",
        "primary:Download"
    )
}.getOrNull()
