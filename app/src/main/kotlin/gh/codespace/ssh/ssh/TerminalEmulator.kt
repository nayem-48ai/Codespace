package gh.codespace.ssh.ssh

import androidx.compose.ui.graphics.Color
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

data class TermCell(
    val ch: Char = ' ',
    val fg: Int = DEFAULT_FG,
    val bg: Int = DEFAULT_BG,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false
) {
    companion object {
        const val DEFAULT_FG = 0xFFF1F5F9.toInt()
        const val DEFAULT_BG = 0x00000000
        val EMPTY = TermCell()
    }
}

data class TerminalLineSnapshot(
    val cells: List<TermCell>
)

data class TerminalSnapshot(
    val cols: Int,
    val rows: Int,
    val cursorRow: Int,
    val cursorCol: Int,
    val cursorVisible: Boolean,
    val applicationCursorKeys: Boolean,
    val isAltScreen: Boolean,
    val windowTitle: String,
    val scrollback: List<TerminalLineSnapshot>,
    val screen: List<TerminalLineSnapshot>,
    val revision: Long
)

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
    private var savedCursorRow = 0
    private var savedCursorCol = 0
    private var savedAltCursorRow = 0
    private var savedAltCursorCol = 0
    private var cursorVisible = true
    private var applicationCursorKeys = false
    private var isAltScreen = false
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
                processChar(cb.get())
            }
            revision++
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
            revision++
        }
    }

    fun snapshot(): TerminalSnapshot = synchronized(lock) {
        TerminalSnapshot(
            cols = cols,
            rows = rows,
            cursorRow = cursorRow,
            cursorCol = cursorCol,
            cursorVisible = cursorVisible,
            applicationCursorKeys = applicationCursorKeys,
            isAltScreen = isAltScreen,
            windowTitle = windowTitle,
            scrollback = scrollback.toList(),
            screen = grid.map { row -> TerminalLineSnapshot(row.toList()) },
            revision = revision
        )
    }

    fun dumpPlainText(): String = synchronized(lock) {
        val sb = StringBuilder()
        for (line in scrollback) {
            sb.appendLine(line.cells.joinToString("") { it.ch.toString() }.trimEnd())
        }
        for (row in grid) {
            sb.appendLine(row.joinToString("") { it.ch.toString() }.trimEnd())
        }
        sb.toString().trimEnd()
    }

    private fun processChar(ch: Char) {
        when (parseState) {
            ParseState.NORMAL -> when (ch) {
                '\u001b' -> parseState = ParseState.ESC
                '\u0090', '\u0098', '\u009e', '\u009f' -> {
                    // 8-bit C1 DCS / SOS / PM / APC control string introducers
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
                '\r' -> cursorCol = 0
                '\n', '\u000b', '\u000c' -> lineFeed()
                '\b' -> if (cursorCol > 0) cursorCol--
                '\t' -> {
                    val nextTab = ((cursorCol / 8) + 1) * 8
                    cursorCol = nextTab.coerceAtMost(cols - 1)
                }
                '\u0007', '\u0000', '\u000e', '\u000f', '\u0018', '\u001a' -> Unit
                else -> {
                    if (ch >= ' ') {
                        putChar(ch)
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
                    // Consume DCS (XTGETTCAP), APC (Kitty graphics), PM, SOS cleanly until ST (ESC \)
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
                    parseState = ParseState.NORMAL
                }
                'D' -> {
                    lineFeed()
                    parseState = ParseState.NORMAL
                }
                'E' -> {
                    cursorCol = 0
                    lineFeed()
                    parseState = ParseState.NORMAL
                }
                'M' -> {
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
                    handleOsc(oscBuffer.toString())
                    parseState = ParseState.NORMAL
                }
                '\u001b' -> parseState = ParseState.OSC_ESC
                '\u0018', '\u001a' -> parseState = ParseState.NORMAL
                else -> if (oscBuffer.length < 2048) oscBuffer.append(ch)
            }

            ParseState.OSC_ESC -> {
                if (ch == '\\') {
                    handleOsc(oscBuffer.toString())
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
                        handleCsi(csiBuffer.toString(), ch)
                        parseState = ParseState.NORMAL
                    }
                    else -> if (csiBuffer.length < 256) csiBuffer.append(ch)
                }
            }
        }
    }

    private fun putChar(ch: Char) {
        if (cursorCol >= cols) {
            cursorCol = 0
            lineFeed()
        }
        grid[cursorRow][cursorCol] = TermCell(
            ch = ch,
            fg = curFg,
            bg = curBg,
            bold = curBold,
            dim = curDim,
            italic = curItalic,
            underline = curUnderline,
            inverse = curInverse
        )
        cursorCol++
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
            grid[r] = Array(cols) { TermCell.EMPTY }
        }
    }

    private fun scrollDownRegion(top: Int, bottom: Int, count: Int) {
        val n = count.coerceIn(1, bottom - top + 1)
        for (r in bottom downTo top + n) {
            grid[r] = grid[r - n]
        }
        for (r in top until top + n) {
            grid[r] = Array(cols) { TermCell.EMPTY }
        }
    }

    private fun handleOsc(payload: String) {
        val semi = payload.indexOf(';')
        if (semi <= 0) return
        val code = payload.substring(0, semi).toIntOrNull() ?: return
        if (code == 0 || code == 2) {
            val title = payload.substring(semi + 1).trim()
            if (title.isNotEmpty()) {
                windowTitle = title
            }
        }
    }

    private fun handleCsi(rawParams: String, cmd: Char) {
        if (rawParams.startsWith(">") || rawParams.startsWith("=") || rawParams.startsWith("<")) {
            // Silently ignore DA2/DA3/Kitty keyboard protocol queries & mode pushes
            return
        }
        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate) rawParams.drop(1) else rawParams
        val params = if (clean.isEmpty()) emptyList() else clean.split(";").map { it.toIntOrNull() ?: 0 }
        fun p(idx: Int, default: Int = 1): Int = params.getOrNull(idx)?.takeIf { it > 0 } ?: default
        fun pZero(idx: Int, default: Int = 0): Int = params.getOrNull(idx) ?: default

        if (isPrivate) {
            when (cmd) {
                'h' -> params.forEach { mode ->
                    when (mode) {
                        1 -> applicationCursorKeys = true
                        25 -> cursorVisible = true
                        47, 1047, 1049 -> enterAltScreen()
                    }
                }
                'l' -> params.forEach { mode ->
                    when (mode) {
                        1 -> applicationCursorKeys = false
                        25 -> cursorVisible = false
                        47, 1047, 1049 -> exitAltScreen()
                    }
                }
            }
            return
        }

        // Ignore intermediate modifier CSIs like DECSCUSR ("2 q") so they don't collide with other ops
        if (clean.endsWith(" ")) return

        when (cmd) {
            'A' -> cursorRow = (cursorRow - p(0)).coerceAtLeast(scrollTop)
            'B' -> cursorRow = (cursorRow + p(0)).coerceAtMost(scrollBottom)
            'C' -> cursorCol = (cursorCol + p(0)).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - p(0)).coerceAtLeast(0)
            'E' -> {
                cursorRow = (cursorRow + p(0)).coerceAtMost(scrollBottom)
                cursorCol = 0
            }
            'F' -> {
                cursorRow = (cursorRow - p(0)).coerceAtLeast(scrollTop)
                cursorCol = 0
            }
            'G' -> cursorCol = (p(0) - 1).coerceIn(0, cols - 1)
            'H', 'f' -> {
                cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
                cursorCol = (p(1) - 1).coerceIn(0, cols - 1)
            }
            'd' -> cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
            'J' -> when (pZero(0)) {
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
            'K' -> when (pZero(0)) {
                0 -> clearRowRange(cursorRow, cursorCol.coerceAtMost(cols), cols)
                1 -> clearRowRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                2 -> clearRowRange(cursorRow, 0, cols)
            }
            'L' -> scrollDownRegion(cursorRow, scrollBottom, p(0))
            'M' -> scrollUpRegion(cursorRow, scrollBottom, p(0), pushScrollback = false)
            'P' -> {
                val n = p(0).coerceAtMost(cols - cursorCol)
                val row = grid[cursorRow]
                for (c in cursorCol until cols - n) row[c] = row[c + n]
                for (c in cols - n until cols) row[c] = TermCell.EMPTY
            }
            '@' -> {
                val n = p(0).coerceAtMost(cols - cursorCol)
                val row = grid[cursorRow]
                for (c in cols - 1 downTo cursorCol + n) row[c] = row[c - n]
                for (c in cursorCol until cursorCol + n) row[c] = TermCell.EMPTY
            }
            'X' -> clearRowRange(cursorRow, cursorCol, (cursorCol + p(0)).coerceAtMost(cols))
            'S' -> scrollUpRegion(scrollTop, scrollBottom, p(0), pushScrollback = !isAltScreen && scrollTop == 0)
            'T' -> scrollDownRegion(scrollTop, scrollBottom, p(0))
            'r' -> {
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
                cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedCursorCol.coerceIn(0, cols - 1)
            }
            'm' -> handleSgr(if (params.isEmpty()) listOf(0) else params)
        }
    }

    private fun handleSgr(params: List<Int>) {
        var i = 0
        while (i < params.size) {
            when (val code = params[i]) {
                0 -> {
                    curFg = TermCell.DEFAULT_FG
                    curBg = TermCell.DEFAULT_BG
                    curBold = false
                    curDim = false
                    curItalic = false
                    curUnderline = false
                    curInverse = false
                }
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
                    val mode = params.getOrNull(i + 1)
                    if (mode == 5) {
                        val idx = (params.getOrNull(i + 2) ?: 0).coerceIn(0, 255)
                        val color = xterm256Color(idx)
                        if (isFg) curFg = color else curBg = color
                        i += 2
                    } else if (mode == 2) {
                        val r = (params.getOrNull(i + 2) ?: 0).coerceIn(0, 255)
                        val g = (params.getOrNull(i + 3) ?: 0).coerceIn(0, 255)
                        val b = (params.getOrNull(i + 4) ?: 0).coerceIn(0, 255)
                        val color = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        if (isFg) curFg = color else curBg = color
                        i += 4
                    }
                }
            }
            i++
        }
    }

    private fun enterAltScreen() {
        if (isAltScreen) return
        savedGrid = grid
        savedAltCursorRow = cursorRow
        savedAltCursorCol = cursorCol
        grid = createGrid(rows, cols)
        cursorRow = 0
        cursorCol = 0
        isAltScreen = true
    }

    private fun exitAltScreen() {
        if (!isAltScreen) return
        grid = savedGrid ?: createGrid(rows, cols)
        savedGrid = null
        cursorRow = savedAltCursorRow.coerceIn(0, rows - 1)
        cursorCol = savedAltCursorCol.coerceIn(0, cols - 1)
        isAltScreen = false
    }

    private fun resetTerminal() {
        grid = createGrid(rows, cols)
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = 0
        cursorCol = 0
        curFg = TermCell.DEFAULT_FG
        curBg = TermCell.DEFAULT_BG
        curBold = false
        curDim = false
        curItalic = false
        curUnderline = false
        curInverse = false
        isAltScreen = false
        savedGrid = null
    }

    private fun clearRowRange(row: Int, startCol: Int, endCol: Int) {
        if (row !in 0 until rows) return
        val s = startCol.coerceIn(0, cols)
        val e = endCol.coerceIn(s, cols)
        val line = grid[row]
        for (c in s until e) {
            line[c] = TermCell.EMPTY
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
    }
}
