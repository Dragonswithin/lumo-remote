/**
 * Decides which apps Lumo offers on a Samsung TV, and opens one. The TV's own list is used when it
 * sends one. Any other TV gets Lumo's common apps, without those the TV says it does not have.
 * TVs differ in whether they open an app over HTTPS or over the remote channel, so Lumo asks one
 * way, checks what the TV says about the app, and then asks the other way. Calls block a worker
 * for several seconds. Nothing is kept in memory or saved. Channel errors propagate, and an HTTPS
 * error only means that the TV did not answer. Leaving the TV stops remaining probes and fallbacks.
 */
package app.lumoremote

/** [complete] is true for the TV's own list. Lumo's list covers only common apps. */
internal data class SamsungAppList(val apps: List<SamsungApp>, val complete: Boolean)

/**
 * Common apps with the IDs that TVs know them by. An ID can differ by TV year and country, so an
 * app may have several. Samsung's app store names the app behind each number.
 */
internal val commonSamsungApps: Map<String, List<String>> =
    mapOf(
        "Amazon Music" to listOf("3201710014874"),
        "Apple Music" to listOf("3201908019041"),
        "Apple TV" to listOf("3201807016597"),
        "Crunchyroll" to listOf("3202302030097"),
        "DAZN" to listOf("3201806016390"),
        "Deezer" to listOf("3201608010191"),
        "discovery+" to listOf("3201803015944"),
        "Disney+" to listOf("3201901017640", "3202204027038", "3202009021709"),
        "ESPN" to listOf("3201708014618"),
        "HBO Max" to listOf("3202301029760"),
        "Hulu" to listOf("3201601007625", "LBUAQX1exg.Hulu"),
        "Internet" to listOf("3202010022079", "org.tizen.browser"),
        "Jellyfin" to listOf("3202007021208"),
        "Netflix" to listOf("3201907018807", "11101200001"),
        "Paramount+" to listOf("3201710014981", "3202110025305"),
        "Peacock" to listOf("3202006020991", "gzcc4LRFBF.Peacock"),
        "Plex" to listOf("3201512006963"),
        "Pluto TV" to listOf("3201808016802"),
        "Prime Video" to listOf("3201910019365", "3201512006785"),
        "Sling TV" to listOf("3201707014448"),
        "Spotify" to listOf("3201606009684"),
        "Tubi" to listOf("3201504001965"),
        "Twitch" to listOf("3202203026841"),
        "YouTube" to listOf("111299001912"),
        "YouTube TV" to listOf("3201707014489", "PvWgqxV3Xa.YouTubeTV"),
    )

internal class SamsungApps(
    private val ownApps: (PairedDevice) -> List<SamsungApp>,
    private val launch: (PairedDevice, SamsungApp) -> Unit,
    private val tv: (Endpoint) -> SamsungTv,
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    fun list(device: PairedDevice, active: () -> Boolean = { true }): SamsungAppList {
        val endpoint = device.samsung()
        requireInput(active()) { Guidance(R.string.issue_remote_changed) }
        val own =
            ownApps(device).filter(SamsungProtocol::validApp).distinctBy { it.id }.sortedBy { it.name.lowercase() }
        if (own.isNotEmpty()) return SamsungAppList(own, complete = true)
        return SamsungAppList(installed(tv(endpoint), active), complete = false)
    }

    /** True once the TV says that the app is on its screen. False when Lumo could not confirm it. */
    fun open(device: PairedDevice, app: SamsungApp, current: () -> PairedDevice? = { device }): Boolean {
        requireInput(SamsungProtocol.validApp(app)) { Guidance(R.string.issue_unknown_pin_app) }
        val active = { current() != null }
        requireInput(active()) { Guidance(R.string.issue_remote_changed) }
        val television = tv(device.samsung())
        runCatching { television.openApp(app.id, ANSWER_MS) }
        if (settled(television, app.id, FIRST_CHECKS, active) == SamsungAppState.SHOWN) return true
        // Asking twice for the same app only brings it to the front again.
        // Another key may have opened a channel and renewed the pairing token during the HTTPS wait.
        launch(requireInputValue(current()) { Guidance(R.string.issue_remote_changed) }, app)
        val state = settled(television, app.id, LAST_CHECKS, active)
        if (state == SamsungAppState.MISSING) unavailable(Guidance(R.string.samsung_no_app))
        return state == SamsungAppState.SHOWN
    }

    /** All common apps when the TV gives no useful answer or claims to have none of them. */
    private fun installed(television: SamsungTv, active: () -> Boolean): List<SamsungApp> {
        val found = mutableListOf<SamsungApp>()
        for ((name, ids) in commonSamsungApps) {
            for (id in ids) {
                requireInput(active()) { Guidance(R.string.issue_remote_changed) }
                val state = state(television, id) ?: return common()
                if (state == SamsungAppState.MISSING) continue
                found += app(name, id)
                break
            }
        }
        return found.ifEmpty(::common)
    }

    private fun common() = commonSamsungApps.map { (name, ids) -> app(name, ids.first()) }

    /** Only apps that belong to the TV itself start as native ones. */
    private fun app(name: String, id: String) = SamsungApp(id, name, deepLink = !id.startsWith("org.tizen."))

    /** Gives an app time to appear. Any other answer than HIDDEN would not change by waiting. */
    private fun settled(television: SamsungTv, id: String, checks: Int, active: () -> Boolean): SamsungAppState? {
        repeat(checks) {
            pause(CHECK_MS)
            requireInput(active()) { Guidance(R.string.issue_remote_changed) }
            val state = state(television, id)
            if (state != SamsungAppState.HIDDEN) return state
        }
        return SamsungAppState.HIDDEN
    }

    private fun state(television: SamsungTv, id: String) =
        runCatching { television.appState(id, ANSWER_MS) }.getOrNull()

    private companion object {
        const val ANSWER_MS = 2000
        const val CHECK_MS = 700L
        const val FIRST_CHECKS = 3
        const val LAST_CHECKS = 6
    }
}
