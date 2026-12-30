/**
 * Observes the synthetic Artists list already open on an isolated API 37 emulator. Runs in the
 * test APK alone, with no dependency on the remote's classes. The worker scrolls and makes bounded
 * waits. TalkBack stays enabled and the listener counts polite text changes. No storage, network or text output.
 * Missing status changes, additional live nodes, stalls and late updates fail the check.
 */
package app.lumoremote.testing;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LibraryScrollCheck extends Instrumentation {
    private static final String APP = "app.lumoremote";
    private static final Pattern STATUS = Pattern.compile("\\b([0-9]{1,4}) items loaded\\b");
    private static final Pattern NUMBER = Pattern.compile("\\bArtist ([0-9]{4})\\b");
    private String mode, stage = "emulator";
    private UiAutomation ui;
    private int initial, scrolls, farthest, observed;
    private volatile int announced, changes, events, generic, layout;
    private volatile boolean invalid, returning;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        mode = args == null ? "sample" : args.getString("mode", "sample");
        start();
    }

    private static int match(Pattern pattern, CharSequence text) {
        if (text == null) return 0;
        Matcher found = pattern.matcher(text);
        return found.find() ? Integer.parseInt(found.group(1)) : 0;
    }

    private static int number(Pattern pattern, AccessibilityNodeInfo node) {
        return Math.max(match(pattern, node.getText()), match(pattern, node.getContentDescription()));
    }

    private static final class Screen {
        int loaded, statuses, first = 1001, last;
        boolean grant;
        AccessibilityNodeInfo list;

        void read(AccessibilityNodeInfo node) {
            if (node == null) return;
            if (node.isVisibleToUser()) {
                if (node.isScrollable()) list = node;
                int count = number(STATUS, node);
                if (count != 0) {
                    check(node.getLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE);
                    check(number(STATUS, node) == match(STATUS, node.getContentDescription()));
                    check(match(STATUS, node.getText()) == 0);
                    loaded = count;
                    statuses++;
                }
                int row = number(NUMBER, node);
                if (row != 0) {
                    first = Math.min(first, row);
                    last = Math.max(last, row);
                }
                if ("Allow it on the TV".equals(String.valueOf(node.getText()))) grant = true;
            }
            for (int i = 0; i < node.getChildCount(); ++i) read(node.getChild(i));
        }
    }

    private Screen screen() {
        if (Build.VERSION.SDK_INT >= 33) ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        Screen screen = new Screen();
        if (root != null && APP.equals(String.valueOf(root.getPackageName()))) screen.read(root);
        observed = screen.loaded;
        check(screen.statuses <= 1 && !invalid);
        return screen;
    }

    // Count every text or description update from the live status, including repeats.
    private void event(AccessibilityEvent event) {
        if (!APP.equals(String.valueOf(event.getPackageName()))) return;
        int type = event.getEventType();
        // Compose emits CONTENT_CHANGE_TYPE_UNDEFINED on the live Text itself. Filtering for
        // editable text changes misses those. The exact source and status identify our event.
        if (type != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED &&
                type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
        AccessibilityNodeInfo source = event.getSource();
        if (source == null || source.getLiveRegion() != View.ACCESSIBILITY_LIVE_REGION_POLITE) return;
        int loaded = number(STATUS, source);
        if (loaded == 0) return;
        if (event.getContentChangeTypes() == AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) {
            // This records a layout change separately. No layout change can satisfy a missing text update.
            layout++;
            return;
        }
        if (event.getContentChangeTypes() == AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED) generic++;
        events++;
        if (returning || loaded != announced + initial) invalid = true;
        if (loaded != announced) {
            changes++;
            announced = loaded;
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException();
    }

    private void walk(boolean down) throws Exception {
        stage = down ? "down" : "up";
        returning = !down;
        int action = down ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        long deadline = SystemClock.elapsedRealtime() + 300000;
        long progress = SystemClock.elapsedRealtime();
        int best = 0;
        while (SystemClock.elapsedRealtime() < deadline && SystemClock.elapsedRealtime() - progress < 12000) {
            Screen s = screen();
            // Reading offset zero again starts a fresh snapshot. Its total is unknown.
            // The old 1,000 announcement disappears, with no new announcement going back.
            boolean fresh = !down && s.first <= initial + 3 && s.loaded == 0;
            if (s.last == 0 || (!fresh && s.loaded != announced) || s.list == null) {
                SystemClock.sleep(100);
                continue;
            }
            farthest = Math.max(farthest, s.last);
            int position = down ? s.last : 1001 - s.first;
            if (position > best) {
                best = position;
                progress = SystemClock.elapsedRealtime();
            }
            boolean bottom = "sample".equals(mode) ? changes >= 2 : s.last == 1000 && s.loaded == 1000;
            if (down ? bottom : s.first == 1) return;
            if (s.list.performAction(action)) {
                scrolls++;
                SystemClock.sleep(60);
                ui.waitForIdle(150, 4000);
            } else SystemClock.sleep(100);
        }
        throw new IllegalStateException();
    }

    private void exercise() throws Exception {
        check(Build.VERSION.SDK_INT == 37 && ("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE)));
        check("app.lumoremote.test".equals(getTargetContext().getPackageName()));
        check("sample".equals(mode) || "full".equals(mode) || "revoke".equals(mode));
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        stage = "spoken service";
        AccessibilityManager manager = getContext().getSystemService(AccessibilityManager.class);
        check(!manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isEmpty());
        stage = "initial";
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.notificationTimeout = 0;
        ui.setServiceInfo(info);
        ui.waitForIdle(400, 5000);
        Screen start = screen();
        check(start.first == 1 && (start.loaded == 8 || start.loaded == 20) && start.list != null);
        announced = initial = start.loaded;
        ui.setOnAccessibilityEventListener(this::event);
        walk(true);
        ui.waitForIdle(500, 5000);
        check(screen().loaded == announced && changes >= 2);
        if ("sample".equals(mode)) return;
        check(changes == 1000 / initial - 1 && events == changes);
        Bundle status = new Bundle();
        status.putString("stage", "bottom");
        sendStatus(1, status);
        if ("revoke".equals(mode)) {
            stage = "revoke";
            long deadline = SystemClock.elapsedRealtime() + 25000;
            while (SystemClock.elapsedRealtime() < deadline) {
                Screen s = screen();
                if (s.grant && s.last == 0 && s.loaded == 0) return;
                SystemClock.sleep(200);
            }
            throw new IllegalStateException();
        }
        walk(false);
        ui.waitForIdle(500, 5000);
        Screen top = screen();
        check(top.first == 1 && top.loaded == 0 && !invalid);
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        boolean passed = false;
        try {
            exercise();
            passed = true;
        } catch (Exception failure) {
            report.putString("failure", failure.getClass().getSimpleName());
        } finally {
            if (ui != null) ui.setOnAccessibilityEventListener(null);
        }
        report.putString("stage", passed ? "complete" : stage);
        report.putString("result", passed ? "PASS" : "FAIL");
        report.putString("metrics", "initial=" + initial + " observed=" + observed + " announced=" + announced +
                " transitions=" + changes + " events=" + events + " generic=" + generic +
                " layout=" + layout + " scrolls=" + scrolls + " farthest=" + farthest);
        finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, report);
    }
}
