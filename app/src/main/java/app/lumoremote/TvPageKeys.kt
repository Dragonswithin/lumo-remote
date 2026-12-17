/**
 * Maps handset navigation into Android browser keys. Pure lookups on any thread, no persistence or
 * device access. Unknown keys are dropped so they cannot reach the TV as SmartCast commands.
 */
package app.lumoremote

import android.view.KeyEvent

internal fun tvPageKey(action: String): Int? =
    when (action) {
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "ok" -> KeyEvent.KEYCODE_ENTER
        "tab", "shift-tab" -> KeyEvent.KEYCODE_TAB
        "back" -> KeyEvent.KEYCODE_ESCAPE
        else -> null
    }
