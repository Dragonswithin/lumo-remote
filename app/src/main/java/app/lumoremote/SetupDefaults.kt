/**
 * Applies first-pairing defaults only after DeviceStore has committed the pairing. Runs on setup
 * workers. Each write requires the same selected pairing and a live On reading. A power failure
 * leaves the saved retry flag intact. Firmware results are recorded separately from consent.
 */
package app.lumoremote

internal fun applySetupDefaults(
    store: DeviceStore,
    net: DeviceTransport,
    target: String,
    epoch: String,
    active: () -> Boolean,
) {
    val row = selectedDeviceRecord(store.snapshot(), target)
    val paired = PairedDevice.read(row)
    val serial = row.string("serial")
    requireInput(epoch.isNotEmpty() && row.optJSONObject("privacy_setup")?.optBoolean("deferred") == true) {
        Guidance(R.string.issue_pairing_changed)
    }

    fun guard() {
        requireInput(active() && store.currentPairing(paired, epoch, serial, null)) {
            Guidance(R.string.issue_active_pairing_changed)
        }
    }

    val direct = paired.connect(net)
    var lostPower = false
    val tv = paired.connect { endpoint, method, path, body ->
        guard()
        if (method == "PUT") {
            if (lostPower) unavailable(Guidance(R.string.issue_tv_power))
            try {
                direct.requirePower()
            } catch (failure: Exception) {
                lostPower = true
                throw failure
            }
            guard()
        }
        net.exchange(endpoint, method, path, body)
    }
    tv.requirePower()
    val quick = tv.enableQuickStart()
    val result = tv.setupPrivacy(applyDefaults = true)
    if (lostPower) unavailable(Guidance(R.string.issue_tv_power))
    result.put("quickStart", quick.name)
    guard()
    store.update {
        guard()
        selectedDeviceRecord(it, target).put("privacy_setup", result)
    }
}
