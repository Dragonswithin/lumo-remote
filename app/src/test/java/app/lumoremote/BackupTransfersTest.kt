/**
 * Queues document callbacks before and after a simulated screen reload on a JVM worker.
 * Uses memory files and streams only. Missing bytes, repeated opens or lost feedback fail JUnit.
 */
package app.lumoremote

import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class BackupTransfersTest {
    private val work = ArrayDeque<Runnable>()
    private val replies = ArrayDeque<Runnable>()
    private val library = BackupLibrary(MemoryFile(), MemoryFile(), MemoryFile())
    private val transfers = BackupTransfers(Executor(work::addLast), Executor(replies::addLast)) { library }
    private val tv = TvBackupFixture()

    private fun drain() {
        while (work.isNotEmpty() || replies.isNotEmpty()) {
            while (work.isNotEmpty()) work.removeFirst().run()
            while (replies.isNotEmpty()) replies.removeFirst().run()
        }
    }

    @Test
    fun exportReturnedBeforeDuringOrAfterReloadWritesExactlyOnce() {
        val single = library.tv.save(tv.save())
        for (phase in 0..2) {
            var opens = 0
            var received = 0
            val output = ByteArrayOutputStream()
            fun submit() = transfers.export({ opens++; output }) { received += it.getOrThrow().count }
            if (phase == 0) submit()
            work.addLast { library.inventory() }
            if (phase == 1) submit()
            drain()
            if (phase == 2) submit()
            drain()
            assertEquals(1, opens)
            assertEquals(1, received)
            assertEquals(single, decodeBackupFile(output.toByteArray()).copies.getValue(WifiDevice.TV).single())
        }
    }

    @Test
    fun loadBeforeDuringOrAfterReloadSurvivesOfflineStateAndRefreshesInventory() {
        for (phase in 0..2) {
            val another = tv.save()
            val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(another)))
            var opens = 0
            var updated: BackupImport? = null
            fun submit() = transfers.import({ opens++; bytes.inputStream() }) { updated = it.getOrThrow() }
            if (phase == 0) submit()
            work.addLast { library.inventory() }
            if (phase == 1) submit()
            drain()
            if (phase == 2) submit()
            drain()
            assertEquals(1, opens)
            assertEquals(1, updated?.added)
            assertTrue(another in checkNotNull(updated).inventory.tv)
            assertEquals(phase + 1, library.inventory().count)
        }
    }

    @Test
    fun onlyASoundbarCopyStillEnablesAndFillsTheCombinedFile() {
        val type = WifiDevice.SOUNDBAR
        val owner = BackupProfile(type, "b".repeat(64), "Soundbar", "a".repeat(64))
        val copy = library.bar.save(SettingsCopy(
            uid(), owner, 1000L, CopyKind.SAVED, "",
            listOf(SavedSetting(type, "audio/bass", "Bass", ControlKind.RANGE, "1")), 0,
        ))
        val output = ByteArrayOutputStream()
        transfers.export({ output }) { assertEquals(1, it.getOrThrow().count) }
        drain()
        assertEquals(copy, decodeBackupFile(output.toByteArray()).copies.getValue(type).single())
        assertTrue(library.inventory().tv.isEmpty())
    }

    @Test
    fun providerFailuresAreReportedIndependentOfAnyScreenLifetime() {
        library.tv.save(tv.save())
        val messages = mutableListOf<Int>()
        transfers.export({ null }) { messages += it.exceptionOrNull()!!.userMessage().id }
        transfers.import({ null }) { messages += it.exceptionOrNull()!!.userMessage().id }
        drain()
        assertEquals(listOf(R.string.backup_file_write_failed, R.string.backup_file_invalid), messages)
    }
}
