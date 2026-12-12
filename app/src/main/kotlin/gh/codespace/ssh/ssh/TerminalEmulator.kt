package gh.codespace.ssh.ssh

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

@Immutable
data class TermCell(
    val codePoint: Int = ' '.code,
    val fg: Int = DEFAULT_FG,
    val bg: Int = DEFAULT_BG,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false
) {
    fun appendTo(sb: StringBuilder) {
        if (codePoint <= 0xFFFF) {
            sb.append(codePoint.toChar())
        } else {
            sb.append(Character.toChars(codePoint))
        }
    }

    fun isBlankSpace(): Boolean = codePoint == ' '.code

    companion object {
        const val DEFAULT_FG = 0xFFF1F5F9.toInt()
        const val DEFAULT_BG = 0x00000000
        val EMPTY = TermCell()
    }
}

@Immutable
data class TerminalLineSnapshot(
    val cells: List<TermCell>
) {
    fun toTrimmedString(): String {
        val sb = StringBuilder(cells.size)
        cells.forEach { it.appendTo(sb) }
        return sb.toString().trimEnd()
    }
}

@Immutable
data class TerminalSnapshot(
    val cols: Int,
    val rows: Int,
    val cursorRow: Int,
    val cursorCol: Int,
    val cursorVisible: Boolean,
    val applicationCursorKeys: Boolean,
    val isAltScreen: Boolean,
    val bracketedPasteMode: Boolean,
    val mouseTrackingEnabled: Boolean,
    val mouseSgrMode: Boolean,
    val windowTitle: String,
    val scrollback: List<TerminalLineSnapshot>,
    val screen: List<TerminalLineSnapshot>,
    val revision: Long,
    val hasNonBlankContent: Boolean = false,
    val lastActiveScreenRow: Int = cursorRow
) {
    val totalLineCount: Int
        get() = if (isAltScreen) screen.size else scrollback.size + screen.size

    fun lineAt(index: Int): TerminalLineSnapshot? {
        if (index < 0) return null
        if (isAltScreen) return screen.getOrNull(index)
        val sbSize = scrollback.size
        return if (index < sbSize) scrollback[index] else screen.getOrNull(index - sbSize)
    }

    fun extractSelection(
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int
    ): String {
        val total = totalLineCount
        if (total == 0) return ""
        val sr: Int
        val sc: Int
        val er: Int
        val ec: Int
        if (startRow < endRow || (startRow == endRow && startCol <= endCol)) {
            sr = startRow; sc = startCol; er = endRow; ec = endCol
        } else {
            sr = endRow; sc = endCol; er = startRow; ec = startCol
        }
        val clampedSr = sr.coerceIn(0, total - 1)
        val clampedEr = er.coerceIn(clampedSr, total - 1)
        val out = StringBuilder()
        for (r in clampedSr..clampedEr) {
            val cells = lineAt(r)?.cells.orEmpty()
            if (cells.isEmpty()) {
                if (r < clampedEr) out.append('\n')
                continue
            }
            val from = if (r == clampedSr) sc.coerceIn(0, cells.lastIndex) else 0
            val to = if (r == clampedEr) ec.coerceIn(from, cells.lastIndex) else cells.lastIndex
            val rowSb = StringBuilder(to - from + 1)
            for (c in from..to) {
                cells[c].appendTo(rowSb)
            }
            out.append(rowSb.toString().trimEnd())
            if (r < clampedEr) out.append('\n')
        }
        return out.toString()
    }
}

