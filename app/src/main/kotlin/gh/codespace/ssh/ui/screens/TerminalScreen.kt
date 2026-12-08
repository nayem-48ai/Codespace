package gh.codespace.ssh.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gh.codespace.ssh.ssh.TermCell
import gh.codespace.ssh.ssh.TerminalEmulator
import gh.codespace.ssh.ssh.TerminalLineSnapshot
import gh.codespace.ssh.ssh.TerminalSnapshot
import gh.codespace.ssh.ui.theme.AmberGlow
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
    var fontSizeSp by remember { mutableFloatStateOf(11.5f) }
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive by remember { mutableStateOf(false) }
    var shiftActive by remember { mutableStateOf(false) }
    var showDrawer by remember { mutableStateOf(false) }
    var showSessionMenu by remember { mutableStateOf(false) }
    var imeBuffer by remember { mutableStateOf(" ") }
    var keyboardVisible by remember { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val horizontalScrollState = rememberScrollState()
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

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

    LaunchedEffect(snapshot.revision) {
        if (allLines.isNotEmpty()) {
            val targetIdx = (screenStartIndex + snapshot.cursorRow).coerceIn(0, allLines.lastIndex)
            listState.scrollToItem(targetIdx)
        }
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
        ctrlActive = false
        altActive = false
        shiftActive = false
        sendKey(sb.toByteArray())
    }

    fun arrowSeq(letter: Char): ByteArray {
        val prefix = if (snapshot.applicationCursorKeys) "\u001bO" else "\u001b["
        return "$prefix$letter".toByteArray(Charsets.US_ASCII)
    }

    if (showDrawer) {
        ModalBottomSheet(
            onDismissRequest = { showDrawer = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            TerminalDrawerContent(
                uiState = uiState,
                isPtyRunning = isPtyRunning,
                fontSizeSp = fontSizeSp,
                onDecreaseFont = { fontSizeSp = (fontSizeSp - 0.5f).coerceAtLeast(8.5f) },
                onIncreaseFont = { fontSizeSp = (fontSizeSp + 0.5f).coerceAtMost(18f) },
                onSendCommand = { cmd ->
                    viewModel.sendPtyText("$cmd\r")
                    showDrawer = false
                },
                onRestartShell = {
                    viewModel.startPtyShellForActive()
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
                onSwitchCodespaces = {
                    showDrawer = false
                    onOpenCodespaces()
                }
            )
        }
    }

    val topInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val bottomInsets = WindowInsets.ime.union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(topInsets)
            .windowInsetsPadding(bottomInsets)
    ) {
        // Single Ultra-Compact Top Bar (38dp visual height)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 38.dp)
                        .clickable(onClick = onBack)
                        .testTag("terminal_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to Codespaces",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Compact Session Switcher Pill + Dropdown
                Box(modifier = Modifier.weight(1f)) {
                    Surface(
                        onClick = {
                            if (uiState.sessionTabs.isNotEmpty()) showSessionMenu = true
                            else onOpenCodespaces()
                        },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .height(28.dp)
                            .testTag("terminal_session_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            when {
                                isConnecting -> CircularProgressIndicator(
                                    strokeWidth = 1.5.dp,
                                    modifier = Modifier.size(10.dp),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                else -> Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .background(
                                            color = when {
                                                isPtyRunning -> EmeraldMint
                                                activeSession?.isConnected == true -> AmberGlow
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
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
                                fontSize = 11.sp,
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

                Spacer(Modifier.width(6.dp))

                Text(
                    text = "${snapshot.cols}x${snapshot.rows}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                if (activeSession != null && !isPtyRunning && !isConnecting && activeSession.isConnected) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 36.dp, minHeight = 38.dp)
                            .clickable { viewModel.startPtyShellForActive() }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Start shell",
                            tint = EmeraldMint,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 42.dp, minHeight = 38.dp)
                        .clickable { showDrawer = true }
                        .testTag("terminal_drawer_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "Terminal menu",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Hidden IME input catcher so Android soft & hardware keyboards feed raw bytes to PTY
        BasicTextField(
            value = imeBuffer,
            onValueChange = { updated ->
                if (updated.isEmpty()) {
                    sendKey(byteArrayOf(0x7F))
                } else if (updated.length > 1) {
                    val typed = updated.removePrefix(" ")
                    if (typed.isNotEmpty()) {
                        sendPrintable(typed)
                    }
                }
                imeBuffer = " "
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Send
            ),
            keyboardActions = KeyboardActions(
                onSend = { sendKey(byteArrayOf(0x0D)) }
            ),
            cursorBrush = SolidColor(Color.Transparent),
            textStyle = TextStyle(color = Color.Transparent),
            modifier = Modifier
                .size(1.dp)
                .alpha(0f)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) {
                        when (event.key) {
                            Key.Enter, Key.NumPadEnter -> {
                                sendKey(if (event.isAltPressed || altActive) byteArrayOf(0x1B, 0x0D) else byteArrayOf(0x0D))
                                altActive = false
                                true
                            }
                            Key.Backspace -> {
                                sendKey(byteArrayOf(0x7F))
                                true
                            }
                            Key.Tab -> {
                                sendKey(byteArrayOf(0x09))
                                true
                            }
                            Key.Escape -> {
                                sendKey(byteArrayOf(0x1B))
                                true
                            }
                            Key.DirectionUp -> {
                                sendKey(arrowSeq('A'))
                                true
                            }
                            Key.DirectionDown -> {
                                sendKey(arrowSeq('B'))
                                true
                            }
                            Key.DirectionRight -> {
                                sendKey(arrowSeq('C'))
                                true
                            }
                            Key.DirectionLeft -> {
                                sendKey(arrowSeq('D'))
                                true
                            }
                            Key.MoveHome -> {
                                sendKey("\u001b[H".toByteArray())
                                true
                            }
                            Key.MoveEnd -> {
                                sendKey("\u001b[F".toByteArray())
                                true
                            }
                            Key.PageUp -> {
                                sendKey("\u001b[5~".toByteArray())
                                true
                            }
                            Key.PageDown -> {
                                sendKey("\u001b[6~".toByteArray())
                                true
                            }
                            else -> {
                                val u = event.nativeKeyEvent.unicodeChar
                                if (u > 0 && (event.isCtrlPressed || ctrlActive)) {
                                    val ch = u.toChar().uppercaseChar()
                                    if (ch in '@'..'_' || ch in 'A'..'Z') {
                                        sendKey(byteArrayOf((ch.code and 0x1F).toByte()))
                                        ctrlActive = false
                                        return@onPreviewKeyEvent true
                                    }
                                }
                                false
                            }
                        }
                    } else {
                        false
                    }
                }
        )

        // Full-Screen ANSI/VT100 Terminal Viewport
        val termBg = MaterialTheme.colorScheme.background
        val cursorColor = MaterialTheme.colorScheme.primary

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(termBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    focusRequester.requestFocus()
                    keyboardController?.show()
                    keyboardVisible = true
                }
        ) {
            val cellStyle = remember(fontSizeSp) {
                TextStyle(
                    fontFamily = MonoFontFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.24f).sp
                )
            }
            val measured = remember(fontSizeSp) {
                textMeasurer.measure(AnnotatedString("MMMMMMMMMM"), style = cellStyle)
            }
            val charWidthPx = (measured.size.width / 10f).coerceAtLeast(1f)
            val charHeightPx = measured.size.height.toFloat().coerceAtLeast(1f)
            val availWidthPx = with(density) { (maxWidth - 8.dp).toPx() }.coerceAtLeast(charWidthPx * 24)
            val availHeightPx = with(density) { (maxHeight - 6.dp).toPx() }.coerceAtLeast(charHeightPx * 10)

            val targetCols = (availWidthPx / charWidthPx).toInt().coerceIn(32, 220)
            val targetRows = (availHeightPx / charHeightPx).toInt().coerceIn(12, 120)

            LaunchedEffect(targetCols, targetRows, uiState.activeSessionName) {
                viewModel.resizePty(targetCols, targetRows)
            }

            if (activeSession == null || (isConnecting && !isPtyRunning && allLines.all { it.cells.all { c -> c.ch == ' ' } })) {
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
                        if (isConnecting) {
                            CircularProgressIndicator(color = cursorColor)
                            Text(
                                text = activeSession?.statusDetail ?: "Connecting to Codespace...",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Waking container and opening encrypted SSH tunnel...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 3.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalScroll(horizontalScrollState)
                        .testTag("pty_terminal_viewport")
                ) {
                    itemsIndexed(allLines) { lineIndex, line ->
                        val screenRow = lineIndex - screenStartIndex
                        val isCursorRow = snapshot.cursorVisible && screenRow == snapshot.cursorRow
                        val annotated = remember(line, isCursorRow, snapshot.cursorCol, snapshot.revision) {
                            buildTerminalAnnotatedLine(
                                line = line,
                                cursorCol = if (isCursorRow) snapshot.cursorCol else -1,
                                defaultBg = termBg,
                                cursorBg = cursorColor
                            )
                        }
                        Text(
                            text = annotated,
                            style = cellStyle,
                            softWrap = false,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Exact 2-Row Compact Termux Extra-Keys Bar
        TermuxExtraKeysBar(
            ctrlActive = ctrlActive,
            altActive = altActive,
            shiftActive = shiftActive,
            onEsc = { sendKey(byteArrayOf(0x1B)) },
            onDrawer = { showDrawer = true },
            onTab = { sendKey(byteArrayOf(0x09)) },
            onHome = { sendKey("\u001b[H".toByteArray()) },
            onPgUp = { sendKey("\u001b[5~".toByteArray()) },
            onKeyboard = {
                if (keyboardVisible) {
                    keyboardController?.hide()
                    keyboardVisible = false
                } else {
                    focusRequester.requestFocus()
                    keyboardController?.show()
                    keyboardVisible = true
                }
            },
            onUp = { sendKey(arrowSeq('A')) },
            onClearEof = { sendKey(byteArrayOf(0x04, 0x04)) },
            onAltEnter = { sendKey(byteArrayOf(0x1B, 0x0D)) },
            onToggleCtrl = { ctrlActive = !ctrlActive },
            onToggleAlt = { altActive = !altActive },
            onToggleShift = { shiftActive = !shiftActive },
            onEnd = { sendKey("\u001b[F".toByteArray()) },
            onPgDn = { sendKey("\u001b[6~".toByteArray()) },
            onLeft = { sendKey(arrowSeq('D')) },
            onDown = { sendKey(arrowSeq('B')) },
            onRight = { sendKey(arrowSeq('C')) },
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
    onClearEof: () -> Unit,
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
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 3.dp, vertical = 3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                ExtraKeyButton("ESC", onClick = onEsc, modifier = Modifier.weight(1f))
                ExtraKeyButton("DRW", onClick = onDrawer, modifier = Modifier.weight(1f))
                ExtraKeyButton("TAB", onClick = onTab, modifier = Modifier.weight(1f))
                ExtraKeyButton("⇱H", onClick = onHome, modifier = Modifier.weight(1f))
                ExtraKeyButton("Pg▲", onClick = onPgUp, modifier = Modifier.weight(1f))
                ExtraKeyButton("KBD", onClick = onKeyboard, modifier = Modifier.weight(1f))
                ExtraKeyButton("▲", onClick = onUp, modifier = Modifier.weight(1f))
                ExtraKeyButton("🗑", onClick = onClearEof, modifier = Modifier.weight(1f))
                ExtraKeyButton("↵", onClick = onAltEnter, modifier = Modifier.weight(1f))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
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
        shape = RoundedCornerShape(5.dp),
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = modifier.height(32.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontFamily = MonoFontFamily,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TerminalDrawerContent(
    uiState: CodespaceUiState,
    isPtyRunning: Boolean,
    fontSizeSp: Float,
    onDecreaseFont: () -> Unit,
    onIncreaseFont: () -> Unit,
    onSendCommand: (String) -> Unit,
    onRestartShell: () -> Unit,
    onCopyBuffer: () -> Unit,
    onClear: () -> Unit,
    onSwitchCodespaces: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Terminal & Agents", style = MaterialTheme.typography.titleLarge)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Font Size (${String.format("%.1f", fontSizeSp)} sp)",
                style = MaterialTheme.typography.bodyLarge
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDecreaseFont) {
                    Icon(Icons.Filled.Remove, contentDescription = "Decrease font")
                }
                IconButton(onClick = onIncreaseFont) {
                    Icon(Icons.Filled.Add, contentDescription = "Increase font")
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
                enabled = uiState.activeSession?.isConnected == true,
                modifier = Modifier.weight(1f)
            ) {
                Text("Restart Shell")
            }
            FilledTonalButton(onClick = onSwitchCodespaces, modifier = Modifier.weight(1f)) {
                Text("Switch Codespace")
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun buildTerminalAnnotatedLine(
    line: TerminalLineSnapshot,
    cursorCol: Int,
    defaultBg: Color,
    cursorBg: Color
): AnnotatedString {
    val cells = line.cells
    var lastNonBlank = -1
    for (i in cells.indices) {
        val cell = cells[i]
        if (cell.ch != ' ' || cell.bg != TermCell.DEFAULT_BG || cell.inverse || i == cursorCol) {
            lastNonBlank = i
        }
    }
    if (lastNonBlank < 0) return AnnotatedString(" ")

    return buildAnnotatedString {
        var i = 0
        while (i <= lastNonBlank) {
            val cell = cells[i]
            val isCursor = i == cursorCol
            val fgColor = when {
                isCursor -> defaultBg
                cell.inverse -> if (cell.bg == TermCell.DEFAULT_BG) defaultBg else TerminalEmulator.resolveComposeColor(cell.bg)
                cell.dim -> TerminalEmulator.resolveComposeColor(cell.fg).copy(alpha = 0.65f)
                else -> TerminalEmulator.resolveComposeColor(cell.fg)
            }
            val bgColor = when {
                isCursor -> cursorBg
                cell.inverse -> TerminalEmulator.resolveComposeColor(cell.fg)
                cell.bg != TermCell.DEFAULT_BG -> TerminalEmulator.resolveComposeColor(cell.bg)
                else -> Color.Unspecified
            }

            var end = i + 1
            if (!isCursor) {
                while (end <= lastNonBlank && end != cursorCol) {
                    val next = cells[end]
                    if (next.fg != cell.fg || next.bg != cell.bg ||
                        next.bold != cell.bold || next.dim != cell.dim ||
                        next.italic != cell.italic || next.underline != cell.underline ||
                        next.inverse != cell.inverse
                    ) break
                    end++
                }
            }

            val chunk = buildString(end - i) {
                for (k in i until end) append(cells[k].ch)
            }
            pushStyle(
                SpanStyle(
                    color = fgColor,
                    background = bgColor,
                    fontWeight = if (cell.bold) FontWeight.Bold else FontWeight.Normal,
                    fontStyle = if (cell.italic) FontStyle.Italic else FontStyle.Normal,
                    textDecoration = if (cell.underline) TextDecoration.Underline else TextDecoration.None
                )
            )
            append(chunk)
            pop()
            i = end
        }
    }
}
