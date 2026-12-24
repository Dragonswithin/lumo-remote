/**
 * Checks the saved placement of the remote and its mirrored rows on the JVM. Storage is in memory.
 * A failed save must keep the phone's previous choice.
 */
package app.lumoremote

import androidx.compose.ui.unit.LayoutDirection
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class RemotePlacementTest {
    private val file = MemoryFile()
    private val both = RemotePlacement(flipped = true, bottom = true)
    private fun open() = DeviceStore(file, { "fixture" }, { null }, {})

    @Test
    fun startsNormalAndSurvivesARestartWithoutDisturbingCommands() {
        val store = open()
        val original = publicDevices(store.snapshot())
        assertEquals(RemotePlacement(), original.placement)
        val revision = store.revision
        assertEquals(original.copy(placement = both), store.savePlacement(both))
        assertEquals(revision, store.revision)
        assertEquals(both, publicDevices(open().snapshot()).placement)
        file.fail = true
        assertThrows(IOException::class.java) { store.savePlacement(RemotePlacement()) }
        assertEquals(both, publicDevices(open().snapshot()).placement)
    }

    @Test
    fun flippingSwapsTheSidesInEitherReadingDirection() {
        for (direction in LayoutDirection.entries) {
            assertEquals(direction, direction.flipped(false))
            assertNotEquals(direction, direction.flipped(true))
            assertEquals(direction, direction.flipped(true).flipped(true))
        }
    }
}