class TerminalEmulator(
    initialCols: Int = 84,
    initialRows: Int = 34
) {
    private val lock = Any()
    private var cols = initialCols.coerceAtLeast(20)
    private var rows = initialRows.coerceAtLeast(8)

    private var grid = createGrid(rows, cols)
    private var savedGrid: Array<Array<TermCell>>? = null
    private val scrollback = ArrayDeque<TerminalLineSnapshot>()
    private val maxScrollback = 2500

    private var cursorRow = 0
    private var cursorCol = 0
    private var pendingWrap = false
    private var pendingHighSurrogate: Char = '\u0000'
    private var savedCursorRow = 0
    private var savedCursorCol = 0
    private var savedAltCursorRow = 0
    private var savedAltCursorCol = 0
    private var cursorVisible = true
    private var applicationCursorKeys = false
    private var isAltScreen = false
    @Volatile
    private var bracketedPasteMode = false
    val isBracketedPasteMode: Boolean
        get() = bracketedPasteMode
    private var mouseTrackingMask = 0 // bit 0=1000, bit 1=1002, bit 2=1003, bit 3=9
    private var mouseSgrMode = false
    private var windowTitle = "codespace"

    private var scrollTop = 0
    private var scrollBottom = rows - 1

    private var curFg = TermCell.DEFAULT_FG
    private var curBg = TermCell.DEFAULT_BG
    private var curBold = false
    private var curDim = false
    private var curItalic = false
    private var curUnderline = false
    private var curInverse = false

    @Volatile
    var onReply: ((ByteArray) -> Unit)? = null

    private enum class ParseState {
        NORMAL,
        ESC,
        CSI,
        OSC,
        OSC_ESC,
        CHARSET,
        STRING_CONSUME, // DCS (ESC P), APC / Kitty (ESC _), PM (ESC ^), SOS (ESC X)
        STRING_ESC
    }

    private var parseState = ParseState.NORMAL
    private val csiBuffer = StringBuilder()
    private val oscBuffer = StringBuilder()
    private var stringTermLength = 0
    private var revision = 0L

    private val utf8Decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var pendingBytes = ByteArray(0)

    fun feed(bytes: ByteArray, length: Int = bytes.size) {
        val replies = mutableListOf<ByteArray>()
        synchronized(lock) {
            val combined = if (pendingBytes.isEmpty()) {
                bytes.copyOf(length)
            } else {
                pendingBytes + bytes.copyOf(length)
            }
            val bb = ByteBuffer.wrap(combined)
            val cb = CharBuffer.allocate(combined.size + 4)
            utf8Decoder.decode(bb, cb, false)
            cb.flip()
            pendingBytes = if (bb.hasRemaining()) {
                ByteArray(bb.remaining()).also { bb.get(it) }
            } else {
                ByteArray(0)
            }
            while (cb.hasRemaining()) {
                processChar(cb.get(), replies)
            }
            revision++
        }
        val listener = onReply
        if (listener != null && replies.isNotEmpty()) {
            replies.forEach { listener(it) }
        }
    }

    fun feedLocalText(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        feed(bytes, bytes.size)
    }

    fun resize(newCols: Int, newRows: Int): Boolean {
        val targetCols = newCols.coerceIn(20, 260)
        val targetRows = newRows.coerceIn(8, 140)
        synchronized(lock) {
            if (targetCols == cols && targetRows == rows) return false
            val newGrid = createGrid(targetRows, targetCols)
            val copyRows = minOf(rows, targetRows)
            val copyCols = minOf(cols, targetCols)
            for (r in 0 until copyRows) {
                for (c in 0 until copyCols) {
                    newGrid[r][c] = grid[r][c]
                }
            }
            grid = newGrid
            cols = targetCols
            rows = targetRows
            scrollTop = 0
            scrollBottom = rows - 1
            cursorRow = cursorRow.coerceIn(0, rows - 1)
            cursorCol = cursorCol.coerceIn(0, cols - 1)
            pendingWrap = false
            revision++
            return true
        }
    }

    fun clearAll() {
        synchronized(lock) {
            grid = createGrid(rows, cols)
            scrollback.clear()
            cursorRow = 0
            cursorCol = 0
            pendingWrap = false
            revision++
        }
    }

    fun snapshot(): TerminalSnapshot = synchronized(lock) {
        var lastNonBlankRow = -1
        outer@ for (r in (rows - 1) downTo 0) {
            val row = grid[r]
            for (c in 0 until row.size) {
                if (!row[c].isBlankSpace()) {
                    lastNonBlankRow = r
                    break@outer
                }
            }
        }
        val anyNonBlank = lastNonBlankRow >= 0 || (!isAltScreen && scrollback.isNotEmpty())
        val activeLastRow = maxOf(lastNonBlankRow, cursorRow).coerceIn(0, (rows - 1).coerceAtLeast(0))
        TerminalSnapshot(
            cols = cols,
            rows = rows,
            cursorRow = cursorRow,
            cursorCol = cursorCol,
            cursorVisible = cursorVisible,
            applicationCursorKeys = applicationCursorKeys,
            isAltScreen = isAltScreen,
            bracketedPasteMode = bracketedPasteMode,
            mouseTrackingEnabled = mouseTrackingMask != 0,
            mouseSgrMode = mouseSgrMode,
            windowTitle = windowTitle,
            scrollback = scrollback.toList(),
            screen = List(rows) { r -> TerminalLineSnapshot(grid[r].toList()) },
            revision = revision,
            hasNonBlankContent = anyNonBlank,
            lastActiveScreenRow = activeLastRow
        )
    }

    fun dumpPlainText(): String = synchronized(lock) {
        val sb = StringBuilder()
        for (line in scrollback) {
            sb.appendLine(line.toTrimmedString())
        }
        for (row in grid) {
            sb.appendLine(TerminalLineSnapshot(row.toList()).toTrimmedString())
        }
        sb.toString().trimEnd()
    }

    private fun processChar(ch: Char, replies: MutableList<ByteArray>) {
        if (pendingHighSurrogate != '\u0000') {
            val high = pendingHighSurrogate
            pendingHighSurrogate = '\u0000'
            if (Character.isLowSurrogate(ch)) {
                val cp = Character.toCodePoint(high, ch)
                if (parseState == ParseState.NORMAL) {
                    putCodePoint(cp)
                } else if (parseState == ParseState.OSC && oscBuffer.length < 2048) {
                    oscBuffer.append(high).append(ch)
                }
                return
            }
        }
        if (Character.isHighSurrogate(ch)) {
            pendingHighSurrogate = ch
            return
        }

        when (parseState) {
            ParseState.NORMAL -> when (ch) {
                '\u001b' -> parseState = ParseState.ESC
                '\u0090', '\u0098', '\u009e', '\u009f' -> {
                    stringTermLength = 0
                    parseState = ParseState.STRING_CONSUME
                }
                '\u009b' -> {
                    csiBuffer.clear()
                    parseState = ParseState.CSI
                }
                '\u009d' -> {
                    oscBuffer.clear()
                    parseState = ParseState.OSC
                }
                '\r' -> {
                    cursorCol = 0
                    pendingWrap = false
                }
                '\n', '\u000b', '\u000c' -> {
                    pendingWrap = false
                    lineFeed()
                }
                '\b' -> {
                    if (pendingWrap) {
                        pendingWrap = false
                    } else if (cursorCol > 0) {
                        cursorCol--
                    }
                }
                '\t' -> {
                    pendingWrap = false
                    val nextTab = ((cursorCol / 8) + 1) * 8
                    cursorCol = nextTab.coerceAtMost(cols - 1)
                }
                '\u0007', '\u0000', '\u000e', '\u000f', '\u0018', '\u001a' -> Unit
                else -> {
                    if (ch >= ' ') {
                        putCodePoint(ch.code)
                    }
                }
            }

            ParseState.ESC -> when (ch) {
                '[' -> {
                    csiBuffer.clear()
                    parseState = ParseState.CSI
                }
                ']' -> {
                    oscBuffer.clear()
                    parseState = ParseState.OSC
                }
                'P', '_', '^', 'X' -> {
                    stringTermLength = 0
                    parseState = ParseState.STRING_CONSUME
                }
                '(', ')', '*', '+' -> parseState = ParseState.CHARSET
                '7' -> {
                    savedCursorRow = cursorRow
                    savedCursorCol = cursorCol
                    parseState = ParseState.NORMAL
                }
                '8' -> {
                    cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                    cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                    pendingWrap = false
                    parseState = ParseState.NORMAL
                }
                'D' -> {
                    pendingWrap = false
                    lineFeed()
                    parseState = ParseState.NORMAL
                }
                'E' -> {
                    cursorCol = 0
                    pendingWrap = false
                    lineFeed()
                    parseState = ParseState.NORMAL
                }
                'M' -> {
                    pendingWrap = false
                    reverseIndex()
                    parseState = ParseState.NORMAL
                }
                'c' -> {
                    resetTerminal()
                    parseState = ParseState.NORMAL
                }
                '=', '>', '\\' -> parseState = ParseState.NORMAL
                else -> parseState = ParseState.NORMAL
            }

            ParseState.CHARSET -> parseState = ParseState.NORMAL

            ParseState.OSC -> when (ch) {
                '\u0007' -> {
                    handleOsc(oscBuffer.toString(), "\u0007", replies)
                    parseState = ParseState.NORMAL
                }
                '\u001b' -> parseState = ParseState.OSC_ESC
                '\u0018', '\u001a' -> parseState = ParseState.NORMAL
                else -> if (oscBuffer.length < 2048) oscBuffer.append(ch)
            }

            ParseState.OSC_ESC -> {
                if (ch == '\\') {
                    handleOsc(oscBuffer.toString(), "\u001b\\", replies)
                }
                parseState = ParseState.NORMAL
            }

            ParseState.STRING_CONSUME -> when (ch) {
                '\u001b' -> parseState = ParseState.STRING_ESC
                '\u0007', '\u009c', '\u0018', '\u001a' -> parseState = ParseState.NORMAL
                else -> {
                    stringTermLength++
                    if (stringTermLength > 262_144) {
                        parseState = ParseState.NORMAL
                    }
                }
            }

            ParseState.STRING_ESC -> {
                parseState = if (ch == '\\') ParseState.NORMAL else ParseState.STRING_CONSUME
            }

            ParseState.CSI -> {
                when {
                    ch == '\u0018' || ch == '\u001a' -> parseState = ParseState.NORMAL
                    ch == '\u001b' -> parseState = ParseState.ESC
                    ch.code in 0x40..0x7E -> {
                        handleCsi(csiBuffer.toString(), ch, replies)
                        parseState = ParseState.NORMAL
                    }
                    else -> if (csiBuffer.length < 256) csiBuffer.append(ch)
                }
            }
        }
    }

    private fun isZeroWidthCodePoint(cp: Int): Boolean {
        if (cp in 0xFE00..0xFE0F || cp in 0x200B..0x200F || cp in 0xE0100..0xE01EF) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.FORMAT.toInt()
    }

    private fun putCodePoint(cp: Int) {
        if (isZeroWidthCodePoint(cp)) return
        if (pendingWrap) {
            cursorCol = 0
            pendingWrap = false
            lineFeed()
        }
        val cell = TermCell(
            codePoint = cp,
            fg = curFg,
            bg = curBg,
            bold = curBold,
            dim = curDim,
            italic = curItalic,
            underline = curUnderline,
            inverse = curInverse
        )
        grid[cursorRow][cursorCol] = cell
        if (cursorCol >= cols - 1) {
            pendingWrap = true
        } else {
            cursorCol++
        }
    }

    private fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollUpRegion(scrollTop, scrollBottom, 1, pushScrollback = !isAltScreen && scrollTop == 0)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun reverseIndex() {
        if (cursorRow == scrollTop) {
            scrollDownRegion(scrollTop, scrollBottom, 1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun scrollUpRegion(top: Int, bottom: Int, count: Int, pushScrollback: Boolean) {
        val n = count.coerceIn(1, bottom - top + 1)
        if (pushScrollback) {
            for (i in 0 until n) {
                if (scrollback.size >= maxScrollback) scrollback.removeFirst()
                scrollback.addLast(TerminalLineSnapshot(grid[top + i].toList()))
            }
        }
        for (r in top..bottom - n) {
            grid[r] = grid[r + n]
        }
        for (r in bottom - n + 1..bottom) {
            grid[r] = Array(cols) { blankCellWithBce() }
        }
    }

    private fun scrollDownRegion(top: Int, bottom: Int, count: Int) {
        val n = count.coerceIn(1, bottom - top + 1)
        for (r in bottom downTo top + n) {
            grid[r] = grid[r - n]
        }
        for (r in top until top + n) {
            grid[r] = Array(cols) { blankCellWithBce() }
        }
    }

    private fun handleOsc(payload: String, terminator: String, replies: MutableList<ByteArray>) {
        val semi = payload.indexOf(';')
        if (semi <= 0) return
        val code = payload.substring(0, semi).toIntOrNull() ?: return
        val arg = payload.substring(semi + 1).trim()
        when (code) {
            0, 2 -> if (arg.isNotEmpty()) windowTitle = arg
            10 -> if (arg == "?") {
                replies.add("\u001b]10;rgb:f1f1/f5f5/f9f9$terminator".toByteArray(Charsets.US_ASCII))
            }
            11 -> if (arg == "?") {
                replies.add("\u001b]11;rgb:0a0a/0e0e/1414$terminator".toByteArray(Charsets.US_ASCII))
            }
        }
    }

    private fun handleCsi(rawParams: String, cmd: Char, replies: MutableList<ByteArray>) {
        if (rawParams.startsWith(">")) {
            val clean = rawParams.drop(1)
            when (cmd) {
                'c' -> replies.add("\u001b[>0;10;1c".toByteArray(Charsets.US_ASCII))
                'q' -> if (clean.isEmpty() || clean == "0") {
                    replies.add("\u001bP>|CodespaceTerm(1.0)\u001b\\".toByteArray(Charsets.US_ASCII))
                }
            }
            return
        }
        if (rawParams.startsWith("=") || rawParams.startsWith("<")) {
            return
        }

        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate) rawParams.drop(1) else rawParams

        if (isPrivate) {
            val params = parseSemicolonInts(clean)
            when (cmd) {
                'h' -> params.forEach { mode ->
                    when (mode) {
                        1 -> applicationCursorKeys = true
                        9 -> mouseTrackingMask = mouseTrackingMask or 8
                        25 -> cursorVisible = true
                        47, 1047, 1049 -> enterAltScreen()
                        1000 -> mouseTrackingMask = mouseTrackingMask or 1
                        1002 -> mouseTrackingMask = mouseTrackingMask or 2
                        1003 -> mouseTrackingMask = mouseTrackingMask or 4
                        1006 -> mouseSgrMode = true
                        2004 -> bracketedPasteMode = true
                    }
                }
                'l' -> params.forEach { mode ->
                    when (mode) {
                        1 -> applicationCursorKeys = false
                        9 -> mouseTrackingMask = mouseTrackingMask and 8.inv()
                        25 -> cursorVisible = false
                        47, 1047, 1049 -> exitAltScreen()
                        1000 -> mouseTrackingMask = mouseTrackingMask and 1.inv()
                        1002 -> mouseTrackingMask = mouseTrackingMask and 2.inv()
                        1003 -> mouseTrackingMask = mouseTrackingMask and 4.inv()
                        1006 -> mouseSgrMode = false
                        2004 -> bracketedPasteMode = false
                    }
                }
            }
            return
        }

        if (clean.endsWith(" ")) return

        if (cmd == 'm') {
            handleSgr(clean)
            return
        }

        val params = parseSemicolonInts(clean)
        fun p(idx: Int, default: Int = 1): Int = params.getOrNull(idx)?.takeIf { it > 0 } ?: default
        fun pZero(idx: Int, default: Int = 0): Int = params.getOrNull(idx) ?: default

        when (cmd) {
            'c' -> if (pZero(0) == 0) {
                replies.add("\u001b[?62;22c".toByteArray(Charsets.US_ASCII))
            }
            'n' -> when (pZero(0)) {
                5 -> replies.add("\u001b[0n".toByteArray(Charsets.US_ASCII))
                6 -> replies.add("\u001b[${cursorRow + 1};${cursorCol + 1}R".toByteArray(Charsets.US_ASCII))
            }
            'A' -> {
                pendingWrap = false
                cursorRow = (cursorRow - p(0)).coerceAtLeast(scrollTop)
            }
            'B' -> {
                pendingWrap = false
                cursorRow = (cursorRow + p(0)).coerceAtMost(scrollBottom)
            }
            'C' -> {
                pendingWrap = false
                cursorCol = (cursorCol + p(0)).coerceAtMost(cols - 1)
            }
            'D' -> {
                pendingWrap = false
                cursorCol = (cursorCol - p(0)).coerceAtLeast(0)
            }
            'E' -> {
                pendingWrap = false
                cursorRow = (cursorRow + p(0)).coerceAtMost(scrollBottom)
                cursorCol = 0
            }
            'F' -> {
                pendingWrap = false
                cursorRow = (cursorRow - p(0)).coerceAtLeast(scrollTop)
                cursorCol = 0
            }
            'G', '`' -> {
                pendingWrap = false
                cursorCol = (p(0) - 1).coerceIn(0, cols - 1)
            }
            'H', 'f' -> {
                pendingWrap = false
                cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
                cursorCol = (p(1) - 1).coerceIn(0, cols - 1)
            }
            'd' -> {
                pendingWrap = false
                cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
            }
            'J' -> {
                pendingWrap = false
                when (pZero(0)) {
                    0 -> {
                        clearRowRange(cursorRow, cursorCol, cols)
                        for (r in cursorRow + 1 until rows) clearRowRange(r, 0, cols)
                    }
                    1 -> {
                        for (r in 0 until cursorRow) clearRowRange(r, 0, cols)
                        clearRowRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                    }
                    2, 3 -> {
                        if (pZero(0) == 3) scrollback.clear()
                        for (r in 0 until rows) clearRowRange(r, 0, cols)
                    }
                }
            }
            'K' -> {
                pendingWrap = false
                when (pZero(0)) {
                    0 -> clearRowRange(cursorRow, cursorCol.coerceAtMost(cols), cols)
                    1 -> clearRowRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                    2 -> clearRowRange(cursorRow, 0, cols)
                }
            }
            'L' -> {
                pendingWrap = false
                scrollDownRegion(cursorRow, scrollBottom, p(0))
            }
            'M' -> {
                pendingWrap = false
                scrollUpRegion(cursorRow, scrollBottom, p(0), pushScrollback = false)
            }
            'P' -> {
                pendingWrap = false
                val n = p(0).coerceAtMost(cols - cursorCol)
                val row = grid[cursorRow]
                for (c in cursorCol until cols - n) row[c] = row[c + n]
                for (c in cols - n until cols) row[c] = blankCellWithBce()
            }
            '@' -> {
                pendingWrap = false
                val n = p(0).coerceAtMost(cols - cursorCol)
                val row = grid[cursorRow]
                for (c in cols - 1 downTo cursorCol + n) row[c] = row[c - n]
                for (c in cursorCol until cursorCol + n) row[c] = blankCellWithBce()
            }
            'X' -> {
                pendingWrap = false
                clearRowRange(cursorRow, cursorCol, (cursorCol + p(0)).coerceAtMost(cols))
            }
            'S' -> {
                pendingWrap = false
                scrollUpRegion(scrollTop, scrollBottom, p(0), pushScrollback = !isAltScreen && scrollTop == 0)
            }
            'T' -> {
                pendingWrap = false
                scrollDownRegion(scrollTop, scrollBottom, p(0))
            }
            'r' -> {
                pendingWrap = false
                val top = (p(0, 1) - 1).coerceIn(0, rows - 1)
                val bottom = (p(1, rows) - 1).coerceIn(top, rows - 1)
                scrollTop = top
                scrollBottom = bottom
                cursorRow = 0
                cursorCol = 0
            }
            's' -> {
                savedCursorRow = cursorRow
                savedCursorCol = cursorCol
            }
            'u' -> {
                pendingWrap = false
                cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedCursorCol.coerceIn(0, cols - 1)
            }
        }
    }

    private fun parseSemicolonInts(clean: String): List<Int> {
        if (clean.isEmpty()) return emptyList()
        return clean.split(";").map { it.toIntOrNull() ?: 0 }
    }

    private fun handleSgr(clean: String) {
        if (clean.isEmpty()) {
            resetSgrAttributes()
            return
        }
        val tokens = clean.split(";")
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            if (token.contains(':')) {
                handleColonSgrToken(token)
                i++
                continue
            }
            when (val code = token.toIntOrNull() ?: 0) {
                0 -> resetSgrAttributes()
                1 -> curBold = true
                2 -> curDim = true
                3 -> curItalic = true
                4 -> curUnderline = true
                7 -> curInverse = true
                22 -> {
                    curBold = false
                    curDim = false
                }
                23 -> curItalic = false
                24 -> curUnderline = false
                27 -> curInverse = false
                in 30..37 -> curFg = ANSI_16[code - 30]
                in 90..97 -> curFg = ANSI_16[code - 90 + 8]
                39 -> curFg = TermCell.DEFAULT_FG
                in 40..47 -> curBg = ANSI_16[code - 40]
                in 100..107 -> curBg = ANSI_16[code - 100 + 8]
                49 -> curBg = TermCell.DEFAULT_BG
                38, 48 -> {
                    val isFg = code == 38
                    val mode = tokens.getOrNull(i + 1)?.toIntOrNull()
                    if (mode == 5) {
                        val idx = (tokens.getOrNull(i + 2)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                        val color = xterm256Color(idx)
                        if (isFg) curFg = color else curBg = color
                        i += 2
                    } else if (mode == 2) {
                        val r = (tokens.getOrNull(i + 2)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                        val g = (tokens.getOrNull(i + 3)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                        val b = (tokens.getOrNull(i + 4)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                        val color = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        if (isFg) curFg = color else curBg = color
                        i += 4
                    }
                }
            }
            i++
        }
    }

    private fun handleColonSgrToken(token: String) {
        val parts = token.split(":")
        val main = parts.getOrNull(0)?.toIntOrNull() ?: return
        when (main) {
            4 -> {
                val sub = parts.getOrNull(1)?.toIntOrNull() ?: 1
                curUnderline = sub != 0
            }
            38, 48 -> {
                val isFg = main == 38
                val mode = parts.getOrNull(1)?.toIntOrNull()
                if (mode == 5) {
                    val idx = (parts.getOrNull(2)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                    val color = xterm256Color(idx)
                    if (isFg) curFg = color else curBg = color
                } else if (mode == 2) {
                    val hasColorSpace = parts.size >= 6
                    val offset = if (hasColorSpace) 3 else 2
                    val r = (parts.getOrNull(offset)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                    val g = (parts.getOrNull(offset + 1)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                    val b = (parts.getOrNull(offset + 2)?.toIntOrNull() ?: 0).coerceIn(0, 255)
                    val color = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    if (isFg) curFg = color else curBg = color
                }
            }
        }
    }

    private fun resetSgrAttributes() {
        curFg = TermCell.DEFAULT_FG
        curBg = TermCell.DEFAULT_BG
        curBold = false
        curDim = false
        curItalic = false
        curUnderline = false
        curInverse = false
    }

    private fun enterAltScreen() {
        if (isAltScreen) return
        savedGrid = grid
        savedAltCursorRow = cursorRow
        savedAltCursorCol = cursorCol
        grid = createGrid(rows, cols)
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = 0
        cursorCol = 0
        pendingWrap = false
        isAltScreen = true
    }

    private fun exitAltScreen() {
        if (!isAltScreen) return
        grid = savedGrid ?: createGrid(rows, cols)
        savedGrid = null
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = savedAltCursorRow.coerceIn(0, rows - 1)
        cursorCol = savedAltCursorCol.coerceIn(0, cols - 1)
        pendingWrap = false
        isAltScreen = false
    }

    private fun resetTerminal() {
        grid = createGrid(rows, cols)
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = 0
        cursorCol = 0
        pendingWrap = false
        resetSgrAttributes()
        isAltScreen = false
        bracketedPasteMode = false
        mouseTrackingMask = 0
        mouseSgrMode = false
        savedGrid = null
    }

    private fun blankCellWithBce(): TermCell =
        if (curBg == TermCell.DEFAULT_BG) TermCell.EMPTY else TermCell(codePoint = ' '.code, fg = curFg, bg = curBg)

    private fun clearRowRange(row: Int, startCol: Int, endCol: Int) {
        if (row !in 0 until rows) return
        val s = startCol.coerceIn(0, cols)
        val e = endCol.coerceIn(s, cols)
        val line = grid[row]
        val blank = blankCellWithBce()
        for (c in s until e) {
            line[c] = blank
        }
    }

    private fun createGrid(r: Int, c: Int): Array<Array<TermCell>> =
        Array(r) { Array(c) { TermCell.EMPTY } }

    companion object {
        private val ANSI_16 = intArrayOf(
            0xFF121821.toInt(), // 0 Black
            0xFFF87171.toInt(), // 1 Red
            0xFF10B981.toInt(), // 2 Green
            0xFFF59E0B.toInt(), // 3 Yellow
            0xFF38BDF8.toInt(), // 4 Blue
            0xFFA78BFA.toInt(), // 5 Magenta
            0xFF22D3EE.toInt(), // 6 Cyan
            0xFFE2E8F0.toInt(), // 7 White
            0xFF64748B.toInt(), // 8 Bright Black
            0xFFFCA5A5.toInt(), // 9 Bright Red
            0xFF34D399.toInt(), // 10 Bright Green
            0xFFFCD34D.toInt(), // 11 Bright Yellow
            0xFF7DD3FC.toInt(), // 12 Bright Blue
            0xFFC4B5FD.toInt(), // 13 Bright Magenta
            0xFF67E8F9.toInt(), // 14 Bright Cyan
            0xFFFFFFFF.toInt()  // 15 Bright White
        )

        fun xterm256Color(index: Int): Int {
            if (index < 16) return ANSI_16[index]
            if (index >= 232) {
                val gray = 8 + (index - 232) * 10
                return (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
            }
            val n = index - 16
            val rIdx = n / 36
            val gIdx = (n % 36) / 6
            val bIdx = n % 6
            val steps = intArrayOf(0, 95, 135, 175, 215, 255)
            return (0xFF shl 24) or (steps[rIdx] shl 16) or (steps[gIdx] shl 8) or steps[bIdx]
        }

        fun resolveComposeColor(argb: Int): Color = Color(argb)

        fun findWordBounds(line: TerminalLineSnapshot, col: Int): Pair<Int, Int> {
            val cells = line.cells
            if (cells.isEmpty()) return 0 to 0
            val idx = col.coerceIn(0, cells.lastIndex)
            val centerCp = cells[idx].codePoint
            if (centerCp == ' '.code) return idx to idx

            fun isWordChar(cp: Int): Boolean =
                cp != ' '.code && cp != '\t'.code && cp != '\u0000'.code

            var start = idx
            while (start > 0 && isWordChar(cells[start - 1].codePoint)) {
                start--
            }
            var end = idx
            while (end < cells.lastIndex && isWordChar(cells[end + 1].codePoint)) {
                end++
            }
            return start to end
        }

        fun extractSelection(
            lines: List<TerminalLineSnapshot>,
            startRow: Int,
            startCol: Int,
            endRow: Int,
            endCol: Int
        ): String {
            if (lines.isEmpty()) return ""
            val (sr, sc, er, ec) = if (startRow < endRow || (startRow == endRow && startCol <= endCol)) {
                listOf(startRow, startCol, endRow, endCol)
            } else {
                listOf(endRow, endCol, startRow, startCol)
            }
            val clampedSr = sr.coerceIn(0, lines.lastIndex)
            val clampedEr = er.coerceIn(clampedSr, lines.lastIndex)
            val out = StringBuilder()
            for (r in clampedSr..clampedEr) {
                val cells = lines[r].cells
                if (cells.isEmpty()) {
                    if (r < clampedEr) out.append('\n')
                    continue
                }
                val from = if (r == clampedSr) sc.coerceIn(0, cells.lastIndex) else 0
                val to = if (r == clampedEr) ec.coerceIn(from, cells.lastIndex) else cells.lastIndex
                val rowSb = StringBuilder(to - from + 1)
                for (c in from..to) {
                    cells[c].appendTo(rowSb)
                }
                out.append(rowSb.toString().trimEnd())
                if (r < clampedEr) out.append('\n')
            }
            return out.toString()
        }
    }
}
