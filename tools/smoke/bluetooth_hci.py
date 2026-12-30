"""Short-lived virtual Lumo TV on netsim's H4 socket, in the offline emulator namespace.

Two sequential LE credit-based channels share an ephemeral TLS leaf. The virtual TV closes
each channel partway through a reply and changes PSM between sessions. The only socket
opened here is TCP to a fixed loopback port. No host Bluetooth adapter is involved.
"""
from collections import deque
import json
import os
from pathlib import Path
import runpy
import signal
import socket
import ssl
from struct import pack, unpack, unpack_from
import tempfile
import time
import uuid


PORT = 39431
BEACON = bytes([2, 1, 6, 17, 7]) + uuid.UUID("64b0f7d5-93a2-42e0-90e9-3b7d89898a3a").bytes[::-1]
CID = 0x40
MTU = 512
MPS = 128
ENDPOINT = b"GET /lumo/bluetooth"
POWER = b"GET /state/device/power_mode"
KEY = b"PUT /key_command/"
SESSIONS = ((128, (ENDPOINT, POWER, KEY, POWER, POWER)), (191, (ENDPOINT, POWER, KEY)))
BACK = {"KEYLIST": [{"CODESET": 4, "CODE": 0, "ACTION": "KEYPRESS"}]}


def require(condition):
    if not condition:
        raise ValueError()


def terminate(_signum, _frame):
    # Unwind the socket and temporary certificate before printing the failed stage.
    raise InterruptedError()


class Television:
    def __init__(self, context, item, token):
        self.item = item
        self.auth = token.encode()
        context.num_tickets = 0
        self.context = context
        self.sessions = 0
        self.requests = 0
        self.keys = 0
        self.partial = 0

    def begin(self, psm):
        expected, self.order = SESSIONS[self.sessions]
        require(psm == expected)
        self.item = dict(self.item, PSM=expected)
        self.input = ssl.MemoryBIO()
        self.output = ssl.MemoryBIO()
        self.tls = self.context.wrap_bio(self.input, self.output, server_side=True)
        self.handshake = False
        self.buffer = bytearray()
        self.count = 0

    @property
    def complete(self):
        return self.count == len(self.order)

    def receive(self, data):
        self.input.write(data)
        try:
            if not self.handshake:
                self.tls.do_handshake()
                self.handshake = True
            while True:
                chunk = self.tls.read(4096)
                if not chunk:
                    break
                self.buffer.extend(chunk)
                require(len(self.buffer) < 8192)
                self.request()
        except ssl.SSLWantReadError:
            pass
        return self.output.read()

    def request(self):
        head, split, body = self.buffer.partition(b"\r\n\r\n")
        if not split:
            return
        first, *lines = bytes(head).split(b"\r\n")
        require(not self.complete and first == self.order[self.count] + b" HTTP/1.1")
        request = self.order[self.count]
        fields = dict(line.split(b": ", 1) for line in lines)
        require(len(fields) == len(lines) and fields[b"AUTH"] == self.auth)
        require(fields[b"Host"] == b"192.168.66.1:7345")
        size = int(fields.get(b"Content-Length", b"0"))
        require(0 <= size <= 4096)
        if len(body) < size:
            return
        # No pipelining or replay. Expect exactly one native Back key on each channel.
        require(len(body) == size and (json.loads(body) == BACK if request == KEY else not body))
        self.buffer.clear()
        reply = {"STATUS": {"RESULT": "SUCCESS"}, "URI": first.split()[1].decode()}
        if request == ENDPOINT:
            reply["ITEM"] = self.item
            reply["PADDING"] = "x" * 1024  # Force multiple SDUs for one HTTP body.
        elif request == POWER:
            reply["ITEMS"] = [{"CNAME": "power_mode", "VALUE": 1}]
        else:
            self.keys += 1
        payload = json.dumps(reply).encode()
        header = f"HTTP/1.1 200 OK\r\nContent-Length: {len(payload)}\r\n\r\n".encode()
        self.requests += 1
        self.count += 1
        if self.complete:
            # A valid TLS record, but a short HTTP body. The key has already been applied.
            payload = payload[:3]
            self.partial += 1
        self.tls.write(header + payload)


