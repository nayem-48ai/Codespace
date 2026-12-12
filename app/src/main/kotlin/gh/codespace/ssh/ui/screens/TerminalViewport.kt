package gh.codespace.ssh.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import gh.codespace.ssh.R
import gh.codespace.ssh.ssh.TermCell
import gh.codespace.ssh.ssh.TerminalEmulator
import gh.codespace.ssh.ssh.TerminalSnapshot
import gh.codespace.ssh.ui.theme.CodeSurface
import gh.codespace.ssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.ceil
import kotlin.math.roundToInt

private data class GridSelection(
    val startRow: Int,
    val startCol: Int,
    val endRow: Int,
    val endCol: Int
) {
    fun normalized(): GridSelection {
        return if (startRow < endRow || (startRow == endRow && startCol <= endCol)) {
            this
        } else {
            GridSelection(endRow, endCol, startRow, startCol)
        }
    }
}

@Composable
fun TerminalViewport(
    snapshotState: State<TerminalSnapshot>,
    isPtyRunning: Boolean,
    fontSizeSp: Float,
    userAdjustedFont: Boolean,
    defaultFgColor: Color,
    onFontSizeChange: (newSize: Float, fromUser: Boolean) -> Unit,
    onGridSizeChanged: (cols: Int, rows: Int, widthPx: Int, heightPx: Int, forceSync: Boolean) -> Unit,
    onTapShowKeyboard: () -> Unit,
    onMouseEvent: (buttonCode: Int, col1Based: Int, row1Based: Int, release: Boolean) -> Unit,
    onCopyText: (String) -> Unit,
    onPasteFromClipboard: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current

    val baseTypeface = remember(context) {
        ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
    }
    val boldTypeface = remember(baseTypeface) { Typeface.create(baseTypeface, Typeface.BOLD) }
    val italicTypeface = remember(baseTypeface) { Typeface.create(baseTypeface, Typeface.ITALIC) }
    val boldItalicTypeface = remember(baseTypeface) { Typeface.create(baseTypeface, Typeface.BOLD_ITALIC) }

    val textPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
        }
    }
    val bgPaint = remember { Paint() }
    val metricPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true } }

    // Pre-allocated scratch buffers so Canvas draws with zero per-frame allocations
    val asciiCharBuf = remember { CharArray(260) }
    val glyphCharBuf = remember { CharArray(2) }

    val termBgColor = CodeSurface
    val cursorColor = MaterialTheme.colorScheme.primary
    val selectionFillArgb = MaterialTheme.colorScheme.primary.copy(alpha = 0.34f).toArgb()
    val scrollbarArgb = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f).toArgb()
    val termBgArgb = termBgColor.toArgb()
    val defaultFgArgb = defaultFgColor.toArgb()
    val cursorBgArgb = cursorColor.toArgb()

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var scrollFromBottomRows by remember { mutableFloatStateOf(0f) }
    var selection by remember { mutableStateOf<GridSelection?>(null) }
    var showZoomPill by remember { mutableStateOf(false) }
    var hasSyncedInitialGrid by remember { mutableStateOf(false) }
    var lastPtyRunningForGrid by remember { mutableStateOf(isPtyRunning) }

    BackHandler(enabled = selection != null) {
        selection = null
    }

    LaunchedEffect(snapshotState) {
        snapshotFlow { snapshotState.value.isAltScreen }
            .distinctUntilChanged()
            .collect { isAlt ->
                if (isAlt) {
                    scrollFromBottomRows = 0f
                }
            }
    }

    LaunchedEffect(showZoomPill, fontSizeSp) {
        if (showZoomPill) {
            delay(1200L)
            showZoomPill = false
        }
    }

    val padHorizPx = with(density) { 4.dp.toPx() }
    val padVertPx = with(density) { 4.dp.toPx() }
    val padLeftPx = padHorizPx * 0.5f
    val padTopPx = padVertPx * 0.5f
    val scrollbarThumbWidthPx = with(density) { 3.dp.toPx() }
    val scrollbarRightInsetPx = with(density) { 2.dp.toPx() }
    val scrollbarMinHeightPx = with(density) { 24.dp.toPx() }

    val availWidthPx = if (viewportSize.width > 0) {
        (viewportSize.width.toFloat() - padHorizPx).coerceAtLeast(120f)
    } else {
        0f
    }
    val availHeightPx = if (viewportSize.height > 0) {
        (viewportSize.height.toFloat() - padVertPx).coerceAtLeast(80f)
    } else {
        0f
    }

    val unitWidthPx = remember(baseTypeface, density) {
        metricPaint.typeface = baseTypeface
        metricPaint.textSize = with(density) { 1.sp.toPx() }
        (metricPaint.measureText("MMMMMMMMMM") / 10f).coerceAtLeast(0.5f)
    }

    LaunchedEffect(availWidthPx, userAdjustedFont) {
        if (availWidthPx > 0f && !userAdjustedFont) {
            val targetAutoSp = (availWidthPx / (82f * unitWidthPx)).coerceIn(7.0f, 10.5f)
            if (kotlin.math.abs(targetAutoSp - fontSizeSp) > 0.15f) {
                onFontSizeChange(targetAutoSp, false)
            }
        }
    }

    val textSizePx = with(density) { fontSizeSp.sp.toPx() }
    val (charWidthPx, rowHeightPx, baselineOffsetPx) = remember(fontSizeSp, baseTypeface, density) {
        metricPaint.typeface = baseTypeface
        metricPaint.textSize = textSizePx
        val cw = (metricPaint.measureText("MMMMMMMMMM") / 10f).coerceAtLeast(2f)
        val fm = metricPaint.fontMetrics
        val rh = ceil((fm.descent - fm.ascent).toDouble()).toFloat().coerceAtLeast(4f)
        Triple(cw, rh, -fm.ascent)
    }

    val targetCols = if (availWidthPx > 0f) (availWidthPx / charWidthPx).toInt().coerceIn(32, 240) else 84
    val targetRows = if (availHeightPx > 0f) (availHeightPx / rowHeightPx).toInt().coerceIn(10, 140) else 34

    // Debounce PTY window-change events during keyboard/IME slide animations so nano & TUIs
    // don't receive SIGWINCH storms per transition while still applying initial/PTY-start instantly.
    LaunchedEffect(targetCols, targetRows, isPtyRunning) {
        if (availWidthPx <= 0f || availHeightPx <= 0f) return@LaunchedEffect
        val ptyJustStarted = isPtyRunning && !lastPtyRunningForGrid
        lastPtyRunningForGrid = isPtyRunning
        if (hasSyncedInitialGrid && !ptyJustStarted) {
            delay(160L)
        }
        hasSyncedInitialGrid = true
        onGridSizeChanged(targetCols, targetRows, availWidthPx.toInt(), availHeightPx.toInt(), ptyJustStarted)
    }

    // Keep fresh state references for pointerInput(Unit) so gesture detectors NEVER tear down/restart on keyboard or output updates
    val latestIsPtyRunning by rememberUpdatedState(isPtyRunning)
    val latestFontSizeSp by rememberUpdatedState(fontSizeSp)
    val latestOnFontSizeChange by rememberUpdatedState(onFontSizeChange)
    val latestOnGridTapKeyboard by rememberUpdatedState(onTapShowKeyboard)
    val latestOnMouseEvent by rememberUpdatedState(onMouseEvent)
    val latestCharWidthPx by rememberUpdatedState(charWidthPx)
    val latestRowHeightPx by rememberUpdatedState(rowHeightPx)
    val latestTargetRows by rememberUpdatedState(targetRows)
    val latestSelection by rememberUpdatedState(selection)

    fun offsetToGrid(xPx: Float, yPx: Float): Pair<Int, Int> {
        val snap = snapshotState.value
        val lineCount = snap.totalLineCount
        val (topLine, _, _) = computeViewportWindow(snap, latestTargetRows, scrollFromBottomRows)
        val col = ((xPx - padLeftPx) / latestCharWidthPx).toInt().coerceIn(0, (snap.cols - 1).coerceAtLeast(0))
        val visRow = ((yPx - padTopPx) / latestRowHeightPx).toInt().coerceIn(0, (latestTargetRows - 1).coerceAtLeast(0))
        val lineIdx = (topLine + visRow).coerceIn(0, (lineCount - 1).coerceAtLeast(0))
        return lineIdx to col
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(termBgColor)
            .onSizeChanged { newSize ->
                if (newSize != viewportSize) {
                    viewportSize = newSize
                }
            }
            // Two-finger pinch-to-zoom
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            val zoom = event.calculateZoom()
                            if (zoom != 1f) {
                                val updated = (latestFontSizeSp * zoom).coerceIn(6.5f, 18.0f)
                                latestOnFontSizeChange(updated, true)
                                showZoomPill = true
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            // Tap (SGR mouse click or keyboard toggle) + Direct Long-Press Selection
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset ->
                        if (latestSelection != null) {
                            selection = null
                            return@detectTapGestures
                        }
                        val snap = snapshotState.value
                        if (snap.mouseTrackingEnabled && latestIsPtyRunning) {
                            val col = ((offset.x - padLeftPx) / latestCharWidthPx).toInt()
                                .coerceIn(0, snap.cols - 1) + 1
                            val row = ((offset.y - padTopPx) / latestRowHeightPx).toInt()
                                .coerceIn(0, snap.rows - 1) + 1
                            latestOnMouseEvent(0, col, row, false)
                            latestOnMouseEvent(0, col, row, true)
                        } else {
                            latestOnGridTapKeyboard()
                        }
                    },
                    onLongPress = { offset ->
                        val snap = snapshotState.value
                        if (snap.totalLineCount == 0) return@detectTapGestures
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val (lineIdx, col) = offsetToGrid(offset.x, offset.y)
                        val line = snap.lineAt(lineIdx)
                        val (wStart, wEnd) = if (line != null) {
                            TerminalEmulator.findWordBounds(line, col)
                        } else {
                            col to col
                        }
                        selection = GridSelection(lineIdx, wStart, lineIdx, wEnd)
                    }
                )
            }
            // Vertical drag: either scrollback swipe OR SGR mouse wheel in alt-screen TUIs
            .pointerInput(Unit) {
                var dragAccumPx = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragAccumPx = 0f },
                    onVerticalDrag = { change, dragAmount ->
                        if (latestSelection != null) return@detectVerticalDragGestures
                        change.consume()
                        val snap = snapshotState.value
                        val rh = latestRowHeightPx
                        val wheelStepPx = (rh * 1.4f).coerceAtLeast(10f)
                        if (snap.mouseTrackingEnabled && snap.isAltScreen && latestIsPtyRunning) {
                            dragAccumPx += dragAmount
                            val col = ((change.position.x - padLeftPx) / latestCharWidthPx).toInt()
                                .coerceIn(0, snap.cols - 1) + 1
                            val row = ((change.position.y - padTopPx) / rh).toInt()
                                .coerceIn(0, snap.rows - 1) + 1
                            while (dragAccumPx >= wheelStepPx) {
                                latestOnMouseEvent(64, col, row, false)
                                dragAccumPx -= wheelStepPx
                            }
                            while (dragAccumPx <= -wheelStepPx) {
                                latestOnMouseEvent(65, col, row, false)
                                dragAccumPx += wheelStepPx
                            }
                        } else if (!snap.isAltScreen) {
                            val (_, maxScroll, _) = computeViewportWindow(snap, latestTargetRows, scrollFromBottomRows)
                            scrollFromBottomRows = (scrollFromBottomRows + (dragAmount / rh))
                                .coerceIn(0f, maxScroll)
                        }
                    }
                )
            }
    ) {
        val normSel = remember(selection) { selection?.normalized() }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .testTag("pty_terminal_viewport")
        ) {
            val drawSnap = snapshotState.value
            val lineTotal = drawSnap.totalLineCount
            val drawHeightAvail = (size.height - padVertPx).coerceAtLeast(80f)
            val drawRows = (drawHeightAvail / rowHeightPx).toInt().coerceIn(10, 140)
            val (drawTopLine, drawMaxScroll, drawClampedScroll) = computeViewportWindow(
                snap = drawSnap,
                drawRows = drawRows,
                scrollFromBottom = scrollFromBottomRows
            )
            val drawScreenStart = if (drawSnap.isAltScreen) 0 else drawSnap.scrollback.size

            drawIntoCanvas { canvas ->
                val nativeCanvas = canvas.nativeCanvas
                textPaint.textSize = textSizePx
                var currentTypefaceStyle = -1
                var currentUnderline = false
                textPaint.isUnderlineText = false

                for (visRow in 0 until drawRows) {
                    val lineIndex = drawTopLine + visRow
                    val line = drawSnap.lineAt(lineIndex) ?: break
                    val cells = line.cells
                    val screenRow = lineIndex - drawScreenStart
                    val isCursorRow = drawSnap.cursorVisible && screenRow == drawSnap.cursorRow
                    val rowTopY = padTopPx + visRow * rowHeightPx
                    val rowBottomY = rowTopY + rowHeightPx
                    val baselineY = rowTopY + baselineOffsetPx

                    // 1. Backgrounds, Selection, and Cursor
                    val colCount = cells.size
                    val rowHasSelection = normSel != null &&
                        lineIndex >= normSel.startRow &&
                        lineIndex <= normSel.endRow
                    for (c in 0 until colCount) {
                        val cell = cells[c]
                        val isCursor = isCursorRow && c == drawSnap.cursorCol
                        val isSelected = rowHasSelection && isCellSelected(lineIndex, c, normSel!!)

                        val bgArgb = when {
                            isSelected -> selectionFillArgb
                            isCursor -> cursorBgArgb
                            cell.inverse -> if (cell.fg == TermCell.DEFAULT_FG) defaultFgArgb else cell.fg
                            cell.bg != TermCell.DEFAULT_BG -> cell.bg
                            else -> 0
                        }
                        if (bgArgb != 0) {
                            bgPaint.color = bgArgb
                            val left = padLeftPx + c * charWidthPx
                            nativeCanvas.drawRect(left, rowTopY, left + charWidthPx + 0.5f, rowBottomY + 0.5f, bgPaint)
                        }
                    }

                    // 2. Glyphs & Pixel-Exact Geometric Block Elements (U+2580..U+259F)
                    var c = 0
                    while (c < colCount) {
                        val cell = cells[c]
                        val isCursor = isCursorRow && c == drawSnap.cursorCol
                        val cp = cell.codePoint
                        val fgArgb = resolveCellForeground(cell, isCursor, termBgArgb, defaultFgArgb)

                        if (cp in 0x2580..0x259F) {
                            bgPaint.color = fgArgb
                            drawBlockElement(
                                canvas = nativeCanvas,
                                paint = bgPaint,
                                cp = cp,
                                left = padLeftPx + c * charWidthPx,
                                top = rowTopY,
                                width = charWidthPx,
                                height = rowHeightPx
                            )
                            c++
                            continue
                        }

                        if (cell.isBlankSpace() && !cell.underline) {
                            c++
                            continue
                        }

                        val desiredStyle = (if (cell.bold) 1 else 0) or (if (cell.italic) 2 else 0)
                        if (desiredStyle != currentTypefaceStyle) {
                            currentTypefaceStyle = desiredStyle
                            textPaint.typeface = when (desiredStyle) {
                                3 -> boldItalicTypeface
                                1 -> boldTypeface
                                2 -> italicTypeface
                                else -> baseTypeface
                            }
                        }
                        if (cell.underline != currentUnderline) {
                            currentUnderline = cell.underline
                            textPaint.isUnderlineText = currentUnderline
                        }
                        textPaint.color = fgArgb

                        if (cp in 0x20..0x7E) {
                            var asciiLen = 0
                            val startCol = c
                            while (c < colCount && asciiLen < asciiCharBuf.size) {
                                val next = cells[c]
                                val nextCursor = isCursorRow && c == drawSnap.cursorCol
                                if (next.codePoint !in 0x20..0x7E ||
                                    nextCursor != isCursor ||
                                    next.fg != cell.fg || next.bg != cell.bg ||
                                    next.bold != cell.bold || next.dim != cell.dim ||
                                    next.italic != cell.italic || next.underline != cell.underline ||
                                    next.inverse != cell.inverse
                                ) break
                                asciiCharBuf[asciiLen++] = next.codePoint.toChar()
                                c++
                            }
                            nativeCanvas.drawText(
                                asciiCharBuf,
                                0,
                                asciiLen,
                                padLeftPx + startCol * charWidthPx,
                                baselineY,
                                textPaint
                            )
                        } else {
                            val charCount = if (cp <= 0xFFFF) {
                                glyphCharBuf[0] = cp.toChar()
                                1
                            } else {
                                Character.toChars(cp, glyphCharBuf, 0)
                            }
                            nativeCanvas.drawText(
                                glyphCharBuf,
                                0,
                                charCount,
                                padLeftPx + c * charWidthPx,
                                baselineY,
                                textPaint
                            )
                            c++
                        }
                    }
                }

                // Subtle Termux-style scrollback thumb when scrolled above live bottom
                if (!drawSnap.isAltScreen && drawMaxScroll > 0f && drawClampedScroll > 0.25f) {
                    val total = lineTotal.coerceAtLeast(drawRows)
                    val trackHeight = drawHeightAvail
                    val thumbHeight = ((drawRows.toFloat() / total.toFloat()) * trackHeight)
                        .coerceIn(scrollbarMinHeightPx, trackHeight * 0.7f)
                    val scrollFrac = 1f - (drawClampedScroll / drawMaxScroll).coerceIn(0f, 1f)
                    val thumbTop = padTopPx + scrollFrac * (trackHeight - thumbHeight)
                    val thumbRight = size.width - scrollbarRightInsetPx
                    bgPaint.color = scrollbarArgb
                    nativeCanvas.drawRoundRect(
                        thumbRight - scrollbarThumbWidthPx,
                        thumbTop,
                        thumbRight,
                        thumbTop + thumbHeight,
                        scrollbarThumbWidthPx * 0.5f,
                        scrollbarThumbWidthPx * 0.5f,
                        bgPaint
                    )
                }
            }
        }

        // Draggable Termux-Style Selection Handles + Floating Copy / Paste / Select All Pill
        val rawSel = selection
        if (rawSel != null && normSel != null) {
            val selSnap = snapshotState.value
            val (selTopLineIndex, _, _) = computeViewportWindow(selSnap, targetRows, scrollFromBottomRows)
            val rawStartVisRow = rawSel.startRow - selTopLineIndex
            val rawEndVisRow = rawSel.endRow - selTopLineIndex
            val startVisRow = normSel.startRow - selTopLineIndex
            val endVisRow = normSel.endRow - selTopLineIndex

            val startHandleX = padLeftPx + rawSel.startCol * charWidthPx
            val startHandleY = padTopPx + (rawStartVisRow + 1) * rowHeightPx
            val endHandleX = padLeftPx + (rawSel.endCol + 1) * charWidthPx
            val endHandleY = padTopPx + (rawEndVisRow + 1) * rowHeightPx

            val handleTouchPx = with(density) { 44.dp.roundToPx() }
            val halfTouch = handleTouchPx / 2

            if (rawStartVisRow in -1..targetRows) {
                SelectionHandle(
                    isStart = true,
                    modifier = Modifier
                        .offset { IntOffset((startHandleX - halfTouch).roundToInt(), (startHandleY - halfTouch / 2).roundToInt()) }
                        .size(44.dp)
                        .pointerInput(Unit) {
                            var dragX = 0f
                            var dragY = 0f
                            detectDragGestures(
                                onDragStart = {
                                    val (dragTop, _, _) = computeViewportWindow(snapshotState.value, latestTargetRows, scrollFromBottomRows)
                                    dragX = padLeftPx + (latestSelection?.startCol ?: 0) * latestCharWidthPx + latestCharWidthPx * 0.5f
                                    dragY = padTopPx + ((latestSelection?.startRow ?: 0) - dragTop) * latestRowHeightPx + latestRowHeightPx * 0.5f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragX += dragAmount.x
                                    dragY += dragAmount.y
                                    val (r, col) = offsetToGrid(dragX, dragY)
                                    selection = selection?.copy(startRow = r, startCol = col)
                                }
                            )
                        }
                )
            }

            if (rawEndVisRow in -1..targetRows) {
                SelectionHandle(
                    isStart = false,
                    modifier = Modifier
                        .offset { IntOffset((endHandleX - halfTouch).roundToInt(), (endHandleY - halfTouch / 2).roundToInt()) }
                        .size(44.dp)
                        .pointerInput(Unit) {
                            var dragX = 0f
                            var dragY = 0f
                            detectDragGestures(
                                onDragStart = {
                                    val (dragTop, _, _) = computeViewportWindow(snapshotState.value, latestTargetRows, scrollFromBottomRows)
                                    dragX = padLeftPx + (latestSelection?.endCol ?: 0) * latestCharWidthPx + latestCharWidthPx * 0.5f
                                    dragY = padTopPx + ((latestSelection?.endRow ?: 0) - dragTop) * latestRowHeightPx + latestRowHeightPx * 0.5f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragX += dragAmount.x
                                    dragY += dragAmount.y
                                    val (r, col) = offsetToGrid(dragX, dragY)
                                    selection = selection?.copy(endRow = r, endCol = col)
                                }
                            )
                        }
                )
            }

            // Floating Termux Context Menu anchored right above (or below) selection
            val selTopY = padTopPx + startVisRow.coerceAtLeast(0) * rowHeightPx
            val selBottomY = padTopPx + (endVisRow.coerceIn(0, targetRows - 1) + 1) * rowHeightPx
            val menuHeightPx = with(density) { 44.dp.toPx() }
            val menuY = if (selTopY > menuHeightPx + 24f) {
                (selTopY - menuHeightPx - 14f).roundToInt()
            } else {
                (selBottomY + with(density) { 28.dp.toPx() })
                    .coerceAtMost((availHeightPx - menuHeightPx - 8f).coerceAtLeast(8f))
                    .roundToInt()
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(10.dp),
                shadowElevation = 6.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, menuY.coerceAtLeast(8)) }
                    .height(40.dp)
                    .testTag("terminal_selection_menu")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp)
                ) {
                    TextButton(
                        onClick = {
                            val text = snapshotState.value.extractSelection(
                                normSel.startRow,
                                normSel.startCol,
                                normSel.endRow,
                                normSel.endCol
                            )
                            onCopyText(text)
                            selection = null
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text("Copy", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    VerticalDivider(modifier = Modifier.height(20.dp), color = MaterialTheme.colorScheme.outline)
                    TextButton(
                        onClick = {
                            onPasteFromClipboard()
                            selection = null
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text("Paste", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    VerticalDivider(modifier = Modifier.height(20.dp), color = MaterialTheme.colorScheme.outline)
                    TextButton(
                        onClick = {
                            val snap = snapshotState.value
                            val count = snap.totalLineCount
                            if (count > 0) {
                                var lastNonEmptyRow = count - 1
                                for (r in count - 1 downTo 0) {
                                    val line = snap.lineAt(r)
                                    if (line != null && line.cells.any { !it.isBlankSpace() }) {
                                        lastNonEmptyRow = r
                                        break
                                    }
                                }
                                val lastCol = snap.lineAt(lastNonEmptyRow)?.cells
                                    ?.indexOfLast { !it.isBlankSpace() }
                                    ?.let { if (it >= 0) it else 0 } ?: 0
                                selection = GridSelection(0, 0, lastNonEmptyRow, lastCol)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text("Select All", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clickable { selection = null }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close selection",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Pinch-to-Zoom transient indicator
        AnimatedVisibility(
            visible = showZoomPill,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            ) {
                Text(
                    text = "${String.format("%.1f", fontSizeSp)}sp • ${targetCols}x${targetRows}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

private fun computeViewportWindow(
    snap: TerminalSnapshot,
    drawRows: Int,
    scrollFromBottom: Float
): Triple<Int, Float, Float> {
    val lineTotal = snap.totalLineCount
    if (snap.isAltScreen) {
        val maxAltTop = (lineTotal - drawRows).coerceAtLeast(0)
        val altTop = if (snap.cursorRow >= drawRows) {
            (snap.cursorRow - drawRows + 1).coerceIn(0, maxAltTop)
        } else {
            0
        }
        return Triple(altTop, 0f, 0f)
    }
    val effectiveLineTotal = if (snap.rows > drawRows) {
        val activeBottomScreenRow = maxOf(snap.lastActiveScreenRow, snap.cursorRow)
            .coerceIn(0, (snap.rows - 1).coerceAtLeast(0))
        val activeCount = (snap.scrollback.size + activeBottomScreenRow + 1)
            .coerceAtMost(lineTotal)
        activeCount.coerceAtLeast(drawRows.coerceAtMost(lineTotal))
    } else {
        lineTotal
    }
    val maxScroll = (effectiveLineTotal - drawRows).coerceAtLeast(0).toFloat()
    val clampedScroll = scrollFromBottom.coerceIn(0f, maxScroll)
    val topLine = (effectiveLineTotal - drawRows - clampedScroll.roundToInt()).coerceIn(
        0,
        (effectiveLineTotal - 1).coerceAtLeast(0)
    )
    return Triple(topLine, maxScroll, clampedScroll)
}

@Composable
private fun SelectionHandle(
    isStart: Boolean,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            shape = CircleShape,
            shadowElevation = 4.dp,
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.background),
            modifier = Modifier.size(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(4.dp)
                    .background(
                        color = MaterialTheme.colorScheme.onPrimary,
                        shape = CircleShape
                    )
            )
        }
    }
}

private fun isCellSelected(row: Int, col: Int, sel: GridSelection): Boolean {
    if (row < sel.startRow || row > sel.endRow) return false
    if (row == sel.startRow && col < sel.startCol) return false
    if (row == sel.endRow && col > sel.endCol) return false
    return true
}

private fun resolveCellForeground(
    cell: TermCell,
    isCursor: Boolean,
    termBgArgb: Int,
    defaultFgArgb: Int
): Int {
    val base = when {
        isCursor -> termBgArgb
        cell.inverse -> if (cell.bg == TermCell.DEFAULT_BG) termBgArgb else cell.bg
        cell.fg == TermCell.DEFAULT_FG -> defaultFgArgb
        else -> cell.fg
    }
    if (!cell.dim || isCursor) return base
    val alpha = ((base ushr 24) and 0xFF) * 65 / 100
    return (alpha shl 24) or (base and 0x00FFFFFF)
}

private fun drawBlockElement(
    canvas: android.graphics.Canvas,
    paint: Paint,
    cp: Int,
    left: Float,
    top: Float,
    width: Float,
    height: Float
) {
    val right = left + width + 0.4f
    val bottom = top + height + 0.4f
    val midX = left + width * 0.5f
    val midY = top + height * 0.5f
    val origAlpha = paint.alpha

    when (cp) {
        0x2580 -> canvas.drawRect(left, top, right, midY, paint) // ▀
        in 0x2581..0x2587 -> { // ▁..▇
            val frac = (cp - 0x2580) / 8f
            canvas.drawRect(left, bottom - height * frac, right, bottom, paint)
        }
        0x2588 -> canvas.drawRect(left, top, right, bottom, paint) // █
        in 0x2589..0x258F -> { // ▉..▏
            val frac = (0x2590 - cp) / 8f
            canvas.drawRect(left, top, left + width * frac, bottom, paint)
        }
        0x2590 -> canvas.drawRect(midX, top, right, bottom, paint) // ▐
        0x2591 -> { // ░
            paint.alpha = (origAlpha * 0.25f).toInt()
            canvas.drawRect(left, top, right, bottom, paint)
            paint.alpha = origAlpha
        }
        0x2592 -> { // ▒
            paint.alpha = (origAlpha * 0.50f).toInt()
            canvas.drawRect(left, top, right, bottom, paint)
            paint.alpha = origAlpha
        }
        0x2593 -> { // ▓
            paint.alpha = (origAlpha * 0.75f).toInt()
            canvas.drawRect(left, top, right, bottom, paint)
            paint.alpha = origAlpha
        }
        0x2594 -> canvas.drawRect(left, top, right, top + height / 8f, paint) // ▔
        0x2595 -> canvas.drawRect(right - width / 8f, top, right, bottom, paint) // ▕
        0x2596 -> canvas.drawRect(left, midY, midX, bottom, paint) // ▖
        0x2597 -> canvas.drawRect(midX, midY, right, bottom, paint) // ▗
        0x2598 -> canvas.drawRect(left, top, midX, midY, paint) // ▘
        0x2599 -> { // ▙
            canvas.drawRect(left, top, midX, midY, paint)
            canvas.drawRect(left, midY, right, bottom, paint)
        }
        0x259A -> { // ▚
            canvas.drawRect(left, top, midX, midY, paint)
            canvas.drawRect(midX, midY, right, bottom, paint)
        }
        0x259B -> { // ▛
            canvas.drawRect(left, top, right, midY, paint)
            canvas.drawRect(left, midY, midX, bottom, paint)
        }
        0x259C -> { // ▜
            canvas.drawRect(left, top, right, midY, paint)
            canvas.drawRect(midX, midY, right, bottom, paint)
        }
        0x259D -> canvas.drawRect(midX, top, right, midY, paint) // ▝
        0x259E -> { // ▞
            canvas.drawRect(midX, top, right, midY, paint)
            canvas.drawRect(left, midY, midX, bottom, paint)
        }
        0x259F -> { // ▟
            canvas.drawRect(midX, top, right, midY, paint)
            canvas.drawRect(left, midY, right, bottom, paint)
        }
    }
}
