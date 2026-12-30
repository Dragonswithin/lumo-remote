"""Exercise the real picker, foreground service and Cast media in one offline emulator.

Only the synthetic receiver and four generated players are in scope. Never print
screen contents, raw logs, certificates or exceptions. Tests begin unpaired.
"""
import os
from pathlib import Path
import re
from statistics import median
import subprocess
import time
from xml.etree import ElementTree

APP = "app.lumoremote"
AUDIO = "android.permission.RECORD_AUDIO"
NOTICE = "The TV plays all music, video and game sound from your phone while you share."
SETTING = "Offer sound when casting an app"
PICTURE = "Sharing the picture only. Sound is off."
SOUND = "Casting one app with phone audio"
STOP = "Stop casting"
CAST = "Cast an app"
TONES = {"C": 1600, "D": 2100, "B": 1000, "A": 440}
FIELDS = ("f440", "f1000", "f1600", "f2100", "peak", "total")
LEVELS = re.compile(r"stage=window second=([0-9]{1,3})" +
                    "".join(r" " + key + r"=(-?[0-9]{1,3}(?:\.[0-9]+)?)" for key in FIELDS))
PLAYING = re.compile(r"stage=playhead tone=([ABCD]) frequency=([0-9]{3,4}) advanced=true frames=([0-9]{1,7})")
CONTROLLER = ("com.android.permissioncontroller", "com.google.android.permissioncontroller")
SYSTEM = ("android", "com.android.systemui", "com.android.intentresolver")


def evaluate(lines, report):
    active, good, playing = set(), set(), set()
    leak = False
    for line in lines:
        head = PLAYING.fullmatch(line)
        if head and active:
            tone, hz, frames = head.groups()
            if int(hz) == TONES[tone] and int(frames) > 0:
                playing.add(tone)
        if not line.startswith("stage=window "):
            continue
        levels = LEVELS.fullmatch(line)
        if not levels:
            return False
        second, *values = levels.groups()
        second = int(second)
        a, b, c, d, _, _ = map(float, values)
        report(f"stage=window second={second} " + " ".join(f"{k}={float(v):.1f}" for k, v in zip(FIELDS, values)))
        leak |= c >= -55 or d >= -55
        if second in active:
            return False
        active.add(second)
        if a > -35 and b > -35:
            good.add(second)
    report(f"stage=summary combined={len(good)} leak={int(leak)} " +
           " ".join(f"playing{tone}={int(tone in playing)}" for tone in sorted(TONES)))
    return len(good) >= 2 and not leak and playing == set(TONES)


