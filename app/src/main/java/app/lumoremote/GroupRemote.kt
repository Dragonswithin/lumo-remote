/**
 * Fans a key out to the selected devices on a bounded pool. The calling worker waits for every
 * acknowledgment. A failed member has its own result. This class holds no pairing state.
 */
package app.lumoremote

import java.util.concurrent.ExecutorService

internal data class Delivery(val id: String, val error: String?)

internal class GroupRemote(
    private val transport: DeviceTransport,
    private val workers: ExecutorService,
) {
    fun send(members: List<PairedDevice>, key: String): List<Delivery> {
        require(members.size >= 2 && key in groupKeys) { "Choose a group power or volume command." }
        return members
            .map { member ->
                workers.submit<Delivery> {
                    try {
                        member.connect(transport).key(key, member.kind)
                        Delivery(member.id, null)
                    } catch (e: Exception) {
                        Delivery(member.id, e.message ?: "Device unreachable.")
                    }
                }
            }
            .map { it.get() }
    }
}
