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
from struct import pack
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))  # The launcher uses python3 -I.
from bluetooth_hci import PORT, WIFI_PORT, Peripheral, Television, require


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
        # The fixture's shared handler includes the same endpoint inquiry on either route.
        local = HTTPSConnection("127.0.0.1", WIFI_PORT, timeout=1, context=self.client)
        try:
            local.request(method.decode("ascii"), path.decode("ascii"), bytes(body) if size else None,
                          {"AUTH": self.auth.decode("ascii"), "Content-Type": "application/json"})
            response = local.getresponse()
            payload = response.read(262145)
            require(response.status == 200 and len(payload) <= 262144)
        finally:
            local.close()
        self.requests += 1
        self.keys += path == b"/key_command/"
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
    def finish_channel(self):
        # Rotation and backgrounding can cancel an in-flight poll. Discard its partial data.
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
        peer.deadline = time.monotonic() + 240
        peer.advertise()
        (folder / "display-ready").write_text("ready\n")
        try:
            peer.serve(None)
        finally:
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
