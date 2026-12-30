"""Virtual LE radio for codeSetup.mjs and codeJoint.mjs. Carries one channel's bytes to a TV.

By default the TV is the TLS server of setupTv.mjs on loopback. With SETUP_AIR, the path of a Unix
socket, it is the guest of the Lumo TV project: each channel opens one connection and sends the
address from SETUP_ADDRESS (six bytes) and the PSM, and one byte 01 says that the TV has opened the
channel. TLS ends on the TV's side, so nothing here sees requests or keys. When the TV closes a
connection, the LE link is dropped as a real radio loss would do. The file setup-radio-off in TMPDIR
stops advertising, as if the TV had switched Bluetooth off. Runs only in the emulator's
loopback-only namespace and ends on SIGTERM.
"""
import os
from pathlib import Path
import select
import signal
import socket
from struct import pack, unpack_from
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))  # The launcher uses python3 -I.
from bluetooth_hci import PORT, Peripheral, require

PSM = 129
SERVER = 17347
DISCONNECT = 0x0406
AIR = os.environ.get("SETUP_AIR")
ADDRESS = os.environ.get("SETUP_ADDRESS", "C1:02:03:04:05:06")
OPENING = 11  # Seconds that the guest may need to open its channel.


class Channel:
    """The interface that Peripheral expects of its television, without any TLS or HTTP."""

    walk = handshake = True
    complete = False

    def __init__(self):
        self.item = {"ADDRESS": ADDRESS}
        self.sessions = 0
        self.socket = None

    def begin(self, psm):
        require(psm == PSM and self.socket is None)
        self.sessions += 1
        if not AIR:
            self.socket = socket.create_connection(("127.0.0.1", SERVER), timeout=2)
            self.socket.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            return
        self.socket = socket.socket(socket.AF_UNIX)
        self.socket.settimeout(OPENING)
        try:
            self.socket.connect(AIR)
            self.socket.sendall(bytes.fromhex(ADDRESS.replace(":", "")) + bytes([psm]))
            if self.socket.recv(1) == b"\1":
                return
        except OSError:
            pass
        # The phone gets its channel and loses the link at once, because the main loop reads the end.
        self.socket.close()
        self.socket, other = socket.socketpair()
        other.close()

    def receive(self, data):
        if self.socket:
            try:
                self.socket.sendall(data)
            except ConnectionError:
                pass  # The end of the connection is read in the main loop.
        return b""

    def end(self):
        if self.socket:
            self.socket.close()
            self.socket = None


class Radio(Peripheral):
    def __init__(self, link, off):
        super().__init__(link, Channel(), False)
        self.off = off
        self.deadline = time.monotonic() + 1800
        self.advertising = True
        self.closing = False

    def finish_channel(self):
        self.tv.end()
        self.peer = None
        self.credits = 0
        self.data.clear()
        self.sdu.clear()

    def signal(self, pdu):
        super().signal(pdu)
        if pdu[0] == 0x14:  # A question can be polled for a minute on one channel.
            cid, reply = self.pending.pop()
            self.pending.append((cid, reply[:10] + pack("<H", 16384) + reply[12:]))

    def upstream(self):
        try:
            data = self.tv.socket.recv(4096)
        except ConnectionError:
            data = b""
        if data:
            # Every piece is one SDU in one frame and starts with its own length.
            parts = (data[i:i + self.chunk] for i in range(0, len(data), self.chunk))
            self.data.extend(pack("<H", len(part)) + part for part in parts)
        else:
            self.tv.end()
            self.closing = True

    def flush(self):
        while self.slots:
            if self.pending:
                cid, pdu = self.pending.popleft()
            elif self.data and self.credits:
                cid, pdu = self.peer, self.data.popleft()
                self.credits -= 1
            else:
                return
            require(len(pdu) + 4 <= self.acl_size)
            self.link.sendall(pack("<BHHHH", 2, self.handle, len(pdu) + 4, len(pdu), cid) + pdu)
            self.slots -= 1

    def event(self, event, data):
        if event == 0x3e and data[0] in (1, 10):
            require(data[1] == 0 and self.handle is None)
            self.handle = unpack_from("<H", data, 2)[0]
            self.links += 1
            self.advertising = False
        elif event == 0x3e and data[0] == 6 and self.opcode != DISCONNECT:
            self.send_command(0x2020, data[1:] + bytes(4))
        elif event == 0x0e and self.opcode == 0x2020:
            self.opcode = 0
        elif event == 0x13:
            for i in range(data[0]):
                handle, count = unpack_from("<HH", data, 1 + 4 * i)
                if handle == self.handle:
                    self.slots += count
        elif event == 5 and self.handle == unpack_from("<H", data, 1)[0]:
            self.finish_channel()
            self.handle = None
            self.opcode = 0
            self.closing = False
            self.acl.clear()
            self.pending.clear()
            self.slots = self.capacity

    def advertise_when_free(self):
        wanted = not self.off.exists()
        if self.handle is None and wanted != self.advertising:
            self.command(0x200a, bytes([wanted]))
            self.advertising = wanted

    def run(self):
        while True:
            self.advertise_when_free()
            reads = [self.link] + ([self.tv.socket] if self.tv.socket else [])
            readable, _, _ = select.select(reads, [], [], .2)
            if self.tv.socket in readable:
                self.upstream()
            if self.link in readable:
                self.event(*self.packet())
            if self.handle is None:
                continue
            self.flush()
            # Deliver the last reply first, then end the link once.
            if self.closing and not self.data and not self.pending and self.slots == self.capacity \
                    and self.opcode != DISCONNECT:
                self.send_command(DISCONNECT, pack("<HB", self.handle, 0x13))


def main():
    require({name for _, name in socket.if_nameindex()} == {"lo"})
    scratch = Path(os.environ["TMPDIR"]).resolve()
    require(Path("/var/tmp") in scratch.parents)
    with socket.create_connection(("127.0.0.1", PORT), timeout=4) as link:
        link.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        radio = Radio(link, scratch / "setup-radio-off")
        radio.advertise()
        (scratch / "setup-radio-ready").write_text("ready\n")
        try:
            radio.run()
        finally:
            print("Virtual setup radio links", radio.links, "channels", radio.tv.sessions)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    try:
        main()
    except Exception as error:
        print("Virtual setup radio failed", type(error).__name__)
        raise SystemExit(1)
