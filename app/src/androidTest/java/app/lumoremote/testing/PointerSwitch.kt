/**
 * Checks one touchpad across input changes on PointerCheck's guarded Android 17 emulator.
 * The main thread owns the real model. Only the instrumentation worker waits, taps accessibility
 * controls and reads aggregate counters from the paired virtual TV. No storage or user text.
 * A missing affordance, stray read, repeated click or timeout release fails the run.
 */
package app.lumoremote.testing

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModelProvider
import app.lumoremote.Device
import app.lumoremote.DevicePower
import app.lumoremote.DeviceRemoteModel
import app.lumoremote.HUB_INPUT
import app.lumoremote.MainActivity
import app.lumoremote.PointerEvent
import app.lumoremote.R
import app.lumoremote.selectInput
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger

internal fun Instrumentation.pointerSwitch(
    activity: MainActivity,
    tv: Device,
    metrics: Bundle,
    stage: (String) -> Unit,
) {
    fun <T> ui(action: () -> T): T = FutureTask { action() }.also { runOnMainSync(it) }.get()
    fun now() = SystemClock.elapsedRealtime()
    fun await(limit: Long = 6000, ready: () -> Boolean) {
        val deadline = now() + limit
        while (!ready()) {
            check(now() < deadline)
            SystemClock.sleep(60)
        }
    }

    val model = ui { ViewModelProvider(activity)[DeviceRemoteModel::class.java] }
    val pad = model.pointer
    val automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    fun counts() = tv.get("/test/pointer-counts").getJSONObject("ITEM")
    fun count(name: String) = counts().getInt(name)
    fun back() {
        val before = count("backs")
        ui { model.key("back") }
        await { count("backs") == before + 1 }
    }

    fun label(@StringRes id: Int): AccessibilityNodeInfo {
        val text = activity.getString(id)
        var found: AccessibilityNodeInfo? = null
        fun find(node: AccessibilityNodeInfo) {
            if (node.isVisibleToUser && node.packageName.toString() == activity.packageName &&
                (node.text?.toString() == text || node.contentDescription?.toString() == text)
            ) {
                check(found == null)
                found = node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::find)
        }
        await {
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            automation.rootInActiveWindow?.let(::find)
            found != null
        }
        return checkNotNull(found)
    }
    fun click(@StringRes id: Int) {
        val key = generateSequence(label(id)) { it.parent }.first { it.isClickable && it.isEnabled }
        check(key.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    fun note() = label(R.string.touchpad_unavailable).also {
        check(!it.isEnabled && !it.isClickable && it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE)
    }
    fun hold() = ui { checkNotNull(pad.input).also { it(PointerEvent.Down(1)) } }

    stage("closed on HDMI")
    await(15000) { ui { model.power == DevicePower.ON && pad.supported && !pad.open } }
    check(!ui { pad.available })
    val radio = counts().getBoolean("bluetooth")
    stage("spoken service")
    val manager = checkNotNull(targetContext.getSystemService(AccessibilityManager::class.java))
    check(manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty())
    val delay = if (radio) 3000 else 2000
    back()
    SystemClock.sleep(delay + 500L)
    check(count("gets") == 1)

    stage("unavailable on HDMI")
    // A mere subtree event is insufficient. Require one polite note and one text or
    // description change, with no repeated announcement during the next poll.
    val description = activity.getString(R.string.touchpad_unavailable)
    val signals = AtomicInteger()
    val labels = AtomicInteger()
    automation.serviceInfo = automation.serviceInfo.apply { notificationTimeout = 0 }
    automation.setOnAccessibilityEventListener { event ->
        if ((event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) &&
            event.packageName.toString() == activity.packageName &&
            event.contentChangeTypes != AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE &&
            event.source?.let {
                it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE &&
                    it.contentDescription?.toString() == description
            } == true
        ) {
            signals.incrementAndGet()
            if (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION != 0)
                labels.incrementAndGet()
        }
    }
    try {
        click(R.string.touchpad)
        await { ui { pad.open && !pad.available && pad.unavailable } }
        val before = note()
        stage("unavailable timer")
        await { count("gets") >= 3 }
        val gap = count("gapMs")
        metrics.putInt("pollMs", gap)
        check(gap in (delay - 250)..(delay + 1500))
        stage("polite note")
        automation.waitForIdle(250, 4000)
        val after = note()
        metrics.putInt("noteSignals", signals.get())
        metrics.putInt("noteLabels", labels.get())
        check(after == before && signals.get() == 1)
    } finally {
        automation.setOnAccessibilityEventListener(null)
    }
    stage("enter Hub")
    check(tv.selectInput(HUB_INPUT))
    await(12000) { ui { pad.open && pad.available && model.tv?.selected?.id == HUB_INPUT } }

    stage("quiet while ready")
    // Let the input monitor's own refresh complete if the timer noticed Hub first.
    SystemClock.sleep(500)
    val reads = count("gets")
    SystemClock.sleep(delay + 500L)
    check(count("gets") == reads)
    click(R.string.touchpad_area)
    await { count("U1") == 1 }
    val resets = count("X")
    val first = hold()
    await { counts().let { it.getInt("held") == 1 && it.getInt("empty") > 0 } }

    stage("held on return to HDMI")
    check(tv.selectInput("hdmi1"))
    val lost = now()
    back()
    await { ui { pad.open && !pad.available } && count("X") == resets + 1 }
    metrics.putLong("releaseMs", now() - lost)
    check(count("held") == 0 && count("expired") == 0)
    note()

    stage("key refresh")
    check(tv.selectInput(HUB_INPUT))
    val restored = now()
    back()
    await { ui { pad.open && pad.available } }
    val elapsed = now() - restored
    metrics.putLong("keyMs", elapsed)
    check(elapsed < delay - 250)
    // A finger from the interrupted gesture lifts after the pad has become available again.
    ui { first(PointerEvent.Up(1)) }
    click(R.string.touchpad_area)
    await { count("U1") >= 2 }
    check(count("D1") == 3 && count("X") == resets + 1)

    stage("heartbeat refusal")
    val second = hold()
    await { ui { pad.open && pad.unavailable && !pad.available } }
    note()
    check(count("X") == resets + 2 && count("held") == 0)
    ui {
        second(PointerEvent.Move(3, 0))
        second(PointerEvent.Up(1))
        second(PointerEvent.Down(2))
    }
    SystemClock.sleep(500)
    check(count("U1") == 2 && count("D1") == 4)
    stage("reactivated")
    check(tv.selectInput(HUB_INPUT))
    back()
    await { ui { pad.open && pad.available } }
    ui { second(PointerEvent.Cancel) }
    click(R.string.touchpad_area)
    await { count("U1") >= 3 }
    check(count("X") == resets + 2)

    stage("closed on Hub")
    click(R.string.touchpad)
    await { ui { pad.supported && !pad.open && !pad.closing && !pad.available } }
    val closedReads = count("gets")
    back()
    SystemClock.sleep(delay + 500L)
    check(count("gets") == closedReads)
}
