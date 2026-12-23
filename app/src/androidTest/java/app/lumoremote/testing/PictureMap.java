/**
 * Opt-in instrumentation for one foreground TV's picture controls. The test thread reads bounded
 * SmartCast responses through the app's pinned client. It emits only allowlisted setting values
 * and flags, with no files, account details, input labels or custom mode names. Active runs change
 * only the selected input, picture preset and requested latency state. A failure stops the sweep
 * and triggers verified restoration. An interrupted connection may require manual recovery.
 */
package app.lumoremote.testing;

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;

import app.lumoremote.AdvertisedSetting;
import app.lumoremote.ControlKind;
import app.lumoremote.Device;
import app.lumoremote.DeviceMenusKt;
import app.lumoremote.LowLatencyKt;
import app.lumoremote.MenuEntry;
import app.lumoremote.Menus;
import app.lumoremote.PictureModes;
import app.lumoremote.RemoteBackend;
import app.lumoremote.RemoteDevice;
import app.lumoremote.TvInput;
import app.lumoremote.TvInputsKt;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class PictureMap extends Instrumentation {
    private static final String ROOT = "/menu_native/dynamic/tv_settings/";
    private static final String MAIN = "picture";
    private static final String MORE = "picture/more_picture";
    private static final String MODE = "picture_mode";
    private static final String LOW = "game_low_latency";
    private static final String SPACE = "color_space";
    private static final String UHD = "hdmi_color";
    private static final String CAST = "cast";
    private static final String[] LEVELS = {
        "auto_brightness_control", "backlight", "brightness", "contrast", "color", "tint", "sharpness"
    };
    private static final String[] PROCESSING = {
        LOW, SPACE, "color_temperature", "gamma", "active_led_zones", "black_detail",
        "clear_action", "film_mode", "reduce_judder", "reduce_motion_blur",
        "reduce_signal_noise", "reduce_block_noise"
    };
    private static final List<String> PRESETS = Arrays.asList(
        "standard", "calibrated", "calibrated dark", "vivid", "game", "computer", "movie", "sports"
    );
    private static final String[] SAFE_VALUES = {
        "Auto", "On", "Off", "Normal", "Computer", "Cool", "Warm", "Low", "Medium", "High",
        "RGB", "YCbCr", "Yes", "No", "SDR", "HDR10", "HDR", "Dolby Vision", "HDMI", "CAST"
    };
    private final List<String> presets = new ArrayList<>();
    private RemoteBackend backend;
    private String target;
    private Device tv;
    private Menus menus;
    private PictureModes picture;
    private String home;
    private boolean invalidOptions;
    private boolean sweep;
    private boolean toggle;
    private String destination;
    private int rows;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        destination = args == null ? null : args.getString("source");
        String modes = args == null ? null : args.getString("presets");
        String latency = args == null ? null : args.getString("latency");
        sweep = "cycle".equals(modes);
        toggle = "both".equals(latency);
        invalidOptions = (modes != null && !sweep) || (latency != null && !toggle)
                || (destination != null) != (sweep || toggle);
        start();
    }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalStateException("Condition changed");
    }

    private static String clean(String name) {
        return name.replaceFirst("\\*$", "").toLowerCase(Locale.ROOT);
    }

    private static String modeLabel(String name) {
        return PRESETS.contains(clean(name)) ? name : "Saved";
    }

    private static String safe(Object raw) {
        if (raw == null || raw == JSONObject.NULL) return "-";
        String s = raw.toString();
        if (s.matches("-?[0-9]{1,4}([.][0-9]{1,3})?([Hh][Zz]|[pP])?|[0-9]{3,4}[xX][0-9]{3,4}")) return s;
        for (String item : SAFE_VALUES) if (item.equalsIgnoreCase(clean(s))) return item;
        return "other";
    }

    // Instrumentation status goes to the explicit test caller. Never include raw response text.
    private void emit(String message) {
        Bundle status = new Bundle();
        status.putString("stream", "\nMAP " + message + "\n");
        sendStatus(1, status);
    }

    private String source() {
        String selected = null;
        for (TvInput input : TvInputsKt.inputs(tv)) {
            if (input.getSelected()) {
                check(selected == null);
                selected = input.getId();
            }
        }
        check(selected != null);
        return selected;
    }

    private boolean available(String id) {
        for (TvInput in : TvInputsKt.inputs(tv)) {
            if (id.equals(in.getId()) && in.getAvailableOnRemote()) return true;
        }
        return false;
    }

    private JSONObject mode() {
        return tv.leaf(ROOT + MAIN + "/" + MODE);
    }

    private String activeMode() {
        String name = mode().optString("VALUE", "");
        check(!name.isEmpty() && !"null".equals(name));
        return name;
    }

    private JSONObject signal() throws Exception {
        JSONObject info = new JSONObject();
        JSONArray data = tv.get(ROOT + "system/system_information/tv_information").getJSONArray("ITEMS");
        for (int n = 0; n < data.length(); ++n) {
            JSONObject field = data.optJSONObject(n);
            if (field == null) continue;
            String key = field.optString("CNAME");
            if ("resolution".equals(key) || "vertical_frequency".equals(key) || "hdr".equals(key)
                    || "source_type".equals(key)) {
                info.put(key, safe(field.opt("VALUE")));
            }
        }
        return info;
    }

    private void guard(String input) throws Exception {
        check(input.equals(source()));
        if (input.equals(home) && destination != null) {
            JSONObject info = signal();
            String res = info.optString("resolution");
            check(("1080p".equalsIgnoreCase(res) || "1920x1080".equalsIgnoreCase(res))
                    && "HDMI".equals(info.optString("source_type")));
        }
    }

    private static String flag(JSONObject item) {
        if (item.optBoolean("READONLY")) return "read-only";
        if (!DeviceMenusKt.writable(item)) return "disabled";
        return "enabled";
    }

    private static String value(AdvertisedSetting setting) {
        return setting == null || setting.getLive() == null ? "-" : safe(setting.getLive().opt("VALUE"));
    }

    private JSONObject read(String path, String name, AdvertisedSetting setting) throws Exception {
        JSONObject field = new JSONObject().put("value", value(setting));
        if (setting == null || setting.getLive() == null) return field.put("state", "missing");
        JSONObject item = setting.getWire();
        MenuEntry entry = menus.describe(path, name, setting, setting.getLive().opt("VALUE"));
        String state = flag(item);
        if (entry == null) state = "missing";
        else if (entry.getFixed()) state = "read-only";
        else if (entry.getKind() == ControlKind.CHOICE && entry.getChoices().isEmpty()) state = "no choices";
        else if (entry.getKind() == ControlKind.INFO) state = "read-only";
        field.put("state", state);
        if (item.optBoolean("HIDDEN")) field.put("hidden", true);
        if (SPACE.equals(name) || LOW.equals(name) || UHD.equals(name)) {
            try {
                JSONObject leaf = tv.leaf(ROOT + path + "/" + name);
                check(name.equals(leaf.optString("CNAME")));
                field.put("direct", flag(leaf)).put("directValue", safe(leaf.opt("VALUE")));
                if (leaf.optBoolean("HIDDEN")) field.put("hidden", true);
            } catch (Exception e) {
                field.put("direct", "unknown");
            }
            if (entry != null) {
                JSONArray choices = new JSONArray();
                for (String option : entry.getChoices()) choices.put(safe(option));
                field.put("options", choices);
            }
        }
        return field;
    }

    private void fields(JSONObject collection, String path, String... names) throws Exception {
        Map<String, AdvertisedSetting> items = menus.items(path);
        for (String name : names) collection.put(name, read(path, name, items.get(name)));
    }

    private JSONObject sample(String input, String expected, String stage) throws Exception {
        guard(input);
        JSONObject result = new JSONObject();
        fields(result, MAIN, LEVELS);
        fields(result, MORE, PROCESSING);
        // The port flag is deliberately read on SmartCast too, without selecting or editing the port.
        fields(result, "devices/" + home, UHD);
        JSONObject now = signal();
        String current = activeMode();
        check(input.equals(source()) && clean(current).equals(clean(expected)));
        JSONObject row = new JSONObject().put("source", input).put("mode", modeLabel(current))
                .put("stage", stage).put("signal", now).put("controls", result);
        emit("row " + row);
        rows++;
        return result;
    }

    private void latency(String input, String expected, String wanted) throws Exception {
        guard(input);
        check(clean(activeMode()).equals(clean(expected)));
        check("On".equals(wanted) || "Off".equals(wanted));
        menus.change(MORE, LOW, wanted, null);
        SystemClock.sleep(430);
    }

    private static boolean canChange(JSONObject field) {
        return "enabled".equals(field.optString("state")) && !field.optBoolean("hidden")
                && "enabled".equals(field.optString("direct"))
                && field.optString("value").equals(field.optString("directValue"));
    }

    private static void sameValues(JSONObject first, JSONObject last) {
        for (String name : Arrays.asList(LEVELS)) same(first, last, name);
        for (String name : Arrays.asList(PROCESSING)) same(first, last, name);
        same(first, last, UHD);
    }

    private static void same(JSONObject first, JSONObject last, String name) {
        check(first.optJSONObject(name).optString("value").equals(last.optJSONObject(name).optString("value")));
    }

    private void probe(String input, String expected) throws Exception {
        String originalName = activeMode();
        JSONObject before = sample(input, expected, "baseline");
        JSONObject low = before.getJSONObject(LOW);
        String original = low.getString("value");
        if (!toggle || !canChange(low) || !("On".equals(original) || "Off".equals(original))) return;
        // Lumo refuses Off here, so the test could neither take that reading nor restore it.
        if (LowLatencyKt.needsLowLatency(tv, originalName)) return;
        String other = original.equals("On") ? "Off" : "On";
        try {
            latency(input, expected, other);
            JSONObject after = sample(input, expected, "alternate");
            JSONObject changed = after.getJSONObject(LOW);
            check(other.equals(changed.optString("value")) && other.equals(changed.optString("directValue")));
        } finally {
            boolean restored = false;
            for (int tries = 0; tries < 3 && !restored; ++tries) {
                try {
                    if (!original.equals(tv.value(ROOT + MORE + "/" + LOW))) latency(input, expected, original);
                    JSONObject finalState = sample(input, expected, "restored");
                    sameValues(before, finalState);
                    check(original.equals(finalState.getJSONObject(LOW).optString("directValue")));
                    if (originalName.endsWith("*") != activeMode().endsWith("*")) {
                        emit("modified marker changed " + input + " " + modeLabel(expected));
                    }
                    restored = true;
                } catch (Exception e) {
                    SystemClock.sleep(500);
                }
            }
            if (!restored) emit("warning check-original-values " + modeLabel(expected));
            check(restored);
        }
    }

    private void switchInput(String id) {
        check(id.equals(home) || CAST.equals(id));
        if (!id.equals(source())) backend.input(target, id);
        for (int i = 0; i < 16; i++) {
            if (id.equals(source())) {
                SystemClock.sleep(1000);
                return;
            }
            SystemClock.sleep(300);
        }
        throw new IllegalStateException("Input change unconfirmed");
    }

    private void restoreMode(String input, String original) throws Exception {
        for (int n = 0; n < 3; n++) {
            try {
                check(input.equals(source()));
                if (!clean(original).equals(clean(activeMode()))) picture.select(original);
                if (clean(original).equals(clean(activeMode()))) return;
            } catch (Exception failed) {
                SystemClock.sleep(500);
            }
        }
        throw new IllegalStateException("Check preset");
    }

    private void cycle(String input, String original) throws Exception {
        probe(input, original);
        if (!sweep) return;
        try {
            for (String preset : presets) {
                if (clean(preset).equals(clean(original))) continue;
                guard(input);
                JSONObject selector = mode();
                if (!DeviceMenusKt.writable(selector) || selector.optBoolean("HIDDEN")) {
                    emit("skip " + input + " preset selection disabled");
                    break;
                }
                JSONArray options = selector.optJSONArray("ELEMENTS");
                boolean listed = false;
                if (options != null) for (int i = 0; i < options.length(); i++) {
                    if (clean(preset).equals(clean(options.optString(i)))) listed = true;
                }
                if (!listed) continue;
                picture.select(preset);
                SystemClock.sleep(540);
                probe(input, preset);
            }
        } finally {
            restoreMode(input, original);
        }
    }

    private void scan() throws Exception {
        if (invalidOptions) {
            emit("invalid test options, no changes requested");
            throw new IllegalArgumentException();
        }
        backend = RemoteBackend.Companion.get(getTargetContext());
        RemoteDevice record = backend.roster().getCurrent();
        check(record != null && "tv".equals(record.getKind()));
        target = record.getId();
        tv = backend.device(target, "tv");
        tv.requirePower();
        menus = new Menus(tv, "tv");
        // This audit only selects existing modes. It never prepares temporary edits.
        picture = new PictureModes(tv, null);
        home = source();
        check(home.matches("hdmi[1-9][0-9]?") && available(home));
        String initial = activeMode();
        JSONObject originalSignal = signal();
        JSONArray system = ((JSONObject)tv.value("/state/device/deviceinfo")).optJSONArray("SYSTEM_PICTURE_MODES");
        if (system != null) for (int n = 0; n < system.length(); n++) {
            String label = system.optString(n);
            if (PRESETS.contains(clean(label)) && !presets.contains(label)) presets.add(label);
        }
        emit("start " + home + " " + modeLabel(initial) + " " + originalSignal + " " + presets
                + " SmartCast=" + available(CAST));
        if (destination == null) {
            sample(home, initial, "read");
            return;
        }
        check((home.equals(destination) || CAST.equals(destination)) && available(destination));
        check(!sweep || !presets.isEmpty());
        JSONObject start = sample(home, initial, "start");
        try {
            if (home.equals(destination)) {
                cycle(home, initial);
            } else {
                switchInput(CAST);
                SystemClock.sleep(1500);
                check(CAST.equals(source()));
                cycle(CAST, activeMode());
            }
        } finally {
            boolean back = false;
            for (int i = 0; i < 3 && !back; i++) {
                try {
                    if (!home.equals(source())) switchInput(home);
                    restoreMode(home, initial);
                    JSONObject last = sample(home, initial, "end");
                    sameValues(start, last);
                    back = true;
                } catch (Exception failed) {
                    SystemClock.sleep(700);
                }
            }
            emit(back ? "verified original input, preset and values" : "warning check-original-input-and-values");
            check(back);
        }
    }

    @Override public void onStart() {
        int result = 0;
        try {
            scan();
            result = -1;
        } catch (Throwable failed) {
            emit("stopped " + failed.getClass().getSimpleName());
        }
        Bundle report = new Bundle();
        report.putString("stream", "\nMAP finish " + rows + " rows " + (result == -1 ? "ok" : "incomplete") + "\n");
        finish(result, report);
    }
}
