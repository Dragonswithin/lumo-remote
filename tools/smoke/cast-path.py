"""Isolated UDP receiver and virtual cable for cast-tv --rehearse-path.

The caller has already created an empty network namespace. Nothing here uses the
host network. Only aggregate counts cross the namespace boundary.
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
port = 41000


def wait_until(ready):
    deadline = time.monotonic() + 15
    while not ready():
        if time.monotonic() >= deadline:
            raise TimeoutError()
        time.sleep(.02)


def receiver():
    (scratch / "peer").touch()
    wait_until(lambda: "fixture" in dict(socket.if_nameindex()).values())
    command(["ip", "addr", "add", address + "/24", "dev", "fixture"])
    command(["ip", "link", "set", "fixture", "up"])
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as main, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as alt:
        main.bind((address, port))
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


def path():
    if os.getpid() != 1 or list(dict(socket.if_nameindex()).values()) != ["lo"]:
        raise RuntimeError()
    command(["ip", "link", "set", "lo", "up"])
    with subprocess.Popen(["unshare", "-n", sys.executable, "-I", "-B", __file__, "receiver"],
                          stdin=subprocess.DEVNULL) as peer:
        try:
            wait_until(lambda: (scratch / "peer").exists())
            command(["ip", "link", "add", "testlink", "type", "veth", "peer", "name", "fixture", "netns", str(peer.pid)])
            command(["ip", "addr", "add", "192.168.57.2/24", "dev", "testlink"])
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
            result = TOOLS["transport"](TOOLS["PATH_TEST"])
            (scratch / "pathDone").touch()
            counters = json.loads(command(["nft", "-j", "list", "counters", "inet"]))["nftables"]
            totals = {c["name"]: int(c["packets"]) for item in counters if (c := item.get("counter"))}
            report("cable " + " ".join(f"{k}={totals[k]}" for k in ("sent", "same", "changed", "closed", "refused")))
            expected = {"sent": 7, "same": 4, "changed": 3, "closed": 1, "refused": 1}
            if result or peer.wait(timeout=5) or totals != expected:
                return 1
            return 0
        finally:
            if peer.poll() is None:
                peer.kill()
                peer.wait()


if __name__ == "__main__":
    try:
        raise SystemExit(receiver() if sys.argv[1:] == ["receiver"] else path())
    except Exception as error:
        TOOLS["failure"]("Isolated path", error)
        raise SystemExit(1)
