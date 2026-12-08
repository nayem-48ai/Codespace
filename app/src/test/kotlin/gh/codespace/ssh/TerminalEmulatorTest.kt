package gh.codespace.ssh.ssh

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
}
