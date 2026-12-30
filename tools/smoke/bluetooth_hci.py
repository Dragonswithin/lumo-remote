"""Short-lived virtual Lumo TV on netsim's H4 socket, in the offline emulator namespace.

By default the TV closes two channels partway through replies and changes PSM in between.
With --drop-first it first drops an LE link before accepting any L2CAP channel.
With --walk Android closes seven channels after full replies, five upon Wi-Fi recovery,
one on screen off and one on leaving the app. The Wi-Fi fixture shares the ephemeral TLS
leaf with the LE peer. Both sockets use fixed loopback ports. No host Bluetooth adapter.
"""
from collections import deque
from contextlib import nullcontext
import json
import os
from pathlib import Path
import runpy
import select
import signal
import socket
import ssl
from struct import pack, unpack, unpack_from
import sys
import tempfile
import time
import uuid


PORT = 39431
WIFI_PORT = 17345
BEACON = bytes([2, 1, 6, 17, 7]) + uuid.UUID("64b0f7d5-93a2-42e0-90e9-3b7d89898a3a").bytes[::-1]
CID = 0x40
MTU = 512
MPS = 128
ENDPOINT = b"GET /lumo/bluetooth"
VOLUME = b"GET /lumo/volume"
SPEAKERS = b"GET /menu_native/dynamic/tv_settings/audio/tv_speakers"
POWER = b"GET /state/device/power_mode"
KEY = b"PUT /key_command/"
SESSIONS = ((128, (ENDPOINT, POWER, KEY, POWER, POWER)), (191, (ENDPOINT, POWER, KEY)))
BACK = {"KEYLIST": [{"CODESET": 4, "CODE": 0, "ACTION": "KEYPRESS"}]}
VOLUME_UP = {"KEYLIST": [{"CODESET": 5, "CODE": 1, "ACTION": "KEYPRESS"}]}
# One live destination per channel. KEY always means Back. Only the second channel takes Volume Up.
WALK = (
    ("TV", (ENDPOINT, VOLUME, KEY, KEY)),
    ("SOUNDBAR", (ENDPOINT, VOLUME, KEY, VOLUME_UP, KEY)),
    ("NONE", (ENDPOINT, VOLUME, KEY, KEY)),
    (None, (ENDPOINT, VOLUME, SPEAKERS, KEY, KEY)),
    ("TV", (ENDPOINT, VOLUME, KEY, KEY)),
    ("SOUNDBAR", (ENDPOINT, VOLUME, KEY)),
    ("NONE", (ENDPOINT, VOLUME, KEY)),
)


def require(condition):
    if not condition:
        raise ValueError()


def terminate(_signum, _frame):
    # Unwind the socket and temporary certificate before printing the failed stage.
    raise InterruptedError()