class Peripheral:
    """HCI runs over loopback TCP. Remote L2CAP credits and controller ACL slots are independent."""

    def __init__(self, link, tv):
        self.link = link
        self.tv = tv
        self.deadline = time.monotonic() + 90
        self.handle = None
        self.acl = bytearray()
        self.sdu = bytearray()
        self.peer = None
        self.pending = deque()
        self.data = deque()
        self.credits = 0
        self.links = 0
        self.att_links = set()
        self.channel_links = set()
        self.updates = 0
        self.disconnecting = None
        self.opcode = 0
        self.signal_code = 0
        self.stage = "controller"

    def counts(self):
        return (f"sessions={self.tv.sessions} requests={self.tv.requests} keys={self.tv.keys} "
                f"partial={self.tv.partial} links={self.links} attLinks={len(self.att_links)} "
                f"shared={len(self.att_links & self.channel_links)} updates={self.updates}")

    def take(self, size):
        packet = bytearray()
        while len(packet) < size:
            remaining = self.deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError()
            self.link.settimeout(remaining)
            part = self.link.recv(size - len(packet))
            if not part:
                raise EOFError()
            packet.extend(part)
        return bytes(packet)

    def packet(self):
        kind = self.take(1)[0]
        if kind == 4:  # H4 Event
            event, length = self.take(2)
            return event, self.take(length)
        require(kind == 2)  # H4 ACL
        flags, length = unpack("<HH", self.take(4))
        require(length <= 4096 and self.handle is not None)
        self.fragment(flags, self.take(length))
        return None, b""

    def send_command(self, opcode, args):
        self.opcode = opcode
        self.link.sendall(pack("<BHB", 1, opcode, len(args)) + args)

    def command(self, opcode, args=b""):
        self.stage = "HCI command"
        self.send_command(opcode, args)
        while True:
            event, payload = self.packet()
            if event == 0x0e:  # Command Complete
                require(unpack_from("<H", payload, 1)[0] == opcode and payload[3] == 0)
                self.opcode = 0
                return payload[4:]
            if event == 0x0f:
                require(payload[0] == 0)

    def advertise(self):
        self.command(0x0c03)  # Reset this virtual controller only.
        self.command(0x0c01, pack("<Q", (1 << 61) | 0x1fffffff))  # Include LE Meta Events.
        # LE Connection Complete, Update Complete and Remote Connection Parameter Request.
        self.command(0x2001, pack("<Q", 0x25))
        self.acl_size, self.slots = unpack("<HB", self.command(0x2002))
        if not self.slots:
            self.acl_size, _, self.slots, _ = unpack("<HBHH", self.command(0x1005))
        require(self.acl_size >= 27 and self.slots > 0)
        self.capacity = self.slots
        address = bytes.fromhex(self.tv.item["ADDRESS"].replace(":", ""))
        self.command(0x2005, address[::-1])
        # Connectable undirected legacy advertising, random own address, all three channels.
        self.command(0x2006, pack("<HHBBB6sBB", 32, 48, 0, 1, 0, bytes(6), 7, 0))
        self.command(0x2008, pack("<B31s", len(BEACON), BEACON))
        self.listen()

    def listen(self):
        self.command(0x200a, b"\x01")
        self.stage = "waiting for LE"

    def serve(self):
        while self.tv.sessions < len(SESSIONS):
            event, data = self.packet()
            if event == 0x3e and data[0] in (1, 10):
                require(data[1] == 0 and self.handle is None and data[4] == 1)
                self.handle = unpack_from("<H", data, 2)[0]
                self.links += 1
                self.stage = "waiting for L2CAP"
            elif event == 0x3e and data[0] == 6:
                # Accept the central's proposed interval, latency and supervision timeout.
                # Service ACL traffic while waiting for the command completion.
                require(len(data) == 11 and unpack_from("<H", data, 1)[0] == self.handle)
                self.send_command(0x2020, data[1:] + bytes(4))
            elif event == 0x0e and self.opcode == 0x2020:
                require(unpack_from("<H", data, 1)[0] == self.opcode and data[3] == 0)
                self.opcode = 0
            elif event == 0x3e and data[0] == 3:
                if data[1] == 0 and unpack_from("<H", data, 2)[0] == self.handle:
                    self.updates += 1
            elif event == 0x13:  # Number Of Completed Packets
                for i in range(data[0]):
                    handle, count = unpack_from("<HH", data, 1 + 4*i)
                    if handle == self.handle:
                        self.slots += count
            elif event == 5:  # Android may drop LE between credit-based channels.
                require(data[0] == 0 and unpack_from("<H", data, 1)[0] == self.handle)
                if self.peer is not None:
                    self.finish_channel()
                self.handle = None
                self.acl.clear()
                self.pending.clear()
                self.slots = self.capacity
                if self.tv.sessions < len(SESSIONS):
                    self.listen()
                continue
            self.flush()
        require(self.tv.requests == 8 and self.tv.keys == self.tv.partial == 2)

    def finish_channel(self):
        require(self.disconnecting is not None and self.tv.complete)
        require(not self.tv.buffer and not self.data and not self.sdu)
        self.peer = self.disconnecting = None
        self.credits = 0
        self.tv.sessions += 1
        self.stage = "waiting for L2CAP"

    def flush(self):
        while self.slots:
            if self.pending:
                cid, pdu = self.pending.popleft()
            elif self.data and self.credits:
                cid, chunk = self.peer, self.data.popleft()
                pdu = pack("<H", len(chunk)) + chunk
                self.credits -= 1
            elif self.peer is not None and self.tv.complete and not self.data and self.disconnecting is None:
                # Give the Android socket reader time to consume the partial body. Signalling
                # uses the same ACL queue, so the disconnect follows the last encrypted SDU.
                time.sleep(.15)
                self.stage = "L2CAP disconnect"
                self.signal_code = 6
                self.disconnecting = 0x71 + self.tv.sessions
                cid, pdu = 5, pack("<BBHHH", 6, self.disconnecting, 4, self.peer, CID)
            else:
                return
            require(len(pdu) + 4 <= self.acl_size)
            # PB=0, first non-flushable ACL packet. Each outbound PDU fits one ACL slot.
            self.link.sendall(pack("<BHHHH", 2, self.handle, len(pdu) + 4, len(pdu), cid) + pdu)
            self.slots -= 1

    def fragment(self, flags, part):
        require(flags & 0xfff == self.handle)
        continuation = (flags >> 12) & 3 == 1
        require(bool(self.acl) == continuation)
        self.acl.extend(part)
        if len(self.acl) < 4:
            return
        size, cid = unpack_from("<HH", self.acl)
        require(size <= 1024 and len(self.acl) <= size + 4)
        if len(self.acl) != size + 4:
            return
        pdu = bytes(self.acl[4:])
        self.acl.clear()
        if cid == 5:
            self.signal(pdu)
        elif cid == 4:  # Empty ATT table. Discovery is optional and never gates L2CAP.
            self.att_links.add(self.links)
            if pdu[0] == 2:
                self.pending.append((4, pack("<BH", 3, 23)))
            elif not pdu[0] & 0x40 and pdu[0] != 0x1e:
                self.pending.append((4, bytes([1, pdu[0]]) + pdu[1:3].ljust(2, b"\0") + b"\x0a"))
        elif cid == 6:
            self.pending.append((6, b"\x05\x05"))  # Pairing not supported.
        elif cid == CID and self.peer is not None:
            self.receive(pdu)
        else:
            raise ValueError()

    def signal(self, pdu):
        code, ident, size = unpack_from("<BBH", pdu)
        self.signal_code = code
        require(ident and len(pdu) == size + 4)
        body = pdu[4:]
        if code == 0x14:  # LE Credit Based Connection Request
            psm, peer, mtu, mps, credits = unpack("<5H", body)
            require(self.peer is None and 64 <= peer < 128)
            require(mtu >= 23 and mps >= 23)
            self.tv.begin(psm)
            self.channel_links.add(self.links)
            self.peer, self.credits = peer, credits
            self.chunk = min(MTU, mtu, mps - 2, self.acl_size - 6)
            self.stage = "TLS"
            reply = 0x15, pack("<5H", CID, MTU, MPS, 512, 0)
        elif code == 0x16:
            cid, extra = unpack("<HH", body)
            require(self.peer is not None and cid in (self.peer, CID) and extra > 0)
            self.credits += extra
            return
        elif code == 7:  # Response echoes the remote DCID and local SCID in our request.
            require(ident == self.disconnecting and unpack("<HH", body) == (self.peer, CID))
            self.finish_channel()
            return
        elif code == 6:  # A crossed disconnect still gets its own acknowledgement.
            require(self.disconnecting is not None)
            require(unpack("<HH", body) == (CID, self.peer))
            reply = 7, body
        elif code == 1:
            raise ValueError()
        elif code == 0x12:
            require(len(body) == 8)
            reply = 0x13, pack("<H", 0)  # Accept a connection parameter update.
        else:
            reply = 1, pack("<H", 0)  # Command not understood.
        response, data = reply
        self.pending.append((5, pack("<BBH", response, ident, len(data)) + data))

    def receive(self, pdu):
        require(0 < len(pdu) <= MPS)
        self.sdu.extend(pdu)
        size = unpack_from("<H", self.sdu)[0]
        require(0 < size <= MTU and len(self.sdu) <= size + 2)
        if len(self.sdu) == size + 2:
            response = self.tv.receive(bytes(self.sdu[2:]))
            self.sdu.clear()
            if self.tv.handshake:
                self.stage = "HTTP"
            self.data.extend(response[i:i+self.chunk] for i in range(0, len(response), self.chunk))


