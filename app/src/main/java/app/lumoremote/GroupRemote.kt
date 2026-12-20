/**
 * Fans a key out to the selected devices on a bounded pool. The calling worker waits for every
 * acknowledgment. A failed member has its own result. This class holds no pairing state.
 */
package app.lumoremote

import java.util.concurrent.ExecutorService

internal data class Delivery(val id: String, val error: Guidance?, val memorySaved: Boolean = true)

internal data class GroupResult(
    val action: String = "",
    val busy: Boolean = false,
    val deliveries: List<Delivery> = emptyList(),
    val target: DeviceGroup? = null,
)

internal class GroupRemote(
    private val transport: DeviceTransport,
    private val workers: ExecutorService,
    private val standby: SoundbarStandby,
) {
    fun send(
        members: List<PairedDevice>,
        key: String,
        target: DeviceGroup,
        tvPower: ((PairedDevice, DevicePower) -> PowerResult)? = null,
    ): List<Delivery> {
        requireInput(
            members.isNotEmpty() && (!target.everyone || members.size >= 2) && key in groupKeys &&
                members.size == target.members.size && members.map { it.id }.toSet() == target.members
        ) {
            Guidance(R.string.issue_group_action)
        }
        return members
            .map { member ->
                workers.submit<Delivery> {
                    try {
                        if (tvPower != null && member.kind == "tv" && key.startsWith("power-")) {
                            val wanted = if (key == "power-on") DevicePower.ON else DevicePower.OFF
                            Delivery(member.id, null, tvPower(member, wanted).memorySaved)
                        } else {
                            standby.send(member.id, member.kind, member.connect(transport), key)
                            Delivery(member.id, null)
                        }
                    } catch (e: Exception) {
                        Delivery(member.id, e.userMessage())
                    }
                }
            }
            .map { it.get() }
    }
}