class Television:
    def __init__(self, context, item, token, walk):
        self.walk = walk
        self.plan = tuple((128, order) for _, order in WALK) if walk else SESSIONS
        self.host = f"10.0.2.2:{WIFI_PORT}".encode() if walk else b"192.168.66.1:7345"
        self.wifi_keys = self.wifi_reads = 0
        self.volume_reads = self.speaker_reads = 0
        self.wifi_checked = False
        self.item = item
        self.auth = token.encode()
        context.num_tickets = 0
        self.context = context
        self.sessions = self.requests = self.keys = self.partial = 0

    def begin(self, psm):
        expected, self.order = self.plan[self.sessions]
        require(psm == expected)
        self.item = dict(self.item, PSM=expected)
        self.input = ssl.MemoryBIO()
        self.output = ssl.MemoryBIO()
        self.tls = self.context.wrap_bio(self.input, self.output, server_side=True)
        self.handshake = False
        self.buffer = bytearray()
        self.count = 0
        self.volume_at = None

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
                reply = self.request(self.buffer)
                if reply:
                    self.tls.write(reply)
                    self.buffer.clear()
        except ssl.SSLWantReadError:
            pass
        return self.output.read()

    def request(self, buffer, wifi=False):
        head, split, body = buffer.partition(b"\r\n\r\n")
        if not split:
            return
        first, *lines = bytes(head).split(b"\r\n")
        request, protocol = first.rsplit(b" ", 1)
        require(protocol == b"HTTP/1.1")
        fields = {name.lower(): value for name, value in (line.split(b": ", 1) for line in lines)}
        require(len(fields) == len(lines) and fields[b"auth"] == self.auth)
        require(fields[b"host"] == self.host and b"transfer-encoding" not in fields)
        size = int(fields.get(b"content-length", b"0"))
        require(0 <= size <= 4096)
        if len(body) < size:
            return
        key = BACK
        if wifi:
            require(request in (ENDPOINT, KEY))
        else:
            if self.walk and request == VOLUME and self.volume_at is not None:
                # A slow Wi-Fi return may cross the next four-second meter refresh.
                require(time.monotonic() - self.volume_at >= 3.95)
                reads = (VOLUME, SPEAKERS) if WALK[self.sessions][0] is None else (VOLUME,)
                self.order = self.order[:self.count] + reads + self.order[self.count:]
            require(not self.complete)
            expected = self.order[self.count]
            if expected is VOLUME_UP:
                key, expected = VOLUME_UP, KEY
            require(request == expected)
        require(len(body) == size and (json.loads(body) == key if request == KEY else not body))
        reply = {"STATUS": {"RESULT": "SUCCESS"}, "URI": first.split()[1].decode()}
        if request == ENDPOINT:
            reply["ITEM"] = self.item
            reply["PADDING"] = "x" * 1024  # Force multiple SDUs for one HTTP body.
        elif request == POWER:
            reply["ITEMS"] = [{"CNAME": "power_mode", "VALUE": 1}]
        elif request == VOLUME:
            self.volume_at = time.monotonic()
            self.volume_reads += 1
            target = WALK[self.sessions][0]
            if target is None:
                reply["STATUS"]["RESULT"] = "URI_NOT_FOUND"
            else:
                reply["ITEM"] = {"VERSION": 1, "TARGET": target}
        elif request == SPEAKERS:
            self.speaker_reads += 1
            reply["ITEMS"] = [{"CNAME": "tv_speakers", "VALUE": "On"}]
        payload = json.dumps(reply).encode()
        header = f"HTTP/1.1 200 OK\r\nContent-Length: {len(payload)}\r\n".encode()
        if wifi:
            if request == ENDPOINT:
                self.wifi_reads += 1
                self.wifi_checked = True
            else:
                require(self.wifi_checked and self.wifi_keys < 5)
                self.wifi_keys += 1
                self.wifi_checked = False
            return header + b"Connection: keep-alive\r\n\r\n" + payload
        if request == KEY:
            self.keys += 1
        self.requests += 1
        self.count += 1
        if self.complete and not self.walk:
            # A valid TLS record, but a short HTTP body. The key has already been applied.
            payload = payload[:3]
            self.partial += 1
        return header + b"\r\n" + payload


class WifiClient:
    """One pooled TLS connection. Every step returns control to HCI without waiting for I/O."""

    def __init__(self, sock, context):
        sock.setblocking(False)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.tls = context.wrap_socket(sock, server_side=True, do_handshake_on_connect=False)
        self.buffer = bytearray()
        self.output = b""
        self.write = False
        self.requests = 0

    def step(self, peer):
        try:
            if self.output:
                sent = self.tls.send(self.output)
                require(sent > 0)
                self.output = self.output[sent:]
            else:
                part = self.tls.recv(8192)
                if not part:
                    return False
                self.buffer.extend(part)
                require(len(self.buffer) < 8192)
                reply = peer.tv.request(self.buffer, wifi=True)
                if reply:
                    if self.requests and self.buffer.startswith(KEY + b" "):
                        peer.pooled_keys += 1
                    self.requests += 1
                    self.output = reply
                    self.buffer.clear()
            self.write = bool(self.output)
        except ssl.SSLWantReadError:
            self.write = False
        except ssl.SSLWantWriteError:
            self.write = True
        except (ConnectionError, ssl.SSLEOFError):
            return False
        return True


