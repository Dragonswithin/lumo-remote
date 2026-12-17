# Picture controls by input and mode

**A setting can be on while the TV prevents changes to it.** Tap **Current input** and choose
the HDMI port directly to leave SmartCast. The remote shows the signal the TV is receiving.
For example, a port with Full UHD Color on can still receive 1080p. Lumo leaves the port
setting alone at every resolution. Hold **Current input** and choose the port to check or
change Full UHD Color where available.

If you want to edit a locked HDMI setting after selecting the port, try switching
to SmartCast and back to the original HDMI input, then reopen the picture page. The screen will
leave the HDMI source briefly. In one test the TV allowed both Color Space and Full UHD Color
after that round trip. The cause is still unknown. Other TVs may behave differently.

## Known display problem

On tested hardware, **4K at 60 Hz with RGB and Game Low Latency off** produced a split or
shifted image, green bars and a magenta artifact. Turning Game Low Latency back on restored the
image. Keep it on for that combination. The TV accepted the setting that caused the problem.
A successful API write cannot prove that the image looks right. This observation comes from an
earlier display test. The latency comparison used 1080p and did not repeat the 4K failure.

## HDMI signal checks

One HDMI input displayed the following **23 signal combinations**. The TV had Full UHD Color
and Game Low Latency on and Color Space set to RGB before the test. Only the computer output
changed during these checks. No picture settings were written or polled during signal changes.

| Resolution | SDR refresh rates in Hz | HDR refresh rates in Hz |
| --- | --- | --- |
| 1280 × 720 | 50, 60 | Untested |
| 1920 × 1080 | 24, 25, 30, 50, 60, 100, 120 | 60, 120 |
| 3840 × 2160 | 24, 25, 30, 50, 60 | 30, 60 |
| 4096 × 2160 | 24, 25, 30, 50, 60 | Untested |

The display and graphics driver both listed the 19 progressive SDR timings above. Neither
listed 4K at 120 Hz. The test checked the GPU's active timing, the HDMI receiver's clock and
three channel locks, and a camera view of a test pattern with six markers. All six appeared
in each settled image. For the four HDR runs the GPU also reported BT.2020 RGB and PQ metadata.
The pattern was an SDR desktop image sent through the operating system's HDR output.

These checks establish that each signal produced a visible picture on that input. They do
not measure panel refresh, frame skipping, chroma subsampling, bit depth or HDR accuracy.
Other inputs and firmware may differ. Lumo uses the TV's current permissions when offering
controls. The table does not set app defaults.

## Picture controls by preset

The [full comparison table](reference/picture-availability.tsv) covers 26 combinations on one TV
and two follow-up readings. The test used an external HDMI signal at 1920 × 1080, 120 Hz, SDR,
then the built-in SmartCast screen. It tested six factory presets on each source and one saved
custom mode based on Computer on HDMI. Each mode was measured with Game Low Latency both
on and off. SmartCast has no external refresh rate. The Full UHD Color column always describes
the original HDMI port, including while SmartCast was selected.

| Observation | Result on the tested TV |
| --- | --- |
| Game Low Latency on | Reduce Judder, Reduce Motion Blur, Signal Noise and Block Noise were hidden and disabled. |
| Game Low Latency off | The TV made all four controls available in every tested preset on both sources. |
| Standard | Auto Brightness Control was Low. Manual Backlight was unavailable in both latency states. |
| Game | Auto Brightness Control was off and unavailable. Manual Backlight stayed available. |
| Computer | Latency started on for HDMI and off for SmartCast. The test restored each input’s own value. |
| Other adjustments | Brightness, Contrast, Color, Tint, Sharpness, Color Temperature, Gamma, Active Full Array, Black Detail and Clear Action remained available in all 26 combinations. |
| HDMI before the input change | Color Space showed Auto and could not be edited. Full UHD Color showed On and was hidden and disabled. Changing presets or latency did not unlock them. |
| SmartCast | Color Space was disabled. The HDMI port still reported Full UHD Color on and disabled. |
| Back on HDMI | Both color controls became editable. Film Mode became hidden and disabled. The 20 recorded values matched their starting values. A fresh read confirmed the change in availability. |

