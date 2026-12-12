package gh.codespace.ssh.ui.screens

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/**
 * Native Android InputConnection host modeled directly on Termux's TerminalView input handling.
 * Uses InputType.TYPE_NULL so soft keyboards (Gboard, SwiftKey, Samsung Keyboard) deliver
 * raw key events, Backspace, Enter, and clipboard commits without text-buffer interference.
 */
class TerminalInputView(context: Context) : View(context) {

    var onSendBytes: (ByteArray) -> Unit = {}
    var onSendPrintable: (String) -> Unit = {}
    var onPasteText: (String) -> Unit = {}
    var onClipboardPaste: () -> Unit = {}
    var onSendTab: (extraShift: Boolean) -> Unit = {}
    var onSendArrow: (letter: Char, extraShift: Boolean, extraAlt: Boolean, extraCtrl: Boolean) -> Unit = { _, _, _, _ -> }
    var onSendCursorOrTilde: (codeNum: Int?, letter: Char, extraShift: Boolean, extraAlt: Boolean, extraCtrl: Boolean) -> Unit = { _, _, _, _, _ -> }
    var hasActiveModifiers: () -> Boolean = { false }
    var isCtrlActive: () -> Boolean = { false }
    var isAltActive: () -> Boolean = { false }
    var onConsumeModifiers: () -> Unit = {}