class Peripheral:
    """HCI runs over loopback TCP. Remote L2CAP credits and controller ACL slots are independent."""

    def __init__(self, link, tv, drop_first):
        self.link = link
        self.tv = tv
        self.drop_first = drop_first
        self.first_control = self.first_data = 0
        self.deadline = time.monotonic() + (170 if tv.walk else 90)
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
        self.local_closes = self.link_closes = self.wifi_probes = 0
        self.clients = {}
        self.pooled_keys = 0
        self.teardown = None
        self.closed_at = None
        self.disconnecting = None
        self.opcode = self.signal_code = 0
        self.stage = "controller"

    def counts(self):
        closes = (f" localCloses={self.local_closes} linkCloses={self.link_closes} "
                  f"wifiKeys={self.tv.wifi_keys} wifiReads={self.tv.wifi_reads} "
                  f"wifiProbes={self.wifi_probes}") if self.tv.walk else ""
        if self.teardown is not None:
            closes += f" volumeReads={self.tv.volume_reads} speakerReads={self.tv.speaker_reads}"
            closes += (f" pooledKeys={self.pooled_keys} screenLeMs={self.teardown[6]} "
                       f"exitLeMs={self.teardown[7]}")
            if self.closed_at is not None:
                closes += f" waitingMs={round((time.monotonic() - self.closed_at) * 1000)}"
        if self.drop_first:
            closes = (f" emptyLinks={self.links - len(self.channel_links)} firstData={self.first_data} "
                      f"firstControl={self.first_control}")
        return (f"sessions={self.tv.sessions} requests={self.tv.requests} keys={self.tv.keys} "
                f"partial={self.tv.partial} links={self.links} attLinks={len(self.att_links)} "
                f"shared={len(self.att_links & self.channel_links)} updates={self.updates}{closes}")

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

    def walk_ready(self, server):
        reads, writes = [self.link, server], []
        for tls, client in self.clients.items():
            (writes if client.write else reads).append(tls)
        limit = self.deadline
        if self.closed_at is not None and self.tv.sessions == 7:
            limit = min(limit, self.closed_at + 10)
        if time.monotonic() >= limit:
            if self.closed_at is not None:
                self.teardown[self.tv.sessions] = "retained"
                self.stage = "LE retained after " + ("screen off" if self.tv.sessions == 6 else "exit")
            raise TimeoutError()
        readable, writable, _ = select.select(reads, writes, [], max(0, limit - time.monotonic()))
        previous, self.stage = self.stage, "Wi-Fi HTTP"
        if server in readable:
            try:
                sock, _ = server.accept()
            except BlockingIOError:
                pass  # A reachability probe can disappear after select.
            else:
                with sock:
                    require(len(self.clients) < 32)
                    client = WifiClient(sock, self.tv.context)
                    self.clients[client.tls] = client
        for tls in readable + writable:
            client = self.clients.get(tls)
            if client and not client.step(self):
                require(not client.buffer and not client.output)
                if not client.requests:
                    self.wifi_probes += 1
                tls.close()
                del self.clients[tls]
        self.stage = previous
        return self.link in readable

    def serve(self, server):
        total = len(self.tv.plan)
        if server is not None:
            server.setblocking(False)
            self.teardown = {6: "pending", 7: "pending"}
        while self.tv.sessions < total or self.handle is not None:
            if server is not None and not self.walk_ready(server):
                continue
            event, data = self.packet()
            if event == 0x3e and data[0] in (1, 10):
                require(data[1] == 0 and self.handle is None and data[4] == 1)
                self.handle = unpack_from("<H", data, 2)[0]
                self.links += 1
                self.stage = "waiting for L2CAP"
                if self.drop_first and self.links == 1:
                    self.stage = "dropping first LE"
                    self.send_command(0x0406, pack("<HB", self.handle, 0x13))
            elif event == 0x3e and data[0] == 6 and self.opcode != 0x0406:
                # Accept the central's proposed interval, latency and supervision timeout.
                # Service ACL traffic while waiting for the command completion.
                require(len(data) == 11 and unpack_from("<H", data, 1)[0] == self.handle)
                self.send_command(0x2020, data[1:] + bytes(4))
            elif event == 0x0e and self.opcode == 0x2020:
                require(unpack_from("<H", data, 1)[0] == self.opcode and data[3] == 0)
                self.opcode = 0
            elif event == 0x0f and self.opcode == 0x0406:
                require(unpack_from("<H", data, 2)[0] == self.opcode and data[0] == 0)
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
                direct = self.peer is not None
                if direct:
                    if self.tv.walk:
                        require(data[3] == 0x13)  # Remote user terminated the connection.
                        self.link_closes += 1
                    self.finish_channel()
                if self.closed_at is not None:
                    elapsed = round((time.monotonic() - self.closed_at) * 1000)
                    self.teardown[self.tv.sessions] = "combined" if direct else elapsed
                    self.closed_at = None
                self.handle = None
                self.opcode = 0
                self.acl.clear()
                self.pending.clear()
                self.slots = self.capacity
                if self.tv.sessions < total:
                    self.listen()
                continue
            self.flush()
            if server is not None:
                continue  # Both final LE disconnects must come from Android.
            if self.tv.sessions == total and not self.opcode and not self.pending and self.slots == self.capacity:
                # Only after the last channel close and the controller has sent its ACK.
                # Release the address before another process starts on this same AVD.
                self.stage = "closing LE"
                self.send_command(0x0406, pack("<HB", self.handle, 0x13))
        if self.tv.walk:
            self.stage = "walk totals"
            require(self.tv.volume_reads >= 7 and self.tv.speaker_reads >= 1)
            require(self.tv.requests == 20 + self.tv.volume_reads + self.tv.speaker_reads)
            require(self.tv.keys == 13 and self.tv.partial == 0)
            require(self.local_closes + self.link_closes == 7 and self.tv.wifi_keys == self.pooled_keys == 5)
            if self.teardown is not None:
                for session, name in ((6, "screen off"), (7, "exit")):
                    if self.teardown[session] in ("pending", "retained"):
                        self.stage = "LE retained after " + name
                        raise ValueError()
        else:
            require(self.tv.requests == 8 and self.tv.keys == self.tv.partial == 2)
            if self.drop_first:
                self.stage = "first link totals"
                require(self.links == 2 and self.channel_links == {2} and self.first_data == 0)

    def finish_channel(self):
        require((self.tv.walk or self.disconnecting is not None) and self.tv.complete)
        require(not self.tv.buffer and not self.data and not self.sdu)
        self.peer = self.disconnecting = None
        self.credits = 0
        self.tv.sessions += 1
        self.stage = "waiting for L2CAP"
        if self.teardown is not None and self.tv.sessions in self.teardown:
            self.closed_at = time.monotonic()
            self.stage = "waiting for LE disconnect after " + ("screen off" if self.tv.sessions == 6 else "exit")

    def flush(self):
        while self.slots:
            if self.pending:
                cid, pdu = self.pending.popleft()
            elif self.data and self.credits:
                cid, chunk = self.peer, self.data.popleft()
                pdu = pack("<H", len(chunk)) + chunk
                self.credits -= 1
            elif self.peer is not None and self.tv.complete and not self.data and self.disconnecting is None:
                if self.tv.walk:
                    self.stage = "waiting for Android close"
                    return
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
        if self.drop_first and self.links == 1:
            # GATT and signalling can race our disconnect. Never accept a channel here.
            if cid >= 0x40:
                self.first_data += 1
            else:
                self.first_control += 1
            return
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
            if self.closed_at is not None:
                # Android reused the previous link. Keep the exit measurement independent.
                self.teardown[self.tv.sessions] = "retained"
                self.closed_at = None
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
        elif code == 6:
            require(unpack("<HH", body) == (CID, self.peer))
            if self.tv.walk:
                self.finish_channel()
                self.local_closes += 1
            else:
                require(self.disconnecting is not None)  # Crossed disconnect.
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
        require(sys.argv[1:] in ([], ["--walk"], ["--drop-first"]))
        require({name for _, name in socket.if_nameindex()} == {"lo"})
        scratch = Path(os.environ["TMPDIR"]).resolve()
        require(Path("/var/tmp") in scratch.parents)
        fixture = runpy.run_path(str(Path(__file__).with_name("bluetooth_test.py")))
        ready = scratch / "bluetooth-ready"
        with tempfile.TemporaryDirectory(dir=scratch) as directory:
            folder = Path(directory)
            context, pin = fixture["certificate"](folder)
            tv = Television(context, fixture["ITEM"], fixture["TOKEN"], sys.argv[1:] == ["--walk"])
            wifi = socket.create_server(("127.0.0.1", WIFI_PORT)) if tv.walk else nullcontext()
            with wifi as server, socket.socket(socket.AF_INET, socket.SOCK_STREAM) as link:
                link.settimeout(4)
                link.connect(("127.0.0.1", PORT))
                link.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                device = Peripheral(link, tv, sys.argv[1:] == ["--drop-first"])
                device.advertise()
                (folder / "pin").write_text(pin)
                os.link(folder / "pin", ready)
                try:
                    device.serve(server)
                finally:
                    for tls in device.clients:
                        tls.close()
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
