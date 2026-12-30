/**
 * Exercises the inline switch in Settings with a synthetic Lumo TV and Android's real
 * permission dialog on a disposable Android 17 emulator. The worker drives accessibility actions
 * and bounded waits. Compose runs on main. No radio, network, pairing or permission grants here.
 * Any extra prompt, saved change or missing denial guidance fails the check.
 */
package app.lumoremote.testing

import android.Manifest.permission.ACCESS_LOCAL_NETWORK
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.lumoremote.BluetoothControlRow
import app.lumoremote.BluetoothState
import app.lumoremote.BluetoothStatus
import app.lumoremote.DeviceRoster
import app.lumoremote.LocalFeedback
import app.lumoremote.MainActivity
import app.lumoremote.R
import app.lumoremote.RemoteDevice
import app.lumoremote.RemoteShellModel
import app.lumoremote.SettingsButton
import app.lumoremote.SettingsDirectory
import app.lumoremote.VolumeRoute
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BluetoothPermissionCheck : Instrumentation() {
    private val controllers = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")
    private val changed = AtomicInteger()
    private val results = AtomicInteger()
    private val repeated = AtomicBoolean()
    private var stage = "emulator guard"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val test = runCatching {
            check(Build.VERSION.SDK_INT == 37 && Build.HARDWARE in setOf("ranchu", "goldfish"))
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            stage = "fresh permissions"
            check(!granted(BLUETOOTH_CONNECT) && !granted(ACCESS_LOCAL_NETWORK))
            stage = "activity"
            val launch = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = startActivitySync(launch) as MainActivity
            try {
                exercise(activity)
            } finally {
                uiAutomation.setOnAccessibilityEventListener(null)
                runOnMainSync { activity.finish() }
            }
        }
        val report = Bundle().apply {
            putString("result", if (test.isSuccess) "PASS" else "FAIL")
            putString("stage", stage)
            putString("metrics", "results=$results changes=$changed repeated=$repeated")
            test.exceptionOrNull()?.let { putString("failure", it.javaClass.simpleName) }
        }
        finish(if (test.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }

    private fun granted(name: String) = targetContext.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    @RequiresApi(37)
    private fun exercise(activity: MainActivity) {
        val automation = uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val ready = BluetoothState("fixture", lumo = true, enabled = false, status = BluetoothStatus.READY)
        val tv = RemoteDevice(ready.id, "tv", "127.0.0.1", "Fixture TV", false, null, VolumeRoute())
        val roster = DeviceRoster(listOf(tv), tv.id, true, tv.id)
        var offer by mutableStateOf(ready.copy(status = BluetoothStatus.TV_OFF))
        val reopen = "Reopen settings"
        runOnMainSync {
            val shell = RemoteShellModel(activity.application)
            activity.setContent {
                var open by remember { mutableStateOf(true) }
                MaterialTheme {
                    Box(Modifier.safeDrawingPadding()) {
                        CompositionLocalProvider(LocalFeedback provides {}) {
                            if (open) SettingsDirectory(
                                roster, shell, null,
                                bluetoothControl = {
                                    BluetoothControlRow(
                                        offer, tv.id, { _, _ -> changed.incrementAndGet() },
                                        granted(BLUETOOTH_CONNECT), { results.incrementAndGet() },
                                    )
                                },
                                navigate = { open = false },
                            ) {} else SettingsButton(reopen, { open = true })
                        }
                    }
                }
            }
        }
        stage = "TV switch disabled"
        label(activity.getString(R.string.bluetooth_tv_setup))
        offSwitch(enabled = false)
        runOnMainSync { offer = ready }
        stage = "initial switch"
        label(activity.getString(R.string.bluetooth_ready))
        val toggle = offSwitch()
        check(results.get() == 0 && changed.get() == 0)
        click(toggle)
        stage = "Android permission dialog"
        val deny = await { node ->
            node.packageName.toString() in controllers &&
                (node.viewIdResourceName?.endsWith(":id/permission_deny_button") == true ||
                    node.text?.toString()?.replace('’', '\'').equals("Don't allow", ignoreCase = true))
        }
        click(deny)
        stage = "denied guidance"
        label(activity.getString(R.string.bluetooth_permission))
        offSwitch()
        check(results.get() == 1 && !granted(BLUETOOTH_CONNECT) && changed.get() == 0)
        automation.setOnAccessibilityEventListener { event ->
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.packageName.toString() in controllers
            ) repeated.set(true)
        }
        stage = "app settings"
        click(offSwitch())
        await { it.packageName.toString() == "com.android.settings" }
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        stage = "return from settings"
        label(activity.getString(R.string.bluetooth_permission))
        offSwitch()
        stage = "reopen"
        click(label(activity.getString(R.string.navigate_back_to, activity.getString(R.string.label_remote))))
        click(label(reopen))
        label(activity.getString(R.string.bluetooth_control))
        automation.waitForIdle(1000, 5000)
        offSwitch()
        check(results.get() == 1 && changed.get() == 0 && !repeated.get())
        check(!granted(BLUETOOTH_CONNECT) && !granted(ACCESS_LOCAL_NETWORK))
        stage = "complete"
    }

    @RequiresApi(37)
    private fun offSwitch(enabled: Boolean = true): AccessibilityNodeInfo {
        val title = label(targetContext.getString(R.string.bluetooth_control))
        val row = generateSequence(title) { it.parent }.first { it.isCheckable }
        check(row.isEnabled == enabled && row.getChecked() == AccessibilityNodeInfo.CHECKED_STATE_FALSE)
        return row
    }

    private fun label(text: String) = await {
        it.packageName.toString() == targetContext.packageName &&
            (it.text?.toString()?.contains(text) == true || it.contentDescription?.toString() == text)
    }

    private fun click(node: AccessibilityNodeInfo) {
        val button = generateSequence(node) { it.parent }.first { it.isClickable && it.isEnabled }
        check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun await(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && matches(node)) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { child ->
                find(child)?.let { return it }
            }
            return null
        }
        val deadline = SystemClock.elapsedRealtime() + 6000
        while (SystemClock.elapsedRealtime() < deadline) {
            uiAutomation.rootInActiveWindow?.let { root -> find(root)?.let { return it } }
            SystemClock.sleep(80)
        }
        error("Missing control")
    }
}
