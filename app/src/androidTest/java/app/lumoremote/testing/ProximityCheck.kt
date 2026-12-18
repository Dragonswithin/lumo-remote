/**
 * Opt-in handset preflight on the instrumentation worker. Builds synthetic Android BLE packets
 * in memory and queries the local adapter. Never advertises, scans, pairs or opens a GATT server.
 * Persists nothing. Returns fixed status labels and cancels on an unexpected platform failure.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.os.Bundle
import app.lumoremote.ProximityAdvertisement
import app.lumoremote.ProximityBeacon
import app.lumoremote.ProximityRadio
import app.lumoremote.advertiserStatus

class ProximityCheck : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val preflight = runCatching {
            for (beacon in ProximityBeacon.entries) {
                val primary = ProximityBeacon.replay(beacon.report())
                if (beacon == ProximityBeacon.LAB) {
                    check(primary == null)
                    continue
                }
                val field = beacon.field()
                // Skip length, type and both company bytes. Android supplies these when given the ID.
                val body = field.copyOfRange(4, field.size)
                checkPackets(checkNotNull(primary), body, expectResponse = false)
                val response = ProximityAdvertisement.read(byteArrayOf(), field)
                checkPackets(checkNotNull(response), body, expectResponse = true)
            }
            result.putString("packet", "SYNTHETIC_OK")
            result.putString("advertiser", advertiserStatus(::localRadio).name)
        }
        if (preflight.isFailure) result.putString("error", "PREFLIGHT_FAILED")
        finish(if (preflight.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun localRadio(): ProximityRadio? {
        val adapter = targetContext.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        return object : ProximityRadio {
            override val enabled get() = adapter.isEnabled
            override val supportsAdvertising get() = adapter.isMultipleAdvertisementSupported
            override val hasAdvertiser get() = adapter.bluetoothLeAdvertiser != null
        }
    }

    private fun checkPackets(sample: ProximityAdvertisement, body: ByteArray, expectResponse: Boolean) {
        for (response in listOf(false, true)) {
            val packet = buildPacket(sample, response)
            check(!packet.includeDeviceName && !packet.includeTxPowerLevel)
            check(packet.serviceData.isEmpty() && packet.serviceUuids.isEmpty())
            check(packet.serviceSolicitationUuids.isEmpty() && packet.transportDiscoveryData.isEmpty())
            val fields = packet.manufacturerSpecificData
            check(fields.size() == if (response == expectResponse) 1 else 0)
            if (response == expectResponse) {
                check(fields[ProximityAdvertisement.COMPANY_ID].contentEquals(body))
            }
        }
    }

    private fun buildPacket(sample: ProximityAdvertisement, response: Boolean): AdvertiseData {
        val builder = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
        if (response == sample.inScanResponse) {
            builder.addManufacturerData(ProximityAdvertisement.COMPANY_ID, sample.manufacturerData())
        }
        return builder.build()
    }
}
