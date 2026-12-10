package gh.codespace.ssh.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import gh.codespace.ssh.data.CodeEditorState
import gh.codespace.ssh.ui.theme.AmberGlow
import gh.codespace.ssh.ui.theme.CodeSurface
import gh.codespace.ssh.ui.theme.EmeraldMint
import gh.codespace.ssh.ui.theme.MonoFontFamily

@Composable
fun RemoteCodeEditorDialog(
    editorState: CodeEditorState,
    onContentChange: (String) -> Unit,
    onToggleWrap: () -> Unit,
    onSave: () -> Unit,
    onOpenExternally: (() -> Unit)?,
    onClose: () -> Unit
) {
    var fontSizeSp by remember { mutableFloatStateOf(13f) }
    var showDiscardDialog by remember { mutableStateOf(false) }

    // Track cursor/selection locally while staying synced with state.content
    var fieldValue by remember(editorState.remotePath, editorState.initialContent) {
        mutableStateOf(
            TextFieldValue(
                text = editorState.content,
                selection = TextRange(0)
            )
        )
    }
    if (fieldValue.text != editorState.content) {
        val clampedCursor = fieldValue.selection.start.coerceIn(0, editorState.content.length)
        fieldValue = TextFieldValue(
            text = editorState.content,
            selection = TextRange(clampedCursor)
        )
    }

    fun requestClose() {
        if (editorState.isDirty && !editorState.isLoading) {
            showDiscardDialog = true
        } else {
            onClose()
        }
    }

    fun insertSymbol(snippet: String) {
        val text = fieldValue.text
        val start = fieldValue.selection.min.coerceIn(0, text.length)
        val end = fieldValue.selection.max.coerceIn(0, text.length)
        val updated = buildString {
            append(text.substring(0, start))
            append(snippet)
            append(text.substring(end))
        }
        val nextCursor = (start + snippet.length).coerceIn(0, updated.length)
        fieldValue = TextFieldValue(text = updated, selection = TextRange(nextCursor))
        onContentChange(updated)
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard Unsaved Changes?") },
            text = {
                Text("${editorState.fileName} has unsaved edits. Leave without saving?")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showDiscardDialog = false
                        onClose()
                    }
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text("Keep Editing") }
            }
        )
    }

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BackHandler { requestClose() }

        Surface(
            color = CodeSurface,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Editor Header Bar
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(
                            onClick = { requestClose() },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("code_editor_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Close editor",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = buildString {
                                        append(editorState.fileName)
                                        if (editorState.isDirty && !editorState.isLoading) append(" *")
                                    },
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (editorState.isDirty) AmberGlow else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(999.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                                ) {
                                    Text(
                                        text = editorState.languageLabel,
                                        fontFamily = MonoFontFamily,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                text = editorState.remotePath,
                                fontFamily = MonoFontFamily,
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = onToggleWrap,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("code_editor_wrap_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.WrapText,
                                contentDescription = if (editorState.wordWrap) "Disable word wrap" else "Enable word wrap",
                                tint = if (editorState.wordWrap) EmeraldMint else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        Button(
                            onClick = onSave,
                            enabled = !editorState.isLoading && !editorState.isSaving && editorState.isDirty,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("code_editor_save_button")
                        ) {
                            if (editorState.isSaving) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Save,
                                    contentDescription = "Save file",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (editorState.isSaving) "Saving" else "Save",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Error Banner (e.g., permission issue or unexpected binary payload)
                if (editorState.errorMessage != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = editorState.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            if (onOpenExternally != null && !editorState.isNewFile) {
                                OutlinedButton(
                                    onClick = onOpenExternally,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Open Externally", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                // Editor Body
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(CodeSurface)
                ) {
                    if (editorState.isLoading) {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                            Text(
                                text = "Loading ${editorState.fileName}...",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val verticalScroll = rememberScrollState()
                        val horizontalScroll = rememberScrollState()
                        val lineHeightSp = (fontSizeSp * 1.45f).sp
                        val codeStyle = TextStyle(
                            fontFamily = MonoFontFamily,
                            fontSize = fontSizeSp.sp,
                            lineHeight = lineHeightSp,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        val lineCount = editorState.lineCount
                        val lineNumbersText = remember(lineCount) {
                            (1..lineCount).joinToString("\n")
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(verticalScroll)
                        ) {
                            // Line Number Gutter (aligned 1:1 vertically when wrap is off)
                            if (!editorState.wordWrap) {
                                val dividerColor = MaterialTheme.colorScheme.outline
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier
                                        .widthIn(min = 42.dp)
                                        .drawBehind {
                                            drawLine(
                                                color = dividerColor,
                                                start = Offset(size.width - 1f, 0f),
                                                end = Offset(size.width - 1f, size.height),
                                                strokeWidth = 1.dp.toPx()
                                            )
                                        }
                                ) {
                                    Text(
                                        text = lineNumbersText,
                                        fontFamily = MonoFontFamily,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = lineHeightSp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                                    )
                                }
                            }

                            val codeFieldModifier = Modifier
                                .weight(1f)
                                .then(
                                    if (editorState.wordWrap) Modifier.fillMaxWidth()
                                    else Modifier.horizontalScroll(horizontalScroll)
                                )
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                                .testTag("code_editor_text_field")

                            BasicTextField(
                                value = fieldValue,
                                onValueChange = { next ->
                                    fieldValue = next
                                    if (next.text != editorState.content) {
                                        onContentChange(next.text)
                                    }
                                },
                                textStyle = codeStyle,
                                cursorBrush = SolidColor(EmeraldMint),
                                decorationBox = { innerTextField ->
                                    Box(modifier = Modifier.fillMaxWidth()) {
                                        if (fieldValue.text.isEmpty()) {
                                            Text(
                                                text = "// Start typing ${editorState.fileName}...",
                                                style = codeStyle.copy(
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                                )
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                                modifier = codeFieldModifier
                            )
                        }
                    }
                }

                // Bottom Symbol Bar + Status & Font Size Strip
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            EditorSymbolChip("Tab", enabled = !editorState.isLoading) { insertSymbol("  ") }
                            listOf("{", "}", "(", ")", "[", "]", "<", ">", "/", "\"", "'", "=", ";", ":", "$", "#").forEach { sym ->
                                EditorSymbolChip(sym, enabled = !editorState.isLoading) { insertSymbol(sym) }
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Ln ${editorState.lineCount} • ${editorState.content.length} chars • UTF-8",
                                fontFamily = MonoFontFamily,
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                IconButton(
                                    onClick = { fontSizeSp = (fontSizeSp - 1f).coerceAtLeast(10f) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Remove,
                                        contentDescription = "Decrease editor font size",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = "${fontSizeSp.toInt()}sp",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                IconButton(
                                    onClick = { fontSizeSp = (fontSizeSp + 1f).coerceAtMost(20f) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Add,
                                        contentDescription = "Increase editor font size",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorSymbolChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.height(34.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Text(
                text = label,
                fontFamily = MonoFontFamily,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
