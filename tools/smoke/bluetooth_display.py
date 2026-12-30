"""Short-lived LE frontend for the screenshot TV. Both ends are fixed virtual peers.

The launcher supplies the same disposable leaf and synthetic pairing used over Wi-Fi.
Only Android's emulator namespace is supported. No device addresses or content are logged.
"""
from http.client import HTTPSConnection
import json
import os
from pathlib import Path
import signal
import socket
import ssl
from struct import pack, unpack_from
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))  # The launcher uses python3 -I.
from bluetooth_hci import PORT, WIFI_PORT, Peripheral, Television, require


class PointerTiming:
    """Only counters, durations and the current burst's clock. No coordinates or visit IDs."""

    def __init__(self):
        self.pending = None
        self.moves = self.replies = self.dropped = 0
        self.empty = self.rejected = 0
        self.actions = dict.fromkeys(("M", "W", "D1", "U1", "D2", "U2", "X"), 0)
        self.reply_total = self.reply_max = 0
        self.last_move = self.start = self.samples = 0
        self.longest = self.longest_samples = 0
        self.fast_requests = self.fast_updates = 0
        self.min_interval = self.last_interval = 0

    def move(self, now):
        self.moves += 1
        if not self.last_move or now - self.last_move > 0.35:
            self.start = now
            self.samples = 0
        self.samples += 1
        self.last_move = now
        if now - self.start >= self.longest:
            self.longest = now - self.start
            self.longest_samples = self.samples

    def put(self, started, body, payload):
        require(self.pending is None)
        if json.loads(payload)["STATUS"]["RESULT"] != "SUCCESS":
            self.rejected += 1
            return
        # The same TV handler validates both transports. Count movement packets once,
        # even if a single PUT coalesced several events.
        events = json.loads(body)["EVENTS"]
        if not events:
            self.empty += 1
        for event in events:
            self.actions[event["T"] + str(event.get("B", ""))] += 1
        if any(event["T"] == "M" for event in events):
            self.move(started)
        closing = bool(events and events[-1]["T"] == "X")
        if closing:
            self.last_move = 0
        self.pending = started, closing

    def report(self):
        rate = (self.longest_samples - 1) / self.longest if self.longest else 0
        print("Virtual LE pointer",
              " ".join(f"{key}={value}" for key, value in self.actions.items()),
              f"empty={self.empty} rejected={self.rejected}",
              f"moves={self.moves} longestSamples={self.longest_samples} longestMs={self.longest * 1000:.0f}",
              f"updatesPerSec={rate:.2f} replies={self.replies} dropped={self.dropped}",
              f"peerReplyMeanMs={self.reply_total / max(self.replies, 1):.2f} peerReplyMaxMs={self.reply_max:.2f}",
              f"fastRequests={self.fast_requests} fastUpdates={self.fast_updates}",
              f"minIntervalMs={self.min_interval:.2f} lastIntervalMs={self.last_interval:.2f}")


