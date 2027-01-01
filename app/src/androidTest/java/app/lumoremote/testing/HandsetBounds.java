/**
 * Reads the open remote on a disposable emulator when the shell clips its landscape UI dump.
 * The instrumentation worker reports only rectangles, in the same visible tree order. No text,
 * device commands, storage or network. A transition to a different window returns no rectangles.
 */
package app.lumoremote.testing;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

public final class HandsetBounds extends Instrumentation {
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    private static void append(AccessibilityNodeInfo node, StringBuilder output) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        output.append(bounds.toShortString());
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && child.isVisibleToUser()) append(child, output);
        }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        if (("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE)) &&
                "app.lumoremote.test".equals(getTargetContext().getPackageName())) {
            UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            if (root != null && "app.lumoremote".contentEquals(root.getPackageName())) {
                StringBuilder output = new StringBuilder();
                append(root, output);
                result.putString("bounds", output.toString());
            }
        }
        finish(Activity.RESULT_OK, result);
    }
}
