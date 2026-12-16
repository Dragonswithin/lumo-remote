/**
 * Owns one in-memory network form for the selected settings screen on main. It never touches a
 * device or file. Invalid or stale drafts cannot be submitted. Only a reviewed change may leave.
 */
package app.lumoremote

import androidx.compose.runtime.*

internal data class IpEdit(val original: IpSettings, val value: IpSettings, val reviewing: Boolean = false)

internal class IpEditor {
    var draft by mutableStateOf<IpEdit?>(null)
        private set
    var error by mutableStateOf<Guidance?>(null)
        private set

    fun open(current: IpSettings) {
        draft = IpEdit(current, current)
        error = null
    }

    fun edit(value: IpSettings) {
        val current = draft ?: return
        if (current.reviewing) return
        draft = current.copy(value = value)
        error = null
    }

    fun review() {
        val current = draft ?: return
        val value = if (current.value.automatic) current.original.copy(automatic = true) else current.value
        error = value.error()
        if (error == null && current.original != value) draft = current.copy(value = value, reviewing = true)
    }

    fun revise() {
        draft = draft?.copy(reviewing = false)
    }

    fun submission() = draft?.takeIf { it.reviewing && it.value != it.original && it.value.error() == null }

    fun close() {
        draft = null
        error = null
    }
}
