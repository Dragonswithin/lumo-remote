/**
 * Fans a key out to the selected devices on a bounded pool. The calling worker waits for every
 * acknowledgment. A failed member has its own result. This class holds no pairing state.
 */
package app.lumoremote

import java.util.concurrent.ExecutorService

internal data class Delivery(val id: String, val error: Guidance?)

internal data class GroupResult(
    val action: String = "",
    val busy: Boolean = false,
    val deliveries: List<Delivery> = emptyList(),
)

internal class GroupRemote(
    private val transport: DeviceTransport,
    private val workers: ExecutorService,
) {
    fun send(members: List<PairedDevice>, key: String): List<Delivery> {
        requireInput(members.size >= 2 && key in groupKeys) {
            Guidance(R.string.issue_group_action)
        }
        return members
            .map { member ->
                workers.submit<Delivery> {
                    try {
                        member.connect(transport).key(key, member.kind)
                        Delivery(member.id, null)
                    } catch (e: Exception) {
                        Delivery(member.id, e.userMessage())
                    }
                }
            }
            .map { it.get() }
    }
}
