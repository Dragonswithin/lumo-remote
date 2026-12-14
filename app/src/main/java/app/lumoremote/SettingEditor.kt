/**
 * Owns one settings editor in its screen ViewModel on the main thread. Drafts stay in memory across
 * recreation. Validation errors never schedule device work. Rejected edits stay open to correct.
 */
package app.lumoremote

import androidx.compose.runtime.*

internal class SettingEditor {
    private var control by mutableStateOf<LocatedControl?>(null)
    var input by mutableStateOf("")
        private set

    var error by mutableStateOf<Guidance?>(null)
        private set

    var submitting by mutableStateOf(false)
        private set

    fun isOpen(folder: String, entry: MenuEntry) =
        control?.let { it.folder == folder && it.entry.name == entry.name } == true

    fun open(folder: String, entry: MenuEntry) {
        control = LocatedControl(folder, entry)
        input = if (entry.kind == ControlKind.ACTION) "" else entry.value.orEmpty()
        error = null
    }

    fun edit(value: String) {
        if (submitting) return
        input = value.take(128)
        error = null
    }

    fun close() {
        control = null
        submitting = false
        input = ""
        error = null
    }

    fun beginWrite(item: LocatedControl) {
        if (isOpen(item.folder, item.entry)) submitting = true
    }

    fun reject(reason: Guidance): Boolean {
        if (!submitting) return false
        if (reason.id == R.string.issue_picture_context) {
            close()
            return false
        }
        submitting = false
        error = reason
        return true
    }

    fun apply(entry: MenuEntry, accept: (String) -> Unit) {
        val selected = control ?: return
        if (submitting || entry.name != selected.entry.name) return
        error = entry.inputError(input)
        if (error == null) {
            accept(input)
            if (!submitting) close()
        }
    }
}

internal abstract class SettingsEditorModel(app: android.app.Application) : ScreenWorkerModel(app) {
    val editor = SettingEditor()
    var progress by mutableStateOf("")
        protected set

    var checkingWrite by mutableStateOf(false)
        protected set

    override fun clearDraft() {
        progress = ""
        checkingWrite = false
        editor.close()
    }

    protected fun titleOf(entry: MenuEntry) =
        entry.titleResource?.let { uiString(it) } ?: entry.label

    protected fun writeSetting(item: LocatedControl, write: () -> Unit, refresh: () -> Unit) {
        progress = uiString(R.string.applying_setting, titleOf(item.entry))
        checkingWrite = true
        editor.beginWrite(item)
        work(
            write,
            { error ->
                val reason = error.userMessage()
                if (!editor.reject(reason)) status = display(reason)
            },
        ) {
            editor.close()
            refresh()
        }
    }

    protected fun canApply(entry: MenuEntry, value: String): Boolean {
        if (busy) return false
        entry.inputError(value)?.let {
            status = display(it)
            return false
        }
        return true
    }
}
