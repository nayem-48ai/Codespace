package gh.codespace.ssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.codespace.ssh.persistence.TerminalCommandHelper
import gh.codespace.ssh.ssh.TerminalSnapshot
import gh.codespace.ssh.network.GitHubCodespacesClient
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.CodeSurface
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel
import gh.codespace.ssh.viewmodel.SessionTabSummary
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    uiState: CodespaceUiState,
    snapshotFlow: StateFlow<TerminalSnapshot>,
    viewModel: CodespaceViewModel,
    onBack: () -> Unit,
    onOpenCodespaces: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snapshotState = snapshotFlow.collectAsStateWithLifecycle()
    val fontSizeSp = uiState.terminalFontSizeSp
    val userAdjustedFont = !uiState.terminalAutoFit
    val defaultFgColor = Color(uiState.terminalTextColorArgb)
    val ctrlState = remember { mutableStateOf(false) }
    val altState = remember { mutableStateOf(false) }
    val shiftState = remember { mutableStateOf(false) }
    var showDrawer by remember { mutableStateOf(false) }
    var showSessionMenu by remember { mutableStateOf(false) }
    var showRecreateConfirm by remember { mutableStateOf(false) }
    var terminalInputView by remember { mutableStateOf<TerminalInputView?>(null) }

    val activeSession = uiState.activeSession
    val isPtyRunning = activeSession?.isPtyRunning == true
    val isConnecting = activeSession?.isConnecting == true
    val latestIsPtyRunning by rememberUpdatedState(isPtyRunning)

    fun clearModifiers() {
        ctrlState.value = false
        altState.value = false
        shiftState.value = false
    }

    fun sendKey(bytes: ByteArray) {
        viewModel.sendPtyBytes(bytes)
    }

    fun sendPrintable(raw: String) {
        if (raw.isEmpty()) return
        val sb = mutableListOf<Byte>()
        val isShift = shiftState.value
        val isCtrl = ctrlState.value
        val isAlt = altState.value
        for (ch in raw) {
            var c = ch
            if (isShift && c in 'a'..'z') {
                c = c.uppercaseChar()
            }
            when {
                isCtrl -> {
                    val upper = c.uppercaseChar()
                    val code = if (upper in '@'..'_' || upper in 'A'..'Z') {
                        upper.code and 0x1F
                    } else {
                        c.code
                    }
                    sb.add(code.toByte())
                }
                isAlt -> {
                    sb.add(0x1B)
                    sb.addAll(c.toString().toByteArray(Charsets.UTF_8).toList())
                }
                else -> {
                    sb.addAll(c.toString().toByteArray(Charsets.UTF_8).toList())
                }
            }
        }
        clearModifiers()
        sendKey(sb.toByteArray())
    }

    fun modifierMask(extraShift: Boolean, extraAlt: Boolean, extraCtrl: Boolean): Int {
        var mask = 1
        if (extraShift || shiftState.value) mask += 1
        if (extraAlt || altState.value) mask += 2
        if (extraCtrl || ctrlState.value) mask += 4
        return mask
    }

    fun sendArrow(
        letter: Char,
        extraShift: Boolean = false,
        extraAlt: Boolean = false,
        extraCtrl: Boolean = false
    ) {
        val mod = modifierMask(extraShift, extraAlt, extraCtrl)
        clearModifiers()
        val seq = if (mod > 1) {
            "\u001b[1;$mod$letter"
        } else if (snapshotState.value.applicationCursorKeys) {
            "\u001bO$letter"
        } else {
            "\u001b[$letter"
        }
        sendKey(seq.toByteArray(Charsets.US_ASCII))
    }

    fun sendTildeOrCursorKey(
        codeNum: Int?,
        cursorLetter: Char,
        extraShift: Boolean = false,
        extraAlt: Boolean = false,
        extraCtrl: Boolean = false
    ) {
        val mod = modifierMask(extraShift, extraAlt, extraCtrl)
        clearModifiers()
        val seq = if (codeNum != null) {
            if (mod > 1) "\u001b[$codeNum;$mod~" else "\u001b[$codeNum~"
        } else {
            if (mod > 1) "\u001b[1;$mod$cursorLetter" else "\u001b[$cursorLetter"
        }
        sendKey(seq.toByteArray(Charsets.US_ASCII))
    }

    fun sendTab(extraShift: Boolean = false) {
        val useShift = extraShift || shiftState.value
        clearModifiers()
        if (useShift) {
            sendKey("\u001b[Z".toByteArray(Charsets.US_ASCII))
        } else {
            sendKey(byteArrayOf(0x09))
        }
    }

    fun sendMouseEvent(buttonCode: Int, col1Based: Int, row1Based: Int, release: Boolean) {
        val snap = snapshotState.value
        if (!snap.mouseTrackingEnabled || !latestIsPtyRunning) return
        val suffix = if (release) 'm' else 'M'
        val seq = if (snap.mouseSgrMode) {
            "\u001b[<$buttonCode;$col1Based;$row1Based$suffix"
        } else {
            val code = if (release) 3 else buttonCode
            val cb = (code + 32).coerceAtMost(255).toChar()
            val cx = (col1Based + 32).coerceAtMost(255).toChar()
            val cy = (row1Based + 32).coerceAtMost(255).toChar()
            "\u001b[M$cb$cx$cy"
        }
        sendKey(seq.toByteArray(Charsets.ISO_8859_1))
    }

    if (showDrawer) {
        ModalBottomSheet(
            onDismissRequest = { showDrawer = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            TerminalDrawerContent(
                uiState = uiState,
                isPtyRunning = isPtyRunning,
                isConnecting = isConnecting,
                fontSizeSp = fontSizeSp,
                cols = snapshotState.value.cols,
                selectedColorArgb = uiState.terminalTextColorArgb,
                onDecreaseFont = {
                    val next = (fontSizeSp - 0.5f).coerceAtLeast(6.5f)
                    viewModel.updateTerminalFontPreferences(next, autoFit = false)
                },
                onIncreaseFont = {
                    val next = (fontSizeSp + 0.5f).coerceAtMost(18.0f)
                    viewModel.updateTerminalFontPreferences(next, autoFit = false)
                },
                onAutoFit = {
                    viewModel.updateTerminalFontPreferences(fontSizeSp, autoFit = true)
                },
                onSelectTextColor = { argb ->
                    viewModel.updateTerminalTextColor(argb)
                },
                onInjectPersistence = {
                    viewModel.injectPersistenceInActiveWorkspace()
                },
                onBackupNow = {
                    viewModel.backupActiveCodespaceNow()
                },
                onRestoreNow = {
                    viewModel.restoreActiveCodespaceNow()
                },
                onSendCommand = { cmd ->
                    viewModel.sendPtyText("$cmd\r")
                    showDrawer = false
                },
                onCopyBuffer = {
                    viewModel.copyPtyBuffer()
                    showDrawer = false
                },
                onClear = {
                    viewModel.clearPtyTerminal()
                    showDrawer = false
                },
                onRestartShell = {
                    if (activeSession?.isConnected == true) {
                        viewModel.startPtyShellForActive()
                    } else {
                        viewModel.retryConnectActive(activeSession?.codespaceName)
                    }
                    showDrawer = false
                }
            )
        }
    }

    if (showRecreateConfirm && activeSession != null) {
        AlertDialog(
            onDismissRequest = { showRecreateConfirm = false },
            title = { Text("Recreate Codespace?") },
            text = {
                Text(
                    "Deletes the stuck container for ${activeSession.repoShortName} and creates a fresh one. Any committed work and synced .persist backups will be restored automatically."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showRecreateConfirm = false
                        viewModel.recreateActiveCodespace(activeSession.codespaceName)
                    }
                ) { Text("Recreate") }
            },
            dismissButton = {
                TextButton(onClick = { showRecreateConfirm = false }) { Text("Cancel") }
            }
        )
    }

    val topInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val bottomInsets = WindowInsets.ime.union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CodeSurface)
            .windowInsetsPadding(topInsets)
            .windowInsetsPadding(bottomInsets)
    ) {
        // Slim Windows-Terminal-style borderless top strip (36dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 42.dp, minHeight = 36.dp)
                    .clickable(onClick = onBack)
                    .testTag("terminal_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Codespaces",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .clickable {
                            if (uiState.sessionTabs.isNotEmpty()) showSessionMenu = true
                            else onOpenCodespaces()
                        }
                        .padding(horizontal = 6.dp)
                        .testTag("terminal_session_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isConnecting) {
                        CircularProgressIndicator(
                            strokeWidth = 1.5.dp,
                            modifier = Modifier.size(10.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(
                                    color = when {
                                        isPtyRunning -> EmeraldMint
                                        activeSession?.isConnected == true -> AmberGlow
                                        else -> MaterialTheme.colorScheme.error
                                    },
                                    shape = CircleShape
                                )
                        )
                    }
                    TerminalTopBarTitle(
                        activeSession = activeSession,
                        isPtyRunning = isPtyRunning,
                        snapshotState = snapshotState,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Switch terminal session",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }

                DropdownMenu(
                    expanded = showSessionMenu,
                    onDismissRequest = { showSessionMenu = false }
                ) {
                    uiState.sessionTabs.forEach { tab ->
                        val selected = tab.codespaceName == uiState.activeSessionName
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .background(
                                                color = when {
                                                    tab.isPtyRunning || tab.isConnected -> EmeraldMint
                                                    tab.isConnecting -> AmberGlow
                                                    else -> MaterialTheme.colorScheme.error
                                                },
                                                shape = CircleShape
                                            )
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = tab.repoShortName,
                                            fontFamily = MonoFontFamily,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${tab.remoteUsername} • ${tab.statusDetail}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        viewModel.disconnectSession(tab.codespaceName)
                                        if (uiState.sessionTabs.size <= 1) showSessionMenu = false
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "Disconnect ${tab.repoShortName}",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            },
                            onClick = {
                                viewModel.switchActiveSession(tab.codespaceName)
                                showSessionMenu = false
                            }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Manage Codespaces...") },
                        leadingIcon = { Icon(Icons.Filled.Terminal, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showSessionMenu = false
                            onOpenCodespaces()
                        }
                    )
                }
            }

            TerminalGridDimensionsBadge(snapshotState = snapshotState)

            if (activeSession != null && !isPtyRunning && !isConnecting) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                        .clickable { viewModel.startPtyShellForActive() }
                        .testTag("terminal_restart_quick_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Restart shell",
                        tint = EmeraldMint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 40.dp, minHeight = 36.dp)
                    .clickable { showDrawer = true }
                    .testTag("terminal_drawer_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Terminal menu",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
        )

        // Native Termux-grade Android InputConnection bridge (0-buffer TYPE_NULL)
        AndroidView(
            factory = { ctx ->
                TerminalInputView(ctx).also { view ->
                    terminalInputView = view
                    view.onSendBytes = { sendKey(it) }
                    view.onSendPrintable = { sendPrintable(it) }
                    view.onPasteText = { viewModel.pasteToPty(it) }
                    view.onClipboardPaste = { viewModel.pasteFromClipboard() }
                    view.onSendTab = { sendTab(it) }
                    view.onSendArrow = { letter, s, a, c -> sendArrow(letter, s, a, c) }
                    view.onSendCursorOrTilde = { num, letter, s, a, c -> sendTildeOrCursorKey(num, letter, s, a, c) }
                    view.hasActiveModifiers = { ctrlState.value || altState.value || shiftState.value }
                    view.isCtrlActive = { ctrlState.value }
                    view.isAltActive = { altState.value }
                    view.onConsumeModifiers = { clearModifiers() }
                }
            },
            update = { view ->
                terminalInputView = view
            },
            modifier = Modifier
                .size(1.dp)
                .alpha(0f)
        )

        // Full-Bleed Terminal Canvas Viewport
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val hasNonBlankContent by remember(snapshotState) {
                derivedStateOf { snapshotState.value.hasNonBlankContent }
            }
            val showEmptyOverlay = activeSession == null || (!isPtyRunning && !hasNonBlankContent)

            if (showEmptyOverlay) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (activeSession == null) {
                            if (uiState.isCreatingCodespace) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = "Preparing Codespace...",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                if (uiState.persistStatusMessage.isNotBlank()) {
                                    Text(
                                        text = uiState.persistStatusMessage,
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                if (!uiState.isOnline) {
                                    Icon(
                                        imageVector = Icons.Filled.WifiOff,
                                        contentDescription = "No internet connection",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(30.dp)
                                    )
                                    Text(
                                        text = "No internet connection",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = "Reconnect Wi-Fi or mobile data to connect to a Codespace.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else if (!uiState.errorBanner.isNullOrBlank()) {
                                    Icon(
                                        imageVector = Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Text(
                                        text = uiState.errorBanner,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                } else {
                                    Text("No Codespace Connected", style = MaterialTheme.typography.titleMedium)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onOpenCodespaces,
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Pick / Create Codespace")
                                    }
                                }
                            }
                        } else if (isConnecting) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Text(
                                text = activeSession.repoShortName,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = activeSession.statusDetail,
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Container state: ${activeSession.rawState.ifBlank { "Starting" }}" +
                                    if (activeSession.connectElapsedSec > 0) " • ${activeSession.connectElapsedSec}s elapsed" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 4.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { viewModel.forceProbeSshNow(activeSession.codespaceName) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("terminal_probe_ssh_button")
                                ) {
                                    Text("Open Anyway (Probe SSH)", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { viewModel.restartCodespaceAndConnect(activeSession.codespaceName) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("terminal_restart_container_button")
                                ) {
                                    Text("Restart", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { showRecreateConfirm = true },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("terminal_recreate_container_button")
                                ) {
                                    Text("Recreate", maxLines = 1)
                                }
                                TextButton(
                                    onClick = { viewModel.cancelActiveConnection(activeSession.codespaceName) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Cancel", maxLines = 1)
                                }
                            }
                        } else if (!activeSession.isConnected) {
                            val isOfflineFailure = !uiState.isOnline || activeSession.lastError == "No internet connection"
                            val isQuotaFailure = !isOfflineFailure && GitHubCodespacesClient.isQuotaLimitErrorText(activeSession.lastError)
                            Icon(
                                imageVector = when {
                                    isOfflineFailure -> Icons.Filled.WifiOff
                                    isQuotaFailure -> Icons.Filled.Block
                                    else -> Icons.Filled.Warning
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = when {
                                    isOfflineFailure -> "No internet connection"
                                    isQuotaFailure -> "Codespaces Limit Reached"
                                    activeSession.lastError == "Connection cancelled" -> "Connection Cancelled"
                                    else -> "Connection Failed"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = activeSession.repoShortName,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (isOfflineFailure) {
                                    "Connect to Wi-Fi or mobile data, then tap Retry Connect."
                                } else {
                                    activeSession.lastError ?: activeSession.statusDetail
                                },
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 4.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.retryConnectActive(activeSession.codespaceName) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("terminal_retry_connect_button")
                                ) {
                                    Text(if (isQuotaFailure) "Check Again" else "Retry Connect", maxLines = 1)
                                }
                                if (!isOfflineFailure && !isQuotaFailure) {
                                    FilledTonalButton(
                                        onClick = { viewModel.forceProbeSshNow(activeSession.codespaceName) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Probe SSH", maxLines = 1)
                                    }
                                    OutlinedButton(
                                        onClick = { viewModel.restartCodespaceAndConnect(activeSession.codespaceName) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Restart", maxLines = 1)
                                    }
                                    OutlinedButton(
                                        onClick = { showRecreateConfirm = true },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Recreate", maxLines = 1)
                                    }
                                }
                                TextButton(
                                    onClick = onOpenCodespaces,
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Back", maxLines = 1)
                                }
                            }
                        } else {
                            // Tunnel is connected, PTY has not started or exited cleanly on blank screen
                            Text(
                                text = "${activeSession.repoShortName} • ${activeSession.statusDetail}",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { viewModel.startPtyShellForActive() },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Start Shell")
                                }
                                TextButton(
                                    onClick = onOpenCodespaces,
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Back")
                                }
                            }
                        }
                    }
                }
            } else {
                TerminalViewport(
                    snapshotState = snapshotState,
                    isPtyRunning = isPtyRunning,
                    fontSizeSp = fontSizeSp,
                    userAdjustedFont = userAdjustedFont,
                    defaultFgColor = defaultFgColor,
                    onFontSizeChange = { updated, fromUser ->
                        viewModel.updateTerminalFontPreferences(
                            fontSizeSp = updated,
                            autoFit = if (fromUser) false else uiState.terminalAutoFit
                        )
                    },
                    onGridSizeChanged = { cols, rows, wPx, hPx, forceSync ->
                        viewModel.resizePty(
                            cols = cols,
                            rows = rows,
                            widthPx = wPx,
                            heightPx = hPx,
                            forceSync = forceSync
                        )
                    },
                    onTapShowKeyboard = {
                        terminalInputView?.focusAndShowKeyboard()
                    },
                    onMouseEvent = { btn, col, row, release ->
                        terminalInputView?.requestFocus()
                        sendMouseEvent(btn, col, row, release)
                    },
                    onCopyText = { text ->
                        viewModel.copyToClipboard("Terminal Selection", text)
                    },
                    onPasteFromClipboard = {
                        viewModel.pasteFromClipboard()
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Non-blocking status / reconnect banner when scrollback exists
                if (activeSession != null && !isPtyRunning) {
                    val isOfflineBanner = !uiState.isOnline || activeSession.lastError == "No internet connection"
                    val isQuotaBanner = !isOfflineBanner && GitHubCodespacesClient.isQuotaLimitErrorText(activeSession.lastError)
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        border = BorderStroke(
                            1.dp,
                            if (isConnecting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isConnecting) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = activeSession.statusDetail +
                                        if (activeSession.connectElapsedSec > 0) " (${activeSession.connectElapsedSec}s)" else "",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = { viewModel.cancelActiveConnection(activeSession.codespaceName) },
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) {
                                    Text("Cancel", maxLines = 1)
                                }
                            } else {
                                Icon(
                                    imageVector = when {
                                        isOfflineBanner -> Icons.Filled.WifiOff
                                        isQuotaBanner -> Icons.Filled.Block
                                        else -> Icons.Filled.Warning
                                    },
                                    contentDescription = null,
                                    tint = if (activeSession.isConnected && !isOfflineBanner && !isQuotaBanner) AmberGlow else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = when {
                                        isOfflineBanner -> "No internet connection"
                                        else -> activeSession.lastError ?: activeSession.statusDetail
                                    },
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (activeSession.isConnected && !isOfflineBanner && !isQuotaBanner) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                FilledTonalButton(
                                    onClick = {
                                        if (activeSession.isConnected) {
                                            viewModel.startPtyShellForActive()
                                        } else {
                                            viewModel.retryConnectActive(activeSession.codespaceName)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    modifier = Modifier.testTag("terminal_banner_retry_button")
                                ) {
                                    Text(
                                        text = when {
                                            activeSession.isConnected -> "Restart Shell"
                                            isQuotaBanner -> "Check Again"
                                            else -> "Retry Connect"
                                        },
                                        maxLines = 1
                                    )
                                }
                                TextButton(
                                    onClick = onOpenCodespaces,
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) {
                                    Text("Back", maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
        )

        // Exact 2-Row Termux Extra-Keys Bar (Exact Order & Macros, Flat Seamless Styling)
        // Row 1: ESC, DRW, TAB, HOME(⇱H), PGUP(Pg▲), KBD, UP(▲), CTRL d CTRL d(🗑), ALT ENTER(↵)
        // Row 2: CTRL, ALT, SHF, END(E⇲), PGDN(Pg▼), LEFT(◀), DOWN(▼), RIGHT(▶), /
        TermuxExtraKeysBar(
            ctrlActive = ctrlState.value,
            altActive = altState.value,
            shiftActive = shiftState.value,
            onEsc = {
                clearModifiers()
                sendKey(byteArrayOf(0x1B))
            },
            onDrawer = { showDrawer = true },
            onTab = { sendTab(extraShift = false) },
            onHome = { sendTildeOrCursorKey(null, 'H') },
            onPgUp = { sendTildeOrCursorKey(5, ' ') },
            onKeyboard = {
                val view = terminalInputView
                if (view != null) {
                    val imeVisible = ViewCompat.getRootWindowInsets(view)
                        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    if (imeVisible) {
                        view.hideSoftKeyboard()
                    } else {
                        view.focusAndShowKeyboard()
                    }
                }
            },
            onUp = { sendArrow('A') },
            onCtrlDCtrlD = {
                clearModifiers()
                sendKey(byteArrayOf(0x04, 0x04))
            },
            onAltEnter = {
                clearModifiers()
                sendKey(byteArrayOf(0x1B, 0x0D))
            },
            onToggleCtrl = { ctrlState.value = !ctrlState.value },
            onToggleAlt = { altState.value = !altState.value },
            onToggleShift = { shiftState.value = !shiftState.value },
            onEnd = { sendTildeOrCursorKey(null, 'F') },
            onPgDn = { sendTildeOrCursorKey(6, ' ') },
            onLeft = { sendArrow('D') },
            onDown = { sendArrow('B') },
            onRight = { sendArrow('C') },
            onSlash = { sendPrintable("/") }
        )
    }
}

@Composable
private fun TerminalTopBarTitle(
    activeSession: SessionTabSummary?,
    isPtyRunning: Boolean,
    snapshotState: State<TerminalSnapshot>,
    modifier: Modifier = Modifier
) {
    val windowTitle = snapshotState.value.windowTitle
    Text(
        text = when {
            activeSession != null && windowTitle.isNotBlank() && isPtyRunning ->
                "${activeSession.repoShortName} • $windowTitle"
            activeSession != null ->
                "${activeSession.remoteUsername}@${activeSession.repoShortName}"
            else -> "Select Codespace"
        },
        fontFamily = MonoFontFamily,
        fontSize = 11.5.sp,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
private fun TerminalGridDimensionsBadge(
    snapshotState: State<TerminalSnapshot>,
    modifier: Modifier = Modifier
) {
    val snap = snapshotState.value
    Text(
        text = "${snap.cols}x${snap.rows}",
        fontFamily = MonoFontFamily,
        fontSize = 10.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
        modifier = modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun TermuxExtraKeysBar(
    ctrlActive: Boolean,
    altActive: Boolean,
    shiftActive: Boolean,
    onEsc: () -> Unit,
    onDrawer: () -> Unit,
    onTab: () -> Unit,
    onHome: () -> Unit,
    onPgUp: () -> Unit,
    onKeyboard: () -> Unit,
    onUp: () -> Unit,
    onCtrlDCtrlD: () -> Unit,
    onAltEnter: () -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onToggleShift: () -> Unit,
    onEnd: () -> Unit,
    onPgDn: () -> Unit,
    onLeft: () -> Unit,
    onDown: () -> Unit,
    onRight: () -> Unit,
    onSlash: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        // Row 1: ESC, DRW, TAB, ⇱H, Pg▲, KBD, ▲, 🗑, ↵
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ExtraKeyButton("ESC", onClick = onEsc, modifier = Modifier.weight(1f))
            ExtraKeyButton("DRW", onClick = onDrawer, modifier = Modifier.weight(1f))
            ExtraKeyButton("TAB", onClick = onTab, modifier = Modifier.weight(1f))
            ExtraKeyButton("⇱H", onClick = onHome, modifier = Modifier.weight(1f))
            ExtraKeyButton("Pg▲", onClick = onPgUp, modifier = Modifier.weight(1f))
            ExtraKeyButton("KBD", onClick = onKeyboard, modifier = Modifier.weight(1f))
            ExtraKeyButton("▲", onClick = onUp, modifier = Modifier.weight(1f))
            ExtraKeyButton("🗑", onClick = onCtrlDCtrlD, modifier = Modifier.weight(1f))
            ExtraKeyButton("↵", onClick = onAltEnter, modifier = Modifier.weight(1f))
        }
        // Row 2: CTRL, ALT, SHF, E⇲, Pg▼, ◀, ▼, ▶, /
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ExtraKeyButton("CTRL", active = ctrlActive, onClick = onToggleCtrl, modifier = Modifier.weight(1f))
            ExtraKeyButton("ALT", active = altActive, onClick = onToggleAlt, modifier = Modifier.weight(1f))
            ExtraKeyButton("SHF", active = shiftActive, onClick = onToggleShift, modifier = Modifier.weight(1f))
            ExtraKeyButton("E⇲", onClick = onEnd, modifier = Modifier.weight(1f))
            ExtraKeyButton("Pg▼", onClick = onPgDn, modifier = Modifier.weight(1f))
            ExtraKeyButton("◀", onClick = onLeft, modifier = Modifier.weight(1f))
            ExtraKeyButton("▼", onClick = onDown, modifier = Modifier.weight(1f))
            ExtraKeyButton("▶", onClick = onRight, modifier = Modifier.weight(1f))
            ExtraKeyButton("/", onClick = onSlash, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ExtraKeyButton(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(4.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        modifier = modifier.height(33.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

private val TERMINAL_TEXT_COLOR_PRESETS = listOf(
    "White" to 0xFFE6EDF3.toInt(),
    "Green" to 0xFF00E676.toInt(),
    "Cyan" to 0xFF00E5FF.toInt(),
    "Amber" to 0xFFFFD54F.toInt(),
    "Pink" to 0xFFFF80AB.toInt()
)

@Composable
private fun TerminalDrawerContent(
    uiState: CodespaceUiState,
    isPtyRunning: Boolean,
    isConnecting: Boolean,
    fontSizeSp: Float,
    cols: Int,
    selectedColorArgb: Int,
    onDecreaseFont: () -> Unit,
    onIncreaseFont: () -> Unit,
    onAutoFit: () -> Unit,
    onSelectTextColor: (Int) -> Unit,
    onInjectPersistence: () -> Unit,
    onBackupNow: () -> Unit,
    onRestoreNow: () -> Unit,
    onSendCommand: (String) -> Unit,
    onCopyBuffer: () -> Unit,
    onClear: () -> Unit,
    onRestartShell: () -> Unit
) {
    val activeSession = uiState.activeSession
    val activeCs = uiState.codespaces.firstOrNull { it.name == uiState.activeSessionName }
    val isPublicRepo = activeCs?.repoPrivate == false
    val isConnected = activeSession?.isConnected == true
    var customHexInput by remember(selectedColorArgb) {
        mutableStateOf(String.format("#%06X", selectedColorArgb and 0xFFFFFF))
    }
    val allAgentIds = remember { TerminalCommandHelper.CLI_AGENTS.map { it.id } }
    var selectedInstallAgents by remember { mutableStateOf(emptySet<String>()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Terminal & Codespace Agents", style = MaterialTheme.typography.titleLarge)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Font ${String.format("%.1f", fontSizeSp)}sp ($cols cols)",
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = "Pinch terminal to zoom • Long-press to select/copy/paste",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onAutoFit,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.testTag("drawer_font_auto")
                ) {
                    Text(if (uiState.terminalAutoFit) "Auto ✓" else "Auto")
                }
                OutlinedIconButton(
                    onClick = onDecreaseFont,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("drawer_font_decrease")
                ) {
                    Icon(Icons.Filled.Remove, contentDescription = "Decrease font")
                }
                OutlinedIconButton(
                    onClick = onIncreaseFont,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("drawer_font_increase")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Increase font")
                }
            }
        }

        // Terminal Text Color Presets + Custom Hex Selector
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Terminal Text Color",
                style = MaterialTheme.typography.labelLarge
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TERMINAL_TEXT_COLOR_PRESETS.forEach { (label, argb) ->
                    val isSelected = selectedColorArgb == argb
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(argb), CircleShape)
                            .border(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                shape = CircleShape
                            )
                            .clickable { onSelectTextColor(argb) }
                            .testTag("terminal_color_preset_${label.lowercase()}")
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "$label selected",
                                tint = Color.Black,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = customHexInput,
                    onValueChange = { raw ->
                        val cleaned = raw.uppercase().filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }.take(7)
                        customHexInput = cleaned
                        val hexDigits = cleaned.removePrefix("#")
                        if (hexDigits.length == 6) {
                            hexDigits.toIntOrNull(16)?.let { rgb ->
                                onSelectTextColor((0xFF shl 24) or rgb)
                            }
                        }
                    },
                    singleLine = true,
                    placeholder = { Text("#E6EDF3", fontFamily = MonoFontFamily, fontSize = 12.sp) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("terminal_color_hex_input")
                )
            }
        }

        // Workspace Backup & Restore (.devcontainer + .persist)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                1.dp,
                if (isPublicRepo) AmberGlow.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Codespace Persistence (.persist)",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isPublicRepo) Icons.Filled.Warning else Icons.Filled.Lock,
                            contentDescription = null,
                            tint = if (isPublicRepo) AmberGlow else EmeraldMint,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (isPublicRepo) "Public repo" else "Private repo",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isPublicRepo) AmberGlow else EmeraldMint
                        )
                    }
                }
                Text(
                    text = if (isPublicRepo) {
                        "Public repository: sensitive auth & SSH keys are AES-256 encrypted via CODESPACE_PERSIST_KEY (skipped if key missing)."
                    } else {
                        "Preserves shell, opencode, codex, gemini, claude & gh config safely across rebuilds."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilledTonalButton(
                        onClick = onBackupNow,
                        enabled = isConnected && !uiState.isPersistSyncing,
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        modifier = Modifier
                            .weight(1.1f)
                            .minimumInteractiveComponentSize()
                            .testTag("drawer_persist_backup_button")
                    ) {
                        Icon(Icons.Filled.Backup, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Backup Now",
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = onRestoreNow,
                        enabled = isConnected && !uiState.isPersistSyncing,
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        modifier = Modifier
                            .weight(0.9f)
                            .minimumInteractiveComponentSize()
                            .testTag("drawer_persist_restore_button")
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Restore",
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = onInjectPersistence,
                        enabled = activeSession != null && !uiState.isPersistSyncing,
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        modifier = Modifier
                            .weight(1.15f)
                            .minimumInteractiveComponentSize()
                            .testTag("drawer_persist_inject_button")
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Install / Sync",
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { onSendCommand("cd ${TerminalCommandHelper.shellQuote(uiState.remoteWorkspacePath)}") },
                enabled = isPtyRunning,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier
                    .weight(1.25f)
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_nav_workspaces")
            ) { Text("cd /workspaces", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            FilledTonalButton(
                onClick = { onSendCommand("cd ~") },
                enabled = isPtyRunning,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier
                    .weight(0.8f)
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_nav_home")
            ) { Text("cd ~", maxLines = 1, softWrap = false) }
            FilledTonalButton(
                onClick = { onSendCommand(TerminalCommandHelper.buildCdRootCommand()) },
                enabled = isPtyRunning,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier
                    .weight(0.95f)
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_nav_root")
            ) { Text("cd /root", maxLines = 1, softWrap = false) }
        }

        Text("Run CLI Agents in Codespace", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TerminalCommandHelper.CLI_AGENTS.forEach { agent ->
                val itemWeight = if (agent.id == "opencode") 1.22f else 0.93f
                OutlinedButton(
                    onClick = {
                        onSendCommand(
                            TerminalCommandHelper.buildAgentLaunchCommand(agent.id, uiState.remoteWorkspacePath)
                        )
                    },
                    enabled = isPtyRunning,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(itemWeight)
                        .minimumInteractiveComponentSize()
                        .testTag("drawer_agent_${agent.id}")
                ) {
                    Text(
                        text = agent.displayName,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val allSelected = selectedInstallAgents.size == allAgentIds.size
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Install CLI Agents",
                        style = MaterialTheme.typography.titleSmall
                    )
                    TextButton(
                        onClick = {
                            selectedInstallAgents = if (allSelected) emptySet() else allAgentIds.toSet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("drawer_agents_select_all")
                    ) {
                        Text(if (allSelected) "Clear All" else "Select All")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TerminalCommandHelper.CLI_AGENTS.forEach { agent ->
                        val checked = agent.id in selectedInstallAgents
                        val chipWeight = if (agent.id == "opencode") 1.24f else 0.92f
                        Surface(
                            color = if (checked) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            contentColor = if (checked) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (checked) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                }
                            ),
                            modifier = Modifier
                                .weight(chipWeight)
                                .heightIn(min = 38.dp)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(8.dp))
                                .semantics {
                                    selected = checked
                                    role = Role.Checkbox
                                }
                                .clickable {
                                    selectedInstallAgents = if (checked) {
                                        selectedInstallAgents - agent.id
                                    } else {
                                        selectedInstallAgents + agent.id
                                    }
                                }
                                .testTag("drawer_install_chip_${agent.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (checked) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "${agent.displayName} selected",
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(Modifier.width(2.dp))
                                }
                                Text(
                                    text = agent.displayName,
                                    fontSize = 11.sp,
                                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                val installLabel = when {
                    selectedInstallAgents.isEmpty() -> "Select Agent(s) to Install"
                    selectedInstallAgents.size == allAgentIds.size -> "Install All 4 CLI Agents"
                    selectedInstallAgents.size == 1 -> {
                        val single = TerminalCommandHelper.CLI_AGENTS.first { it.id in selectedInstallAgents }
                        "Install ${single.displayName}"
                    }
                    else -> "Install ${selectedInstallAgents.size} Selected Agents"
                }

                FilledTonalButton(
                    onClick = {
                        val cmd = TerminalCommandHelper.buildAgentsInstallCommand(selectedInstallAgents)
                        if (cmd.isNotBlank()) {
                            onSendCommand(cmd)
                        }
                    },
                    enabled = isPtyRunning && selectedInstallAgents.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("drawer_agent_install_all")
                ) {
                    Text(installLabel, maxLines = 1, softWrap = false)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onCopyBuffer,
                contentPadding = PaddingValues(horizontal = 6.dp),
                modifier = Modifier
                    .weight(1.05f)
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_copy_output_button")
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Copy Output",
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onClear,
                enabled = isPtyRunning,
                contentPadding = PaddingValues(horizontal = 6.dp),
                modifier = Modifier
                    .weight(0.75f)
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_clear_button")
            ) {
                Text(
                    text = "Clear",
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onRestartShell,
                enabled = activeSession != null && !isConnecting,
                contentPadding = PaddingValues(horizontal = 6.dp),
                modifier = Modifier
                    .weight(1.1f)
                    .minimumInteractiveComponentSize()
                    .testTag("drawer_restart_shell_button")
            ) {
                Text(
                    text = if (activeSession?.isConnected == false) "Reconnect" else "Restart Shell",
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
