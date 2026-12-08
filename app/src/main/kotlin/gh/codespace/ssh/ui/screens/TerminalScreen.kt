package gh.codespace.ssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import gh.codespace.ssh.ssh.TerminalSnapshot
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.CodeSurface
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceUiState
import gh.codespace.ssh.viewmodel.CodespaceViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    uiState: CodespaceUiState,
    snapshot: TerminalSnapshot,
    viewModel: CodespaceViewModel,
    onBack: () -> Unit,
    onOpenCodespaces: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var fontSizeSp by remember { mutableFloatStateOf(9.0f) }
    var userAdjustedFont by remember { mutableStateOf(false) }
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive by remember { mutableStateOf(false) }
    var shiftActive by remember { mutableStateOf(false) }
    var showDrawer by remember { mutableStateOf(false) }
    var showSessionMenu by remember { mutableStateOf(false) }
    var showRecreateConfirm by remember { mutableStateOf(false) }
    var terminalInputView by remember { mutableStateOf<TerminalInputView?>(null) }

    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    val activeSession = uiState.activeSession
    val isPtyRunning = activeSession?.isPtyRunning == true
    val isConnecting = activeSession?.isConnecting == true

    val allLines = remember(snapshot.revision, snapshot.isAltScreen) {
        if (snapshot.isAltScreen) {
            snapshot.screen
        } else {
            snapshot.scrollback + snapshot.screen
        }
    }
    val screenStartIndex = if (snapshot.isAltScreen) 0 else snapshot.scrollback.size

    fun clearModifiers() {
        ctrlActive = false
        altActive = false
        shiftActive = false
    }

    fun sendKey(bytes: ByteArray) {
        viewModel.sendPtyBytes(bytes)
    }

    fun sendPrintable(raw: String) {
        if (raw.isEmpty()) return
        val sb = mutableListOf<Byte>()
        for (ch in raw) {
            var c = ch
            if (shiftActive && c in 'a'..'z') {
                c = c.uppercaseChar()
            }
            when {
                ctrlActive -> {
                    val upper = c.uppercaseChar()
                    val code = if (upper in '@'..'_' || upper in 'A'..'Z') {
                        upper.code and 0x1F
                    } else {
                        c.code
                    }
                    sb.add(code.toByte())
                }
                altActive -> {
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
        if (extraShift || shiftActive) mask += 1
        if (extraAlt || altActive) mask += 2
        if (extraCtrl || ctrlActive) mask += 4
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
        } else if (snapshot.applicationCursorKeys) {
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
        val useShift = extraShift || shiftActive
        clearModifiers()
        if (useShift) {
            sendKey("\u001b[Z".toByteArray(Charsets.US_ASCII))
        } else {
            sendKey(byteArrayOf(0x09))
        }
    }

    fun sendMouseEvent(buttonCode: Int, col1Based: Int, row1Based: Int, release: Boolean) {
        if (!snapshot.mouseTrackingEnabled || !isPtyRunning) return
        val suffix = if (release) 'm' else 'M'
        val seq = if (snapshot.mouseSgrMode) {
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
                cols = snapshot.cols,
                onDecreaseFont = {
                    userAdjustedFont = true
                    fontSizeSp = (fontSizeSp - 0.5f).coerceAtLeast(6.5f)
                },
                onIncreaseFont = {
                    userAdjustedFont = true
                    fontSizeSp = (fontSizeSp + 0.5f).coerceAtMost(18.0f)
                },
                onAutoFit = {
                    userAdjustedFont = false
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
                    viewModel.startPtyShellForActive()
                    showDrawer = false
                },
                onSwitchCodespaces = {
                    showDrawer = false
                    onOpenCodespaces()
                },
                onRestartContainer = {
                    showDrawer = false
                    viewModel.restartCodespaceAndConnect()
                },
                onRecreateContainer = {
                    showDrawer = false
                    showRecreateConfirm = true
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
                    Text(
                        text = when {
                            activeSession != null && snapshot.windowTitle.isNotBlank() && isPtyRunning ->
                                "${activeSession.repoShortName} • ${snapshot.windowTitle}"
                            activeSession != null ->
                                "${activeSession.remoteUsername}@${activeSession.repoShortName}"
                            else -> "Select Codespace"
                        },
                        fontFamily = MonoFontFamily,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
                                                color = if (tab.isPtyRunning) EmeraldMint else AmberGlow,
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

            Text(
                text = "${snapshot.cols}x${snapshot.rows}",
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                modifier = Modifier.padding(horizontal = 4.dp)
            )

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
                }
            },
            update = { view ->
                terminalInputView = view
                view.onSendBytes = { sendKey(it) }
                view.onSendPrintable = { sendPrintable(it) }
                view.onPasteText = { viewModel.pasteToPty(it) }
                view.onClipboardPaste = { viewModel.pasteFromClipboard() }
                view.onSendTab = { sendTab(it) }
                view.onSendArrow = { letter, s, a, c -> sendArrow(letter, s, a, c) }
                view.onSendCursorOrTilde = { num, letter, s, a, c -> sendTildeOrCursorKey(num, letter, s, a, c) }
                view.hasActiveModifiers = { ctrlActive || altActive || shiftActive }
                view.isCtrlActive = { ctrlActive }
                view.isAltActive = { altActive }
                view.onConsumeModifiers = { clearModifiers() }
            },
            modifier = Modifier
                .size(1.dp)
                .alpha(0f)
        )

        // Full-Bleed Terminal Canvas Viewport
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (activeSession == null || (isConnecting && !isPtyRunning && allLines.all { it.cells.all { c -> c.isBlankSpace() } })) {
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
                        if (isConnecting && activeSession != null) {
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
                        } else if (activeSession != null && !isConnecting && !isPtyRunning && !activeSession.isConnected) {
                            Text(
                                text = "${activeSession.repoShortName} (${activeSession.statusDetail})",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.titleMedium
                            )
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.startPtyShellForActive() },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Retry Connection")
                                }
                                FilledTonalButton(
                                    onClick = { viewModel.forceProbeSshNow(activeSession.codespaceName) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Probe SSH")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.restartCodespaceAndConnect(activeSession.codespaceName) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Restart")
                                }
                                OutlinedButton(
                                    onClick = { showRecreateConfirm = true },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Recreate")
                                }
                                TextButton(
                                    onClick = onOpenCodespaces,
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Codespaces")
                                }
                            }
                        } else {
                            Text("No Codespace Connected", style = MaterialTheme.typography.titleMedium)
                            Button(
                                onClick = onOpenCodespaces,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Select Codespace")
                            }
                        }
                    }
                }
            } else {
                TerminalViewport(
                    snapshot = snapshot,
                    allLines = allLines,
                    screenStartIndex = screenStartIndex,
                    isPtyRunning = isPtyRunning,
                    fontSizeSp = fontSizeSp,
                    userAdjustedFont = userAdjustedFont,
                    onFontSizeChange = { updated, fromUser ->
                        fontSizeSp = updated
                        if (fromUser) userAdjustedFont = true
                    },
                    onGridSizeChanged = { cols, rows, wPx, hPx ->
                        viewModel.resizePty(
                            cols = cols,
                            rows = rows,
                            widthPx = wPx,
                            heightPx = hPx,
                            forceSync = isPtyRunning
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
            ctrlActive = ctrlActive,
            altActive = altActive,
            shiftActive = shiftActive,
            onEsc = {
                clearModifiers()
                sendKey(byteArrayOf(0x1B))
            },
            onDrawer = { showDrawer = true },
            onTab = { sendTab(extraShift = false) },
            onHome = { sendTildeOrCursorKey(null, 'H') },
            onPgUp = { sendTildeOrCursorKey(5, ' ') },
            onKeyboard = {
                if (isImeVisible) {
                    terminalInputView?.hideSoftKeyboard()
                } else {
                    terminalInputView?.focusAndShowKeyboard()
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
            onToggleCtrl = { ctrlActive = !ctrlActive },
            onToggleAlt = { altActive = !altActive },
            onToggleShift = { shiftActive = !shiftActive },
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

@Composable
private fun TerminalDrawerContent(
    uiState: CodespaceUiState,
    isPtyRunning: Boolean,
    isConnecting: Boolean,
    fontSizeSp: Float,
    cols: Int,
    onDecreaseFont: () -> Unit,
    onIncreaseFont: () -> Unit,
    onAutoFit: () -> Unit,
    onInjectPersistence: () -> Unit,
    onBackupNow: () -> Unit,
    onRestoreNow: () -> Unit,
    onSendCommand: (String) -> Unit,
    onCopyBuffer: () -> Unit,
    onClear: () -> Unit,
    onRestartShell: () -> Unit,
    onSwitchCodespaces: () -> Unit,
    onRestartContainer: () -> Unit,
    onRecreateContainer: () -> Unit
) {
    val activeSession = uiState.activeSession
    val activeCs = uiState.codespaces.firstOrNull { it.name == uiState.activeSessionName }
    val isPublicRepo = activeCs?.repoPrivate == false
    val isConnected = activeSession?.isConnected == true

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
                    Text("Auto")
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onBackupNow,
                        enabled = isConnected && !uiState.isPersistSyncing,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("drawer_persist_backup_button")
                    ) {
                        Icon(Icons.Filled.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Backup Now", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onRestoreNow,
                        enabled = isConnected && !uiState.isPersistSyncing,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("drawer_persist_restore_button")
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Restore", maxLines = 1)
                    }
                }
                OutlinedButton(
                    onClick = onInjectPersistence,
                    enabled = activeSession != null && !uiState.isPersistSyncing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("drawer_persist_inject_button")
                ) {
                    Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Install / Sync .devcontainer Scripts")
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { onSendCommand("cd ${uiState.remoteWorkspacePath}") },
                enabled = isPtyRunning,
                modifier = Modifier.weight(1f)
            ) { Text("cd /workspaces") }
            FilledTonalButton(
                onClick = { onSendCommand("cd ~") },
                enabled = isPtyRunning,
                modifier = Modifier.weight(1f)
            ) { Text("cd ~") }
        }

        Text("Run CLI Agents in Codespace", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onSendCommand("opencode") },
                enabled = isPtyRunning,
                modifier = Modifier.weight(1f)
            ) { Text("opencode") }
            OutlinedButton(
                onClick = { onSendCommand("gemini") },
                enabled = isPtyRunning,
                modifier = Modifier.weight(1f)
            ) { Text("gemini") }
            OutlinedButton(
                onClick = { onSendCommand("codex") },
                enabled = isPtyRunning,
                modifier = Modifier.weight(1f)
            ) { Text("codex") }
        }

        FilledTonalButton(
            onClick = {
                onSendCommand("npm i -g opencode-ai @google/gemini-cli @openai/codex")
            },
            enabled = isPtyRunning,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Install CLI Agents Inside Codespace")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCopyBuffer, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy Output")
            }
            OutlinedButton(onClick = onClear, enabled = isPtyRunning, modifier = Modifier.weight(1f)) {
                Text("Clear (Ctrl+L)")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onRestartShell,
                enabled = activeSession != null && !isConnecting,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drawer_restart_shell_button")
            ) {
                Text(
                    if (activeSession?.isConnected == false) "Reconnect Shell"
                    else "Restart Shell"
                )
            }
            FilledTonalButton(
                onClick = onSwitchCodespaces,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drawer_switch_codespace_button")
            ) {
                Text("Switch Codespace")
            }
        }
        if (activeSession != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onRestartContainer,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Restart Container", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onRecreateContainer,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Recreate", maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
