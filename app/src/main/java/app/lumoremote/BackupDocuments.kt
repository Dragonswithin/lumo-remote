/**
 * Owns settings-document activity results across rotation and remote reconnects. Each URI is used
 * once on the serial backup worker. Only the private archives and the chosen document are changed.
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
        requireInput(inventory.count > 0) { Guidance(R.string.backup_no_copies) }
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

    private fun copiesText(@PluralsRes id: Int, count: Int) =
        getApplication<Application>().resources.getQuantityString(id, count, count)

    fun exportTo(document: Uri) {
        pending++
        message = ""
        val resolver = getApplication<Application>().contentResolver
        transfers.export({ resolver.openOutputStream(document, "wt") }) { result ->
            pending--
            message = result.fold({
                inventory = it
                copiesText(R.plurals.backup_file_saved, it.count)
            }, { display(it.userMessage()) })
        }
    }

    fun importFrom(document: Uri) {
        pending++
        message = ""
        val resolver = getApplication<Application>().contentResolver
        transfers.import({ resolver.openInputStream(document) }) { result ->
            pending--
            message = result.fold({
                inventory = it.inventory
                if (it.added == 0 && it.loaded > 0) uiString(R.string.backup_file_nothing_new)
                else copiesText(R.plurals.backup_file_loaded, it.added)
            }, { display(it.userMessage()) })
        }
    }
}