    private var composingLength = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Terminal keyboard input bridge"
    }

    fun focusAndShowKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (hasFocus() && windowToken != null) {
            imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            return
        }
        requestFocus()
        post {
            if (!hasFocus()) {
                requestFocus()
            }
            val lateImm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            lateImm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun hideSoftKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val raw = text?.toString().orEmpty()
                if (composingLength > 0) {
                    val delBytes = ByteArray(composingLength) { 0x7F }
                    onSendBytes(delBytes)
                    composingLength = 0
                }
                if (raw.isNotEmpty()) {
                    routeCommittedString(raw)
                }
                return true
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val raw = text?.toString().orEmpty()
                if (composingLength > 0) {
                    val delBytes = ByteArray(composingLength) { 0x7F }
                    onSendBytes(delBytes)
                    composingLength = 0
                }
                if (raw.isNotEmpty()) {
                    onSendPrintable(raw)
                    composingLength = raw.length
                }
                return true
            }

            override fun finishComposingText(): Boolean {
                composingLength = 0
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                val count = beforeLength.coerceAtLeast(1)
                val delBytes = ByteArray(count) { 0x7F }
                onSendBytes(delBytes)
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                return handleTerminalKeyEvent(event) || super.sendKeyEvent(event)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleTerminalKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean {
        val chars = event.characters
        if (!chars.isNullOrEmpty()) {
            routeCommittedString(chars)
            return true
        }
        return super.onKeyMultiple(keyCode, repeatCount, event)
    }

    private fun routeCommittedString(raw: String) {
        val isBulkOrMultilinePaste = raw.contains('\n') || raw.contains('\r') || raw.length > 32
        if (isBulkOrMultilinePaste && !hasActiveModifiers()) {
            onPasteText(raw)
        } else {
            onSendPrintable(raw)
        }
    }

    private fun handleTerminalKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_MULTIPLE) {
            val chars = event.characters
            if (!chars.isNullOrEmpty()) {
                routeCommittedString(chars)
                return true
            }
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false

        val ctrl = event.isCtrlPressed || isCtrlActive()
        val alt = event.isAltPressed || isAltActive()
        val shift = event.isShiftPressed

        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE -> return false

            KeyEvent.KEYCODE_SHIFT_LEFT,
            KeyEvent.KEYCODE_SHIFT_RIGHT,
            KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_ALT_LEFT,
            KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT,
            KeyEvent.KEYCODE_META_RIGHT -> return false

            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                onConsumeModifiers()
                onSendBytes(if (alt) byteArrayOf(0x1B, 0x0D) else byteArrayOf(0x0D))
                return true
            }

            KeyEvent.KEYCODE_DEL -> {
                onConsumeModifiers()
                onSendBytes(if (alt) byteArrayOf(0x1B, 0x7F) else byteArrayOf(0x7F))
                return true
            }

            KeyEvent.KEYCODE_FORWARD_DEL -> {
                onSendCursorOrTilde(3, ' ', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_TAB -> {
                onSendTab(shift)
                return true
            }

            KeyEvent.KEYCODE_ESCAPE -> {
                onConsumeModifiers()
                onSendBytes(byteArrayOf(0x1B))
                return true
            }

            KeyEvent.KEYCODE_PASTE -> {
                onConsumeModifiers()
                onClipboardPaste()
                return true
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                onSendArrow('A', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                onSendArrow('B', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                onSendArrow('C', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onSendArrow('D', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_MOVE_HOME -> {
                onSendCursorOrTilde(null, 'H', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_MOVE_END -> {
                onSendCursorOrTilde(null, 'F', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_PAGE_UP -> {
                onSendCursorOrTilde(5, ' ', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_PAGE_DOWN -> {
                onSendCursorOrTilde(6, ' ', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_INSERT -> {
                onSendCursorOrTilde(2, ' ', shift, alt, ctrl)
                return true
            }

            KeyEvent.KEYCODE_F1 -> {
                onConsumeModifiers(); onSendBytes("\u001bOP".toByteArray(Charsets.US_ASCII)); return true
            }
            KeyEvent.KEYCODE_F2 -> {
                onConsumeModifiers(); onSendBytes("\u001bOQ".toByteArray(Charsets.US_ASCII)); return true
            }
            KeyEvent.KEYCODE_F3 -> {
                onConsumeModifiers(); onSendBytes("\u001bOR".toByteArray(Charsets.US_ASCII)); return true
            }
            KeyEvent.KEYCODE_F4 -> {
                onConsumeModifiers(); onSendBytes("\u001bOS".toByteArray(Charsets.US_ASCII)); return true
            }
            KeyEvent.KEYCODE_F5 -> {
                onSendCursorOrTilde(15, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F6 -> {
                onSendCursorOrTilde(17, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F7 -> {
                onSendCursorOrTilde(18, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F8 -> {
                onSendCursorOrTilde(19, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F9 -> {
                onSendCursorOrTilde(20, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F10 -> {
                onSendCursorOrTilde(21, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F11 -> {
                onSendCursorOrTilde(23, ' ', shift, alt, ctrl); return true
            }
            KeyEvent.KEYCODE_F12 -> {
                onSendCursorOrTilde(24, ' ', shift, alt, ctrl); return true
            }

            KeyEvent.KEYCODE_SPACE -> {
                if (ctrl) {
                    onConsumeModifiers()
                    onSendBytes(byteArrayOf(0x00))
                    return true
                }
                onSendPrintable(" ")
                return true
            }
        }

        if (ctrl && event.keyCode == KeyEvent.KEYCODE_V) {
            onConsumeModifiers()
            onClipboardPaste()
            return true
        }

        if (ctrl) {
            val baseChar = event.getUnicodeChar(0)
            if (baseChar > 0) {
                val upper = baseChar.toChar().uppercaseChar()
                if (upper in '@'..'_' || upper in 'A'..'Z') {
                    onConsumeModifiers()
                    onSendBytes(byteArrayOf((upper.code and 0x1F).toByte()))
                    return true
                }
            }
        }

        val unicode = event.getUnicodeChar(event.metaState)
        if (unicode > 0) {
            val str = String(Character.toChars(unicode))
            if (alt && !isAltActive()) {
                onConsumeModifiers()
                onSendBytes(byteArrayOf(0x1B) + str.toByteArray(Charsets.UTF_8))
            } else {
                onSendPrintable(str)
            }
            return true
        }
        return false
    }
}
