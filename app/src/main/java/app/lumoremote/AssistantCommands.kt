/**
 * Defines what a phone assistant may do and runs it against the selected TV. AssistantService
 * calls assist on each function's worker, the same one the matching on-screen control uses, so an
 * app launch never delays a key press. assets/assistant_functions.xml describes these functions to
 * Android and must list the same names, arguments and keys.
 *
 * Results are short JSON text for the assistant and contain no addresses, serials or credentials.
 * Nothing here persists data. Pairing, settings, resets and the TV's Menu key are left out because
 * the caller can't see the TV. Invalid requests and device failures throw with the app's usual
 * guidance. A key whose reply was lost is never sent again.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject

/** argument is the one required text field, if any. */
internal enum class AssistantFunction(val id: String, val worker: RemoteWorker, val argument: String? = null) {
    STATUS("readTvStatus", RemoteWorker.READ),
    INPUT("switchTvInput", RemoteWorker.MUTATION, "input"),
    APP("openTvApp", RemoteWorker.LAUNCH, "app"),
    PRESS("pressTvKey", RemoteWorker.KEY, "key"),
    TYPE("typeOnTv", RemoteWorker.KEY, "text"),
    POWER("setTvPower", RemoteWorker.KEY, "power"),
    VOLUME("changeVolume", RemoteWorker.VOLUME, "direction"),
}

/** The optional number of volume steps. Android reports 0 for a missing number. */
internal const val ASSISTANT_STEPS = "steps"
internal const val MAX_ASSISTANT_STEPS = 5

internal val assistantKeys = listOf(
    "up", "down", "left", "right", "ok", "back", "home", "exit", "info",
    "play", "pause", "seek-forward", "seek-back", "channel-up", "channel-down",
)

private val assistantPower = mapOf("on" to DevicePower.ON, "off" to DevicePower.OFF)

private fun spoken(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

/** An exact name wins, then a single partial match. Several matches name the choices. */
internal fun <T> pickByName(choices: List<T>, wanted: String, missing: Guidance, names: (T) -> List<String>): T {
    val text = spoken(wanted)
    requireInput(text.isNotEmpty()) { missing }
    val exact = choices.filter { choice -> names(choice).any { spoken(it) == text } }
    val matches = exact.ifEmpty { choices.filter { choice -> names(choice).any { text in spoken(it) } } }
    requireInput(matches.isNotEmpty()) { missing }
    return matches.singleOrNull()
        ?: invalidInput(guidance(R.string.assistant_ambiguous, matches.take(5).joinToString { names(it).first() }))
}

internal fun pickInput(inputs: List<TvInput>, wanted: String): TvInput =
    pickByName(
        inputs.filter { it.availableOnRemote }.withDistinctLabels(), wanted, Guidance(R.string.issue_select_input),
    ) { listOf(it.label, it.name, it.id) }

internal fun assistantStatus(state: TvState): JSONObject =
    json(
        "power" to "on",
        "input" to state.selected?.label,
        "app" to state.appName.takeIf { state.smartCast },
        "inputs" to JSONArray(state.inputs.filter { it.availableOnRemote }.withDistinctLabels().map { it.label }),
    )

internal fun volumeSteps(direction: String, steps: Long): Int {
    requireInput(direction in volumeActions) { Guidance(R.string.issue_volume_action) }
    requireInput(steps in 0..MAX_ASSISTANT_STEPS) { guidance(R.string.assistant_steps, MAX_ASSISTANT_STEPS) }
    // Mute is a toggle. Repeating it would undo the request.
    return if (direction == "mute") 1 else steps.coerceAtLeast(1).toInt()
}

/** Whether the output moved as asked. A device can accept a press without acting on it. */
internal fun volumeConfirmed(direction: String, steps: Int, before: VolumeReading?, after: VolumeReading?): Boolean {
    if (before == null || after == null) return false
    if (direction == "mute") return after.muted != before.muted
    val level = before.level ?: return false
    val change = if (direction == "up") steps else -steps
    return after.level == (level + change).coerceIn(0, before.maximum)
}

/** Only the TV chosen in the app. An assistant never switches remotes or controls a group. */
internal fun assistantTv(roster: DeviceRoster): RemoteDevice =
    requireInputValue(roster.current?.takeIf { it.kind == "tv" }) { Guidance(R.string.assistant_choose_tv) }

internal fun RemoteBackend.assist(
    function: AssistantFunction,
    argument: String,
    steps: Long,
    active: () -> Boolean,
): JSONObject {
    val tv = assistantTv(roster()).id
    return when (function) {
        AssistantFunction.STATUS -> {
            val power = readPower(tv, "tv", active).state
            if (power == DevicePower.OFF) json("power" to "off") else assistantStatus(tvState(tv, active = active))
        }
        AssistantFunction.INPUT -> {
            val input = pickInput(device(tv, "tv").whileActive(active).inputs(), argument)
            val confirmed = input(tv, input.id)
            if (confirmed) screens.restored(tv)
            json("input" to input.label, "confirmed" to confirmed)
        }
        AssistantFunction.APP -> {
            val app = pickByName(homeChoices().apps, argument, Guidance(R.string.issue_select_app)) {
                listOf(it.label, it.id)
            }
            json("app" to app.label, "confirmed" to launch(tv, app.id))
        }
        AssistantFunction.PRESS -> {
            requireInput(argument in assistantKeys) { Guidance(R.string.assistant_key) }
            press(tv, "tv", argument)
            json("key" to argument, "sent" to true)
        }
        AssistantFunction.TYPE -> {
            device(tv, "tv").type(argument)
            json("characters" to argument.length, "sent" to true)
        }
        AssistantFunction.POWER -> {
            val wanted = requireInputValue(assistantPower[argument]) { Guidance(R.string.assistant_power) }
            val shown = if (wanted == DevicePower.OFF) runCatching { tvState(tv).selected }.getOrNull() else null
            val link = requestPower(tv, "tv", wanted, shown).link
            // One attempt is enough here. The open remote keeps following the soundbar itself.
            if (link != null) RemoteWorker.LINKED_POWER.executor.execute { runCatching { followPower(link) { true } } }
            json("power" to argument, "sent" to true)
        }
        AssistantFunction.VOLUME -> changeVolume(tv, argument, volumeSteps(argument, steps), active)
    }
}

private fun RemoteBackend.changeVolume(tv: String, action: String, steps: Int, active: () -> Boolean): JSONObject {
    requireInput(readPower(tv, "tv", active).state == DevicePower.ON) { Guidance(R.string.issue_tv_off) }
    val before = tvRemoteVolume(tv, tvLocked = false, previous = null, active)
    repeat(steps) {
        if (!active()) return@repeat
        val result = volume(tv, action, tvLocked = false)
        (result.soundbarError ?: result.televisionError)?.let(::unavailable)
    }
    val after = tvRemoteVolume(tv, tvLocked = false, previous = before, active)?.reading
    return json(
        "previous" to before?.reading?.level,
        "volume" to after?.level,
        "maximum" to after?.maximum,
        "muted" to after?.muted,
        "confirmed" to volumeConfirmed(action, steps, before?.reading, after),
    )
}