class Scenario:
    def __init__(self, adb, report):
        self.adb = adb
        self.report = report
        self.stage = "emulator guard"

    def require(self, condition):
        if not condition:
            raise RuntimeError(self.stage)

    def shell(self, *args):
        return self.adb("shell", *args)

    def show(self):
        self.shell("am", "start", "-W", "-n", f"{APP}/{APP}.fixture.probe.MainActivity")

    def tree(self):
        path = "/data/local/tmp/lumo-sound-picker.xml"
        self.shell("rm", "-f", path)
        try:
            try:
                self.shell("uiautomator", "dump", path)
            except subprocess.SubprocessError:
                pass  # Android can finish writing the dump before failing on exit.
            return ElementTree.fromstring(self.shell("cat", path))
        finally:
            self.shell("rm", "-f", path)

    def screen(self, label, packages=(APP,), *, tap=False, required=(), absent=()):
        self.stage = "screen " + label
        for _ in range(3):
            try:
                root = self.tree()
            except (ElementTree.ParseError, subprocess.SubprocessError):
                continue
            nodes = [node for node in root.iter("node") if node.get("package") in packages]
            fields = {node.get(attr, "").replace("’", "'").strip().casefold(): node for node in nodes
                      for attr in ("text", "content-desc")}
            if any(name.casefold() in fields for name in absent):
                raise RuntimeError(self.stage)
            if any(name.casefold() not in fields for name in required):
                continue
            node = fields.get(label.casefold())
            if node is None:
                continue
            if not tap:
                return
            bounds = re.fullmatch(r"\[(\d+),(\d+)]\[(\d+),(\d+)]", node.get("bounds", ""))
            if bounds and node.get("enabled") != "false":
                left, top, right, bottom = map(int, bounds.groups())
                if right > left and bottom > top:
                    self.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
                    return
        raise RuntimeError(self.stage)

    def tap(self, label, packages=(APP,), **options):
        self.screen(label, packages, tap=True, **options)

    def granted(self):
        result = self.shell("dumpsys", "package", APP)
        return AUDIO + ": granted=true" in result

    def first_request(self, allow):
        self.show()
        self.tap(CAST)
        self.tap("Allow sound", required=(NOTICE, "Picture only"))
        self.require(not self.granted())
        self.tap("While using the app" if allow else "Don't allow", CONTROLLER)
        self.report("First share showed the notice before Android permission. " + ("Allowed." if allow else "Denied."))

    def logs(self):
        lines = self.adb("logcat", "-d", "-v", "raw", "-s", "LumoToneTest:I").splitlines()
        for line in lines:
            if line.startswith("stage=failed"):
                if re.fullmatch(r"stage=failed receiver=\w+ line=\d+", line):
                    self.report(line)
                raise RuntimeError(self.stage)
        return lines

    def wait(self, prefix, seconds=18):
        self.stage = prefix
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            lines = self.logs()
            if any(line.startswith(prefix) for line in lines):
                return lines
            for line in lines:
                if re.fullmatch(r"stage=idle stop=(true|false) quiet=true", line):
                    self.report(line)
                    raise RuntimeError(self.stage)
            time.sleep(.25)
        raise RuntimeError(self.stage)

    def pick(self, sound):
        self.tap("Next", SYSTEM)
        self.require(self.granted() == sound)
        self.adb("logcat", "-c")
        self.tap("Tone A", SYSTEM)
        self.wait("stage=picture sound=" + str(sound).lower())
        self.report("Receiver decoded changing pictures " + ("with Opus." if sound else "without an audio track."))

    def stop(self, sound):
        self.show()
        self.tap(STOP, required=(SOUND if sound else PICTURE,))
        self.wait("stage=idle stop=true quiet=true")
        self.report("Stop confirmed. No subsequent media.")

    def player(self, action):
        self.stage = "player " + action
        self.shell("am", "start", "-W", "-n", APP + ".fixture.a/.MainActivity", "--es", "playback", action)

    def read_volume(self):
        result = self.shell("cmd", "media_session", "volume", "--stream", "3", "--get")
        match = re.search(r"volume is (\d+) in range \[(\d+)\.\.(\d+)\]", result, re.IGNORECASE)
        self.require(match is not None)
        current, minimum, maximum = map(int, match.groups())
        self.require(minimum == 0 and 0 <= current <= maximum <= 100)
        return current, maximum

    def set_volume(self, level):
        # Tone A is playing. Use the disposable handset's volume keys, then read the
        # media stream back independently. No mixer permission in the test players.
        self.stage = f"emulator volume keys to {level}"
        self.require(self.shell("getprop", "ro.kernel.qemu") == "1")
        current, maximum = self.read_volume()
        self.require(0 <= level <= maximum)
        for _ in range(3):
            delta = level - current
            if delta == 0:
                return
            key = "KEYCODE_VOLUME_UP" if delta > 0 else "KEYCODE_VOLUME_DOWN"
            self.shell("input", "keyevent", *([key] * abs(delta)))
            time.sleep(.65)
            current, _ = self.read_volume()
        self.require(current == level)

    def measure(self, phase, duration, audible=None):
        self.stage = phase
        # Drop the window straddling the command and the following decoder tail.
        start = max((int(m[1]) for line in self.logs() if (m := LEVELS.fullmatch(line))), default=0)
        end = start + 2 + duration
        received = {}
        deadline = time.monotonic() + duration + 12
        while end not in received and time.monotonic() < deadline:
            time.sleep(.5)
            for line in self.logs():
                sample = LEVELS.fullmatch(line)
                if sample and start + 2 < int(sample[1]) <= end:
                    received[int(sample[1])] = sample
        rows = received.values()
        self.require(len(rows) == duration)
        tone = median(float(row[2]) for row in rows)
        total = median(float(row[7]) for row in rows)
        self.report(f"{phase} seconds={duration} f440={tone:.1f} total={total:.1f} dBFS")
        if audible is True:
            self.require(tone > -35)
        elif audible is False:
            self.require(all(float(row[6]) < -65 for row in rows))

    def silence_and_volume(self):
        for tone in TONES:
            self.shell("am", "force-stop", APP + ".fixture." + tone.lower())
        self.player("silent")
        self.show()
        self.tap(CAST)
        self.tap("Allow sound", required=(NOTICE,))
        self.pick(True)
        original, maximum = self.read_volume()
        try:
            self.measure("Before first playback", 15, False)
            self.player("play")
            self.measure(f"First playback at {original}/{maximum}", 4, True)
            self.set_volume(0)
            self.measure(f"Muted at 0/{maximum}", 4)
            self.set_volume(maximum // 2)
            self.measure(f"Half volume at {maximum // 2}/{maximum}", 4, True)
            self.player("pause")
            self.measure("Paused", 30, False)
            self.player("play")
            self.measure("Resumed", 4, True)
        finally:
            self.set_volume(original)

    def allowed(self):
        self.first_request(True)
        self.pick(True)
        lines = self.wait("stage=window second=6 ")
        self.stage = "decoded tone levels"
        self.require(evaluate(lines, self.report))
        self.stop(True)
        self.silence_and_volume()
        self.stage = "withdraw recording permission"
        pid = self.shell("pidof", APP)
        self.require(pid.isdecimal())
        self.shell("pm", "revoke", APP, AUDIO)
        self.wait("stage=idle stop=false quiet=true")
        self.require(not self.granted())
        self.show()
        self.screen(CAST, required=(SETTING,), absent=(STOP, PICTURE, SOUND))
        self.require(self.shell("pidof", APP) != pid)
        self.report("Permission revoked. Sender died, receiver returned to idle without Stop. Restart showed no share.")

    def refused(self):
        # Independently repeat a first launch on this disposable emulator only.
        self.stage = "fresh emulator permission state"
        self.require(self.shell("pm", "clear", APP) == "Success")
        self.shell("pm", "clear-permission-flags", APP, AUDIO, "user-set", "user-fixed")
        self.shell("pm", "grant", APP, "android.permission.ACCESS_LOCAL_NETWORK")
        self.first_request(False)
        self.pick(False)
        self.stop(False)
        self.tap(CAST)
        self.pick(False)
        self.stop(False)
        self.report("Second picture-only share skipped both audio prompts.")
        self.tap(SETTING)
        self.tap("Allow sound", required=(NOTICE,))
        self.tap("Don't allow", CONTROLLER)
        self.tap(SETTING)
        self.tap("Open app settings", required=(NOTICE,))
        self.screen("Permissions", ("com.android.settings",))
        self.require(not self.granted())
        self.report("Permanent denial led to Android app settings only on explicit request.")

    def run(self):
        self.require(self.shell("getprop", "ro.kernel.qemu") == "1")
        self.require(self.shell("getprop", "ro.build.version.sdk") == "37")
        self.require(not self.granted())
        self.stage = "fixture installation"
        directory = Path(os.environ["TMPDIR"]) / "projection"
        for tone in TONES:
            self.adb("install", "-t", "--no-streaming", str(directory / (tone.lower() + ".apk")))
        for tone in TONES:
            self.shell("am", "start", "-W", "-n", f"{APP}.fixture.{tone.lower()}/.MainActivity")
        self.allowed()
        self.refused()


def check(adb, report):
    scenario = Scenario(adb, report)
    try:
        scenario.run()
        return 0
    except Exception:
        report(f"Sound check failed during {scenario.stage}.")
        return 1
