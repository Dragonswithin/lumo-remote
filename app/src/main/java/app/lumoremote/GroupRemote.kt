/**
 * Fans a key out to the selected devices on a bounded pool. The calling worker waits for each
 * result. A SmartCast device can acknowledge a command. A Samsung TV can already have the requested
 * power state or accept a send without acknowledging the result. Only SmartCast TVs are checked for
 * Eco Mode before power off. This class holds no pairing state.
 */
package app.lumoremote

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

internal data class Delivery(
    val id: String,
    val error: Guidance?,
    val memorySaved: Boolean = true,
    val already: Boolean = false,
)

internal data class GroupResult(
    val action: String = "",
    val busy: Boolean = false,
    val deliveries: List<Delivery> = emptyList(),
    val target: DeviceGroup? = null,
)

/** TVs of [target] that are on and in Eco Mode, held until the user confirms the power off. */
internal data class GroupEcoWarning(val target: DeviceGroup, val tvs: Set<String>)

internal class GroupRemote(
    private val transport: DeviceTransport,
    private val workers: ExecutorService,
    private val standby: SoundbarStandby,
) {
    /** IDs of the TVs that are on and in Eco Mode. One that fails or takes too long is left out. */
    fun inEcoMode(members: List<PairedDevice>, waitMs: Long = 2000L): Set<String> {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
        val timely = transport.whileActive { System.nanoTime() < end }
        val checks = members.filter { it.kind == "tv" && it.maker == DeviceMaker.VIZIO }.map { member ->
            Callable {
                val tv = member.connect(timely)
                val eco = tv.power() == DevicePower.ON && Menus(tv, "tv").browse("system").ecoReading()?.on == true
                member.id.takeIf { eco }
            }
        }
        return workers.invokeAll(checks, waitMs, TimeUnit.MILLISECONDS)
            .mapNotNull { runCatching { it.get() }.getOrNull() }
            .toSet()
    }

    fun send(
        members: List<PairedDevice>,
        key: String,
        target: DeviceGroup,
        samsungKey: ((PairedDevice) -> Boolean)? = null,
        tvPower: ((PairedDevice, DevicePower) -> Boolean)? = null,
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
                        if (member.maker == DeviceMaker.SAMSUNG) {
                            val send = requireInputValue(samsungKey) { Guidance(R.string.issue_group_action) }
                            Delivery(member.id, null, already = !send(member))
                        } else if (tvPower != null && member.kind == "tv" && key.startsWith("power-")) {
                            val wanted = if (key == "power-on") DevicePower.ON else DevicePower.OFF
                            Delivery(member.id, null, tvPower(member, wanted))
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