class Display(Television):
    def __init__(self, folder):
        state = json.loads((folder / "remote.json").read_bytes())
        tv = next(row for row in state["devices"] if row["id"] == state["selected"])
        require(tv["host"] == "10.0.2.2" and tv["port"] == WIFI_PORT)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(folder / "cert", folder / "key")
        super().__init__(context, tv["bluetooth_control"], tv["auth"], walk=True)
        # An open-ended request stream per channel, bounded by the screenshot deadline.
        self.plan = ((self.item["PSM"], ()),) * 256
        self.client = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        self.client.load_verify_locations(cafile=str(folder / "cert"))
        self.last_volume_target = None
        self.pointer = PointerTiming() if os.environ.get("LUMO_POINTER") == "1" else None
        self.library = os.environ.get("LUMO_LIBRARY_BT") == "1"
        self.local = HTTPSConnection("127.0.0.1", WIFI_PORT, timeout=1, context=self.client)
        self.local_last = 0

    def request(self, buffer, wifi=False):
        head, split, body = buffer.partition(b"\r\n\r\n")
        if not split:
            return
        first, *lines = bytes(head).split(b"\r\n")
        method, path, version = first.split(b" ")
        require(not wifi and method in (b"GET", b"PUT") and version == b"HTTP/1.1")
        require(path.startswith(b"/") and not path.startswith(b"//"))
        headers = dict(line.split(b": ", 1) for line in lines)
        require(len(headers) == len(lines) and headers[b"Host"] == self.host and headers[b"AUTH"] == self.auth)
        size = int(headers.get(b"Content-Length", b"0"))
        require(0 <= size <= 4096)
        if len(body) < size:
            return
        require(len(body) == size)
        library = self.library and path.partition(b"?")[0] == b"/lumo/player/library"
        if library:
            # The shared simulator removes this local marker before evaluating a request.
            path += b"&virtual-le" if b"?" in path else b"?virtual-le"
        # Reuse the isolated TV handler for a swipe without an extra TLS handshake per move.
        started = time.monotonic()
        if started - self.local_last > 2:
            self.local.close()
        self.local.request(method.decode("ascii"), path.decode("ascii"), bytes(body) if size else None,
                           {"AUTH": self.auth.decode("ascii"), "Content-Type": "application/json", "X-Virtual-LE": "1"})
        response = self.local.getresponse()
        limit = 4096 if library else 262144
        payload = response.read(limit + 1)
        require(response.status == 200 and len(payload) <= limit)
        if self.pointer or self.library:
            self.local_last = time.monotonic()
        else:
            self.local.close()
        self.requests += 1
        self.keys += path == b"/key_command/"
        if self.pointer and method == b"PUT" and path == b"/lumo/pointer":
            self.pointer.put(started, body, payload)
        if path == b"/lumo/bluetooth":
            require(json.loads(payload)["ITEM"] == self.item)
            print("Virtual LE endpoint confirmed", self.sessions + 1, "requests", self.requests)
        if method == b"GET" and path == b"/lumo/volume":
            reply = json.loads(payload)
            result = reply["STATUS"]["RESULT"]
            require(result in ("URI_NOT_FOUND", "SUCCESS"))
            target = "MISSING"
            if result == "SUCCESS":
                target = reply["ITEM"]["TARGET"]
                require(reply["ITEM"]["VERSION"] == 1 and target in ("TV", "SOUNDBAR", "NONE"))
            if target != self.last_volume_target:
                print("Virtual LE volume target", target)
                self.last_volume_target = target
        return f"HTTP/1.1 200 OK\r\nContent-Length: {len(payload)}\r\n\r\n".encode() + payload


class DisplayPeer(Peripheral):
    def packet(self):
        event, data = super().packet()
        stats = self.tv.pointer
        if stats and event == 0x3e:
            # LE Meta Event. The controller reports intervals in units of 1.25 ms.
            if data[0] == 6 and len(data) == 11 and unpack_from("<H", data, 1)[0] == self.handle:
                stats.fast_requests += unpack_from("<H", data, 5)[0] <= 12
            if data[0] == 3 and data[1] == 0 and unpack_from("<H", data, 2)[0] == self.handle:
                interval = unpack_from("<H", data, 4)[0] * 1.25
                stats.fast_updates += interval <= 15
                stats.min_interval = min(stats.min_interval or interval, interval)
                stats.last_interval = interval
        return event, data

    def flush(self):
        super().flush()
        stats = self.tv.pointer
        if stats and stats.pending is not None and not self.data:
            started, closing = stats.pending
            stats.pending = None
            elapsed = (time.monotonic() - started) * 1000
            stats.replies += 1
            stats.reply_total += elapsed
            stats.reply_max = max(stats.reply_max, elapsed)
            if closing:
                stats.report()

    def finish_channel(self):
        # Rotation and backgrounding can cancel an in-flight poll. Discard its partial data.
        stats = self.tv.pointer
        if stats:
            stats.last_move = 0
            stats.dropped += stats.pending is not None
            stats.pending = None
        self.tv.buffer.clear()
        self.data.clear()
        self.sdu.clear()
        super().finish_channel()

    def signal(self, pdu):
        super().signal(pdu)
        if pdu[0] == 0x14:
            # This stream can stay open for several minutes of remote status polling.
            cid, reply = self.pending.pop()
            self.pending.append((cid, reply[:10] + pack("<H", 16384) + reply[12:]))


def main():
    require({name for _, name in socket.if_nameindex()} == {"lo"})
    folder = Path(sys.argv[1]).resolve()
    require(folder.parent == Path(os.environ["TMPDIR"]).resolve() and Path("/var/tmp") in folder.parents)
    require(folder.name.startswith("bluetooth-screens-"))
    tv = Display(folder)
    with socket.create_connection(("127.0.0.1", PORT), timeout=4) as link:
        link.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        peer = DisplayPeer(link, tv, False)
        peer.deadline = time.monotonic() + (480 if tv.pointer or tv.library else 240)
        peer.advertise()
        (folder / "display-ready").write_text("ready\n")
        try:
            peer.serve(None)
        finally:
            tv.local.close()
            if tv.pointer:
                tv.pointer.report()
            if peer.handle is not None:
                peer.send_command(0x0406, pack("<HB", peer.handle, 0x13))
            print("Virtual display", peer.counts())


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    try:
        main()
    except Exception as error:
        print("Virtual display failed", type(error).__name__)
        raise SystemExit(1)
