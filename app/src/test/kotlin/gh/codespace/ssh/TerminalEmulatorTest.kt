package gh.codespace.ssh.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalEmulatorTest {

    @Test
    fun unsupportedDcsApcAndCsiQueriesDoNotLeakIntoTerminalBuffer() {
        val emulator = TerminalEmulator(initialCols = 84, initialRows = 24)
        val payload = buildString {
            append("\u001bP+q4d73\u001b\\")          // DCS XTGETTCAP
            append("\u001b_Ga=q,i=1;\u001b\\")       // APC Kitty graphics query
            append("\u001b^PM_payload\u001b\\")      // PM string
            append("\u001b[>0c")                     // DA2 query
            append("\u001b[=0c")                     // DA3 query
            append("\u001b[>4;2m")                   // modifyOtherKeys
            append("\u001b[<u")                      // Kitty keyboard pop
            append("\u001b[6 q")                     // DECSCUSR cursor bar
            append("Tnayem48@cs:~$ ")
        }.toByteArray(Charsets.UTF_8)

        emulator.feed(payload, payload.size)
        val text = emulator.dumpPlainText()

        assertTrue("Expected prompt to render cleanly, got: $text", text.contains("Tnayem48@cs:~$"))
        assertFalse("DCS leaked into buffer: $text", text.contains("4d73") || text.contains("+q"))
        assertFalse("APC leaked into buffer: $text", text.contains("Ga=q"))
        assertFalse("PM leaked into buffer: $text", text.contains("PM_payload"))
        assertFalse("CSI query leaked into buffer: $text", text.contains(">4;2m") || text.contains("6 q"))
    }

    @Test
    fun colonTruecolorSgrBceDeferredWrapMouseAndRepliesWorkForTuis() {
        val emulator = TerminalEmulator(initialCols = 20, initialRows = 8)
        val replies = mutableListOf<String>()
        emulator.onReply = { bytes -> replies.add(String(bytes, Charsets.US_ASCII)) }

        val payload = buildString {
            append("\u001b[?1000;1006;2004h")       // SGR mouse + bracketed paste
            append("\u001b[38:2::34:211:238m")      // colon truecolor #22D3EE
            append("01234567890123456789")           // exact 20 chars -> deferred wrap, stays on row 0
            append("\r\nSecond")                     // wraps once to row 1, NOT row 2
            append("\u001b[44m\u001b[K")             // BCE blue background erase to end of line
            append("\u001b[6n")                      // Cursor position report
            append("\u001b]11;?\u0007")              // Dark background query
        }.toByteArray(Charsets.UTF_8)

        emulator.feed(payload, payload.size)
        val snap = emulator.snapshot()

        assertTrue(snap.mouseTrackingEnabled)
        assertTrue(snap.mouseSgrMode)
        assertTrue(snap.bracketedPasteMode)
        assertEquals(0xFF22D3EE.toInt(), snap.screen[0].cells[0].fg)
        assertEquals('S'.code, snap.screen[1].cells[0].codePoint)
        assertEquals(1, snap.cursorRow)
        assertEquals(6, snap.cursorCol)
        assertEquals(0xFF38BDF8.toInt(), snap.screen[1].cells[10].bg)

        assertTrue("Expected CPR reply, got: $replies", replies.any { it == "\u001b[2;7R" })
        assertTrue("Expected OSC 11 dark bg reply, got: $replies", replies.any { it.startsWith("\u001b]11;rgb:") })
    }

    @Test
    fun surrogateEmojiWordBoundsAndMultiLineSelectionWorkCleanly() {
        val emulator = TerminalEmulator(initialCols = 40, initialRows = 6)
        val input = "echo 🚀 opencode\r\n/workspaces/codespace-ssh".toByteArray(Charsets.UTF_8)
        emulator.feed(input, input.size)

        val snap = emulator.snapshot()
        // 🚀 (U+1F680) should occupy 1 codePoint cell at col 5, space at col 6, 'o' at col 7
        assertEquals(0x1F680, snap.screen[0].cells[5].codePoint)
        assertEquals('o'.code, snap.screen[0].cells[7].codePoint)

        val (ws, we) = TerminalEmulator.findWordBounds(snap.screen[0], 10)
        assertEquals("opencode", TerminalEmulator.extractSelection(snap.screen, 0, ws, 0, we))

        val multi = TerminalEmulator.extractSelection(snap.screen, 0, ws, 1, 10)
        assertEquals("opencode\n/workspaces", multi)
    }

    @Test
    fun snapshotLineAccessAndSelectionAcrossScrollbackWorkCorrectly() {
        val emulator = TerminalEmulator(initialCols = 20, initialRows = 8)
        val blankSnap = emulator.snapshot()
        assertFalse(blankSnap.hasNonBlankContent)

        val payload = (1..10).joinToString("\r\n") { "line$it" }.toByteArray(Charsets.UTF_8)
        emulator.feed(payload, payload.size)

        val snap = emulator.snapshot()
        assertTrue(snap.hasNonBlankContent)
        assertTrue(snap.scrollback.isNotEmpty())
        assertEquals(snap.scrollback.size + snap.screen.size, snap.totalLineCount)
        assertEquals(snap.scrollback[0], snap.lineAt(0))
        assertEquals(snap.screen.last(), snap.lineAt(snap.totalLineCount - 1))

        val selected = snap.extractSelection(
            startRow = 0,
            startCol = 0,
            endRow = snap.totalLineCount - 1,
            endCol = 5
        )
        assertTrue(selected.startsWith("line1\nline2"))
        assertTrue(selected.endsWith("line10"))
    }

    @Test
    fun snapshotTracksLastActiveScreenRowAndLockFreeBracketedPaste() {
        val emulator = TerminalEmulator(initialCols = 40, initialRows = 20)
        assertFalse(emulator.isBracketedPasteMode)
        assertEquals(0, emulator.snapshot().lastActiveScreenRow)

        val payload = "\u001b[?2004hrow0\r\nrow1\r\nrow2$ ".toByteArray(Charsets.UTF_8)
        emulator.feed(payload, payload.size)

        assertTrue(emulator.isBracketedPasteMode)
        val snap = emulator.snapshot()
        assertEquals(2, snap.cursorRow)
        assertEquals(2, snap.lastActiveScreenRow)

        val disablePayload = "\u001b[?2004l".toByteArray(Charsets.UTF_8)
        emulator.feed(disablePayload, disablePayload.size)
        assertFalse(emulator.isBracketedPasteMode)
    }
}