def main():
    device = None
    try:
        signal.signal(signal.SIGTERM, terminate)
        require({name for _, name in socket.if_nameindex()} == {"lo"})
        scratch = Path(os.environ["TMPDIR"]).resolve()
        require(Path("/var/tmp") in scratch.parents)
        fixture = runpy.run_path(str(Path(__file__).with_name("bluetooth_test.py")))
        ready = scratch / "bluetooth-ready"
        with tempfile.TemporaryDirectory(dir=scratch) as directory:
            folder = Path(directory)
            context, pin = fixture["certificate"](folder)
            tv = Television(context, fixture["ITEM"], fixture["TOKEN"])
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as link:
                link.settimeout(4)
                link.connect(("127.0.0.1", PORT))
                link.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                device = Peripheral(link, tv)
                device.advertise()
                (folder / "pin").write_text(pin)
                os.link(folder / "pin", ready)
                try:
                    device.serve()
                finally:
                    ready.unlink(missing_ok=True)
        print("PASS virtual LE", device.counts())
        return 0
    except Exception as error:
        stage = device.stage if device else "offline fixture setup"
        detail = (f" opcode={device.opcode:04x} signal={device.signal_code:02x} {device.counts()}"
                  if device else "")
        print(f"FAIL {stage} ({type(error).__name__}){detail}")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