Only preset, source and latency changes were exercised in the comparison. The other columns
record what the device advertised. They are not a claim that every possible write or visible
result was tested. For latency, Color Space and Full UHD Color the test also read the individual
setting endpoint. The menu and individual responses agreed. All 20 recorded values matched
on return to the starting input and mode. The TV marked all six factory presets as modified
(`*`) even after their values matched. The test never resets or deletes a mode.

After the comparison, Lumo set the custom mode's Color Space to RGB. Reopening the page
confirmed RGB on HDMI with Game Low Latency still on. That change is separate from the
table, which records the original Auto setting during the comparison.

The [M-Series display manual, page 44](https://cdn.vizio.com/manuals/kb/mxxdxmanual.pdf#page=44)
describes Color Space as an HDMI picture control. The
[input instructions on page 59](https://cdn.vizio.com/manuals/kb/mxxdxmanual.pdf#page=59)
cover HDMI Color Subsampling for 4K at 60 Hz. The manual does not explain the state change
observed above. The [local menu reference](smartcast.md) explains how Lumo reads device flags.

## Repeat the comparison

[PictureMap](../app/src/androidTest/java/app/lumoremote/testing/PictureMap.java) is an optional
instrumentation test. It runs in the paired debug app on the phone, outside the shipping APK.
Use the same local debug signing key for both builds. Use an already paired test TV with an
active HDMI input. Select its individual remote. Keep a way to return to that input available
in case the LAN disconnects. Do not start an active test while someone is watching.

Build the debug app and its matching test package. Replace `SERIAL` with the test phone's ADB
serial. Only install the main app if you intend to update that debug install. Do not uninstall
the main app to resolve a signing mismatch, since that removes its saved devices.

```sh
./gradlew assembleDebug assembleDebugAndroidTest
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

The default run only reads the current HDMI picture settings at any resolution. Instrumentation
restarts the debug app process. Look for the `MAP start` line and its active input identifier.

```sh
adb -s SERIAL shell am instrument -w app.lumoremote.test/app.lumoremote.testing.PictureMap
```

For an **active test**, start on the HDMI port you intend to test with a stable 1080p signal.
Use its identifier in place of `HDMI_ID`. The first run stays on that input. The second one
switches to SmartCast and back. Run them separately and check restoration after each. Do not
change the video signal, switch inputs manually or stop the test halfway through. The test will
reject a source without an explicit preset or latency action. It skips unavailable controls.
Changing Game Low Latency can leave a `*` next to a preset even after restoring its value.

```sh
adb -s SERIAL shell am instrument -w -e source HDMI_ID -e presets cycle -e latency both \
  app.lumoremote.test/app.lumoremote.testing.PictureMap | tee hdmi.log
adb -s SERIAL shell am instrument -w -e source cast -e presets cycle -e latency both \
  app.lumoremote.test/app.lumoremote.testing.PictureMap | tee cast.log
```

Each `MAP row` contains a JSON object with the source, preset, signal, stage and allowlisted
control values. Custom mode names are replaced with `Saved`. A baseline is the initial read of a
mode. Alternate is the second latency state. Restored is the read after returning that mode to
its previous latency. A missing alternate means the test did not verify both states. Check
`MAP verified`, `MAP finish` and the final input before removing the helper. If restoration
failed, use the recorded baseline to check the input, preset and latency manually.

```sh
adb -s SERIAL uninstall app.lumoremote.test
```

### Compare saved runs

Use a separate file for each run. The [table tool](../tools/picture-map.mjs) runs offline
with Node.js. It accepts the complete output of the commands above. Include a separate
read-only run if you want to recheck the same source later.

```sh
node tools/picture-map.mjs hdmi.log cast.log > comparison.tsv
```

The table includes the source, signal, preset, stage, latency and the state of each control.
`end` is the HDMI reading after returning from SmartCast. `read` is a separate read-only run.
A `conflict` means the menu and individual setting disagree. An `unconfirmed` result means an
individual read failed. A missing setting is different from a locked one. The tool ignores
unrelated messages. It rejects incomplete runs, changes in the signal on the same source
and restoration checks with different or unverified values. Record a separate read-only run
for each new HDMI signal. A baseline with no alternate is a single observation. Compare both
states only when the table has the corresponding pair. Keep raw logs local.
