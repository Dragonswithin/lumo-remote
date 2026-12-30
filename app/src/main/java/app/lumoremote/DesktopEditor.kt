/**
 * Connects the foreground Android input method to the desktop model on main. Only unfinished
 * composition lives in Android's editable buffer. Committed input is handed off once and never
 * placed in the view hierarchy, autofill, accessibility text or saved state. Old input connections
 * become inert on detach. Unsupported control input stays local. No I/O or blocking work.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText

// Compose creates this editor only for an active desktop. XML inflation cannot supply its owner.
@SuppressLint("ViewConstructor")
internal class DesktopEditor(context: Context, private val model: DesktopKeyboard) : View(context) {
    private var editor: Connection? = null

    init {
        isFocusableInTouchMode = true
        isClickable = true
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) {
            importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        contentDescription = context.getString(R.string.desktop_type)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { if (isAttachedToWindow && model.showing) open() }
    }

    private fun open() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    override fun performClick(): Boolean {
        super.performClick()
        open()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = EditText::class.java.name
        info.isEditable = true
        info.isPassword = true
    }

    private fun forget() {
        model.lift()
        editor?.discard()
        editor = null
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        if (!gainFocus) forget()
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            model.lift()
            editor?.discard()
        }
    }

    override fun onDetachedFromWindow() {
        forget()
        super.onDetachedFromWindow()
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): BaseInputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        editor?.discard()
        return Connection().also { editor = it }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!model.showing || !isFocused || !hasWindowFocus()) return false
        val key = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> "BACKSPACE"
            KeyEvent.KEYCODE_FORWARD_DEL -> "DELETE"
            KeyEvent.KEYCODE_DPAD_UP -> "UP"
            KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"
            KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "RIGHT"
            KeyEvent.KEYCODE_ENTER -> "ENTER"
            KeyEvent.KEYCODE_TAB -> "TAB"
            KeyEvent.KEYCODE_ESCAPE -> "ESC"
            else -> null
        }
        if (key != null) {
            if (event.repeatCount == 0) {
                if (key in repeatingKeys && model.ready) model.press(key) else model.key(key)
            }
            return true
        }
        val code = event.unicodeChar
        if (!Character.isValidCodePoint(code) || Character.isISOControl(code)) return super.onKeyDown(keyCode, event)
        model.text(String(Character.toChars(code)))
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        model.lift()
        return super.onKeyUp(keyCode, event)
    }

    private inner class Connection : BaseInputConnection(this@DesktopEditor, true) {
        private val current get() =
            editor === this && isAttachedToWindow && isFocused && hasWindowFocus() && model.showing

        fun discard() {
            editable?.clear()
        }

        override fun closeConnection() {
            if (editor === this) forget()
            discard()
            super.closeConnection()
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
            current && super.setComposingText(text, newCursorPosition)

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!current) return false
            val value = text?.toString().orEmpty()
            discard()
            when (value) {
                "\n", "\r", "\r\n" -> model.key("ENTER")
                "\t" -> model.key("TAB")
                else -> model.text(value)
            }
            return true
        }

        override fun finishComposingText(): Boolean {
            if (current && !editable.isNullOrEmpty()) commitText(editable.toString(), 1)
            return super.finishComposingText()
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (!current) return false
            if (!editable.isNullOrEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
            // No surrounding text is exposed to the IME. Only a deliberate single delete
            // has an unambiguous meaning in a possibly secret field on the TV.
            when {
                beforeLength == 1 && afterLength == 0 -> model.key("BACKSPACE")
                beforeLength == 0 && afterLength == 1 -> model.key("DELETE")
                else -> return false
            }
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            if (!current) return false
            if (!editable.isNullOrEmpty()) return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            return deleteSurroundingText(beforeLength, afterLength)
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            if (!current) return false
            model.key("ENTER")
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean = current && dispatchKeyEvent(event)
    }

    private companion object {
        val repeatingKeys = setOf("BACKSPACE", "DELETE", "LEFT", "RIGHT", "UP", "DOWN")
    }
}
