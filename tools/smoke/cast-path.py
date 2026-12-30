"""Isolated UDP receiver and virtual cable for cast-tv --rehearse-path.

The caller has already created an empty network namespace. Nothing here uses the
host network. The optional plain run receives a 15 second video and audio stream.
Only aggregate counts and durations cross the namespace boundary.
"""
import json
import os
from pathlib import Path
import runpy
import socket
import struct
import subprocess
import sys
import time

TOOLS = runpy.run_path(str(Path(__file__).with_name("cast-tv")))
command = TOOLS["command"]
report = TOOLS["report"]
scratch = Path(os.environ["TMPDIR"])
address = TOOLS["FIXTURE"]
client = "192.168.57.2"
port = 41000


def wait_until(ready):
    deadline = time.monotonic() + 15
    while not ready():
        if time.monotonic() >= deadline:
            raise TimeoutError()
        time.sleep(.02)


class Track:
    """Keep just the current frame's fragment numbers. Never retain the encrypted payload."""

    def __init__(self, receiver_id, clock):
        self.receiver_id = receiver_id
        self.clock = clock
        self.source = None
        self.pts = self.frame = self.last = -1
        self.parts = set()
        self.frames = self.packets = self.duplicates = self.skipped = self.partial = 0
        self.first = self.latest = self.gap = 0
        self.first_pts = self.latest_pts = self.pts_gap = 0

    @property
    def incomplete(self):
        return len(self.parts) != self.last + 1

    def accept(self, data, now):
        self.packets += 1
        pts, source, flags, frame, part, last = struct.unpack_from(">IIBBHH", data, 4)
        # The encoder bounds access units to 1 MiB, with 1181 payload bytes per full fragment.
        if ((self.source is not None and source != self.source) or flags not in (0x40, 0xc0) or
                not part <= last <= (1_048_576 - 1) // 1181 or bool(data[1] & 128) != (part == last)):
            raise ValueError()
        self.source = source
        if pts > self.pts:
            if self.frame >= 0:
                self.skipped += (frame - self.frame - 1) & 255
                self.partial += self.incomplete
            self.pts, self.frame, self.last = pts, frame, last
            self.parts.clear()
        if pts < self.pts or part in self.parts:
            self.duplicates += 1
            return None
        if (frame, last) != (self.frame, self.last):
            raise ValueError()
        self.parts.add(part)
        if self.incomplete:
            return None
        if self.frames:
            self.gap = max(self.gap, now - self.latest)
            self.pts_gap = max(self.pts_gap, pts - self.latest_pts)
        else:
            self.first, self.first_pts = now, pts
        self.latest, self.latest_pts = now, pts
        self.frames += 1
        return struct.pack(">HHII4sBBH", 0x8fce, 4, self.receiver_id, source, b"CAST", frame, 0, 250)

    def continuous(self, name, reports):
        seconds = self.latest - self.first
        media = (self.latest_pts - self.first_pts) / self.clock
        gap = max(self.gap, self.pts_gap / self.clock)
        count = reports.get(self.source, 0)
        report(f"fixture {name} packets={self.packets} complete={self.frames} reports={count} "
               f"spanMs={round(seconds * 1000)} rtpSpanMs={round(media * 1000)} maxGapMs={round(gap * 1000)} "
               f"duplicatesOrLate={self.duplicates} skipped={self.skipped} partial={self.partial + self.incomplete}")
        return min(seconds, media) >= 12 and gap < 2 and count >= 12


def stream(main):
    video, audio = Track(517, 90_000), Track(518, 48_000)
    tracks = {101: video, 96: audio}
    reports = {}
    packets = replies = 0
    sender = None
    deadline = time.monotonic() + 240
    main.settimeout(.25)
    while time.monotonic() < deadline:
        try:
            data, peer = main.recvfrom(1201)
        except socket.timeout:
            if (scratch / "pathDone").exists():
                break
            continue
        if sender is None:
            if peer[0] != client:
                raise ValueError()
            sender = peer
            deadline = time.monotonic() + 25
        if peer != sender or not 20 <= len(data) <= 1200 or data[0] != 0x80:
            raise ValueError()
        packets += 1
        if data[:4] == b"\x80\xc8\x00\x06" and len(data) == 28:
            source = struct.unpack_from(">I", data, 4)[0]
            if source not in reports and len(reports) == 2:
                raise ValueError()
            reports[source] = reports.get(source, 0) + 1
            continue
        track = tracks.get(data[1] & 127)
        if track is None:
            raise ValueError()
        ack = track.accept(data, time.monotonic())
        if ack is not None:
            main.sendto(ack, sender)
            replies += 1
    picture_ok = video.continuous("video", reports)
    sound_ok = audio.continuous("audio", reports)
    report(f"fixture datagrams={packets} repliesSamePort={replies}")
    if not picture_ok or not sound_ok or video.source == audio.source:
        return 1
    (scratch / "stream-counts").write_text(json.dumps({"sent": packets, "same": replies}))
    return 0


def receiver(plain):
    (scratch / "peer").touch()
    wait_until(lambda: "fixture" in dict(socket.if_nameindex()).values())
    command(["ip", "addr", "add", address + "/24", "dev", "fixture"])
    command(["ip", "link", "set", "fixture", "up"])
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as main:
        main.bind((address, port))
        if plain:
            (scratch / "listening").touch()
            return stream(main)
        return seven_packets(main)


def seven_packets(main):
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as alt:
        alt.bind((address, port + 1))
        main.settimeout(240)
        (scratch / "listening").touch()
        seen = set()
        direct = changed = full = 0
        try:
            for _ in range(7):
                data, peer = main.recvfrom(2048)
                if len(data) != 1200 or data[0] != 0x80 or data[1] != (0x80 | 101):
                    raise ValueError()
                frame = data[13]
                if frame not in range(7) or frame in seen:
                    raise ValueError()
                seen.add(frame)
                ack = struct.pack(">HHI4s4sBBH", 0x8fce, 4, 517, data[8:12], b"CAST", frame, 0, 250)
                if frame in (2, 4, 6):
                    # A valid, unfamiliar RTCP APP block makes a full-size compound reply.
                    ack += struct.pack(">HHI4s", 0x80cc, 294, 517, b"TEST") + bytes(1168)
                    full += 1
                if frame in (3, 4, 5):
                    alt.sendto(ack, peer)
                    changed += 1
                else:
                    main.sendto(ack, peer)
                    direct += 1
                main.settimeout(4)
        finally:
            report(f"fixture media1200={len(seen)} repliesSamePort={direct} repliesChangedPort={changed} fullSize={full}")
        # Keep the isolated peer alive for the single closed-port control.
        wait_until(lambda: (scratch / "pathDone").exists())
    return 0


def path(plain):
    if os.getpid() != 1 or list(dict(socket.if_nameindex()).values()) != ["lo"]:
        raise RuntimeError()
    command(["ip", "link", "set", "lo", "up"])
    args = ["unshare", "-n", sys.executable, "-I", "-B", __file__, "receiver"]
    if plain:
        args.append("plain")
    with subprocess.Popen(args, stdin=subprocess.DEVNULL) as peer:
        try:
            wait_until(lambda: (scratch / "peer").exists())
            command(["ip", "link", "add", "testlink", "type", "veth", "peer", "name", "fixture", "netns", str(peer.pid)])
            command(["ip", "addr", "add", client + "/24", "dev", "testlink"])
            command(["ip", "link", "set", "testlink", "up"])
            command(["ip", "route", "add", "default", "via", "192.168.57.254"])
            wait_until(lambda: (scratch / "listening").exists())
            command(["nft", "-f", "-"], data=f"""
table inet cable {{
    counter sent {{ }}
    counter same {{ }}
    counter changed {{ }}
    counter refused {{ }}
    counter closed {{ }}
    chain outbound {{
        type filter hook output priority filter; policy accept;
        ip daddr {address} udp dport {port} counter name sent
        ip daddr {address} udp dport {port + 2} counter name closed
    }}
    chain inbound {{
        type filter hook input priority filter; policy accept;
        ip saddr {address} udp sport {port} counter name same
        ip saddr {address} udp sport {port + 1} counter name changed
        icmp type destination-unreachable icmp code port-unreachable counter name refused
    }}
}}
""")
            result = TOOLS["transport"](TOOLS["PLAIN_TEST"] if plain else TOOLS["PATH_TEST"])
            (scratch / "pathDone").touch()
            # Collect the stream summary even when Android reports a failure.
            status = peer.wait(timeout=5) if plain or not result else 1
            counters = json.loads(command(["nft", "-j", "list", "counters", "inet"]))["nftables"]
            totals = {c["name"]: int(c["packets"]) for item in counters if (c := item.get("counter"))}
            report("cable " + " ".join(f"{k}={totals[k]}" for k in ("sent", "same", "changed", "closed", "refused")))
            if result or status:
                return 1
            if plain:
                expected = {"changed": 0, "closed": 0, "refused": 0}
                expected.update(json.loads((scratch / "stream-counts").read_text()))
            else:
                expected = {"sent": 7, "same": 4, "changed": 3, "closed": 1, "refused": 1}
            return 0 if totals == expected else 1
        finally:
            if peer.poll() is None:
                peer.kill()
                peer.wait()


if __name__ == "__main__":
    try:
        args = sys.argv[1:]
        if args not in ([], ["plain"], ["receiver"], ["receiver", "plain"]):
            raise ValueError()
        raise SystemExit(receiver("plain" in args) if "receiver" in args else path("plain" in args))
    except Exception as error:
        TOOLS["failure"]("Isolated path", error)
        raise SystemExit(1)
