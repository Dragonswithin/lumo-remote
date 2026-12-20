/**
 * Reads and modifies soundbar inputs and audio on workers. The handset level and controls
 * come from the same audio reply. Firmware errors propagate. Nothing is persisted here.
 */
package app.lumoremote

internal data class BarInput(val id: String, val source: String, val name: String) {
    val label = if (name.isBlank() || name == source) source else "$name · $source"
}

internal data class BarStatus(
    val input: String,
    val inputs: List<BarInput>,
    val controls: Map<String, MenuEntry>,
    val volume: VolumeReading,
) {
    val selected = inputs.singleOrNull { it.source == input } ?: inputs.singleOrNull { it.name == input && input != "" }
    val inputLabel = selected?.label ?: input
}

internal class Soundbar(private val device: Device) {
    fun inputs(): List<BarInput> {
        fun read(path: String) = device.get(path).items().mapNotNull {
            val id = it.string("CNAME")
            val source = it.string("NAME")
            if (id.isEmpty() || id == "current_input" || !safeDeviceText(source)) return@mapNotNull null
            val name = it.optJSONObject("VALUE")?.string("NAME")?.takeIf(::safeDeviceText).orEmpty()
            BarInput(id, source, name)
        }
        val live = try {
            read(BAR_AUDIO + "input")
        } catch (_: RemoteException) {
            emptyList()
        }
        return live.ifEmpty { read("/menu_native/static/audio_settings/input") }
    }

    fun status(cachedInputs: List<BarInput>? = null): BarStatus {
        val menu = Menus(device, "soundbar")
        val audio = menu.items("audio")
        val controls =
            audio.mapNotNull { (name, item) ->
                    if (name !in barSettings || item.live == null) return@mapNotNull null
                    val desc =
                        menu.describe("audio", name, item)
                            ?: MenuEntry(
                                name,
                                item.wire.string("NAME").ifEmpty { name },
                                writable(item.wire),
                                ControlKind.INFO,
                                item.wire.string("VALUE").takeIf(String::isNotEmpty),
                            )
                    name to desc
                }
                .toMap()
        return BarStatus(
            device.value(BAR_INPUT).toString(), cachedInputs ?: inputs(), controls, audio.volumeReading("soundbar"),
        )
    }

    fun input(id: String): Boolean {
        // Selecting a port uses its original firmware label even when the user renamed it.
        val match = inputs().singleOrNull { it.id == id }?.source ?: unavailable(Guidance(R.string.issue_bar_input))
        val current = device.leaf(BAR_INPUT)
        if (current.opt("VALUE") != match) device.modify(BAR_INPUT, current, match)
        val observed = device.value(BAR_INPUT)
        return observed == match
    }
}
