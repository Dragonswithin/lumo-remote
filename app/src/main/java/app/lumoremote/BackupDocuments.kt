/**
 * Owns settings-document activity results across rotation and remote reconnects. Each URI is used
 * once on the serial backup worker. Loading changes only the private archives and, through
 * ShortcutBackup and PreferenceBackup, the saved shortcuts, pins and app settings. Saving
 * changes only the chosen document.
 * File errors surface independently of device status, including when no device is online.
 */
package app.lumoremote

import android.app.Application
import android.net.Uri
import androidx.annotation.PluralsRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executor

internal class BackupTransfers(
    private val worker: Executor,
    private val main: Executor,
    private val library: () -> BackupLibrary,
) {
    fun export(open: () -> OutputStream?, result: (Result<BackupInventory>) -> Unit) = submit(result) {
        val inventory = library().inventory()
        requireInput(!inventory.empty) { Guidance(R.string.backup_no_copies) }
        val bytes = inventory.encode()
        try {
            checkNotNull(open()).use { it.write(bytes) }
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_file_write_failed))
        }
        inventory
    }

    fun import(open: () -> InputStream?, result: (Result<BackupImport>) -> Unit) = submit(result) {
        val bytes = try {
            checkNotNull(open()).use { it.limited(BACKUP_FILE_MAX_BYTES) { IllegalArgumentException() } }
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_file_invalid))
        }
        library().merge(bytes)
    }

    private fun <T> submit(receive: (Result<T>) -> Unit, job: () -> T) {
        worker.execute {
            val result = try {
                Result.success(job())
            } catch (e: Exception) {
                Result.failure(e)
            }
            main.execute { receive(result) }
        }
    }
}

internal class BackupDocuments(app: Application) : AndroidViewModel(app) {
    private val transfers = BackupTransfers(RemoteWorker.BACKUPS.executor, app.mainExecutor) {
        RemoteBackend.get(app).library
    }
    var inventory by mutableStateOf(BackupInventory())
    private var pending by mutableIntStateOf(0)
    val busy get() = pending > 0
    var message by mutableStateOf("")
        private set

    /** Null for a zero count, so a result lists only what the file held or changed. */
    private fun counted(@PluralsRes id: Int, count: Int) =
        if (count == 0) null else getApplication<Application>().resources.getQuantityString(id, count, count)

    private fun saved(result: BackupInventory) = listOfNotNull(
        counted(R.plurals.backup_file_saved, result.count),
        counted(R.plurals.backup_file_links_saved, result.shortcuts.links.size),
        uiString(R.string.backup_file_pins_saved).takeIf {
            result.count + result.shortcuts.links.size == 0 && result.shortcuts.pins.isNotEmpty()
        },
        uiString(R.string.backup_file_preferences_saved).takeIf { !result.preferences.empty },
        counted(R.plurals.backup_file_links_skipped, result.shortcuts.skipped),
    ).joinToString(" ")

    private fun loaded(result: BackupImport): String {
        val links = result.shortcuts
        return listOfNotNull(
            uiString(R.string.backup_file_nothing_new).takeIf { !result.changed },
            counted(R.plurals.backup_file_loaded, result.added),
            counted(R.plurals.backup_file_links_loaded, links.added),
            uiString(R.string.backup_file_pins_loaded).takeIf { links.pinned },
            uiString(R.string.backup_file_preferences_loaded).takeIf { result.preferences },
            links.keyless.takeIf { it.isNotEmpty() }
                ?.let { uiString(R.string.backup_file_keys_needed, it.joinToString()) },
        ).joinToString(" ")
    }

    fun exportTo(document: Uri) {
        pending++
        message = ""
        val resolver = getApplication<Application>().contentResolver
        transfers.export({ resolver.openOutputStream(document, "wt") }) { result ->
            pending--
            message = result.fold({
                inventory = it
                saved(it)
            }, { display(it.userMessage()) })
        }
    }

    /** [refresh] runs on the main thread when the file changed an app setting. */
    fun importFrom(document: Uri, refresh: () -> Unit) {
        pending++
        message = ""
        val resolver = getApplication<Application>().contentResolver
        transfers.import({ resolver.openInputStream(document) }) { result ->
            pending--
            message = result.fold({
                inventory = it.inventory
                if (it.preferences) refresh()
                loaded(it)
            }, { display(it.userMessage()) })
        }
    }
}
