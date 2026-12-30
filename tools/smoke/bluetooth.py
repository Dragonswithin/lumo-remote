"""One Linux phone check. Only the TV session runs this against a paired TV.

The Wi-Fi and LE connections each have to prove the original certificate pin
before the phone sends AUTH. A missing LE answer gets one diagnostic read on
that stream. No discovery, pairing, replayed keys or saved results.
"""
import ctypes
import errno
import hashlib
import hmac
import ipaddress
import json
import os
import re
import select
import socket
import ssl
import stat
import statistics
import struct
import sys
import time


BLUETOOTH = "/lumo/bluetooth"
POWER = "/state/device/power_mode"
KEY = "/key_command/"
KEYS = {"up": (3, 8), "down": (3, 0), "left": (3, 1), "right": (3, 7), "back": (4, 0)}
LAN = tuple(map(ipaddress.IPv4Network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))
SDU = 512
RESULTS = ("SUCCESS", "FAILURE", "BLOCKED", "BUSY", "INVALID_PARAMETER", "VALUE_OUT_OF_RANGE",
           "TYPE_ERROR", "HASHVAL_ERROR", "URI_NOT_FOUND", "READ_ONLY_ERROR", "REQUIRES_PAIRING",
           "NOT_SUPPORTED", "AUTH_TOKEN_INVALID", "UNAUTHORIZED")
ERRORS = (OSError, ValueError, TypeError, KeyError, RecursionError, AttributeError, struct.error)


def require(condition):
    if not condition:
        raise ValueError()


def unique(fields):
    result = dict(fields)
    require(len(result) == len(fields))
    return result


def pairing(path):
    flags = os.O_RDONLY | os.O_CLOEXEC | os.O_NOFOLLOW | os.O_NONBLOCK
    with os.fdopen(os.open(path, flags), "rb") as source:
        info = os.fstat(source.fileno())
        require(stat.S_ISREG(info.st_mode) and stat.S_IMODE(info.st_mode) == 0o600)
        require(info.st_uid == os.geteuid() and info.st_nlink == 1)
        raw = source.read(2049)
        require(0 < len(raw) <= 2048)
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique)
    require(isinstance(data, dict) and data.keys() == {"host", "port", "pin", "auth"})
    require(isinstance(data["host"], str))
    address = ipaddress.IPv4Address(data["host"])
    require(str(address) == data["host"] and any(address in network for network in LAN))
    port = data["port"]
    require(type(port) is int and 1 <= port <= 65535 and port != 9000)
    require(re.fullmatch(r"[0-9a-fA-F]{64}", data["pin"]))
    require(re.fullmatch(r"[!-~]{1,256}", data["auth"]))
    return data


def endpoint(reply):
    item = reply["ITEM"]
    require(item["ENABLED"] is True and item["ADDRESS_TYPE"] == "random")
    require(type(item["VERSION"]) is int and item["VERSION"] == 1)
    psm = item["PSM"]
    require(type(psm) is int and 128 <= psm <= 255)
    address = item["ADDRESS"]
    require(re.fullmatch(r"[0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5}", address))
    mac = bytes.fromhex(address.replace(":", ""))
    # Static random addresses start with 11 and have both ones and zeros in the other 46 bits.
    require(0xc00000000000 < int.from_bytes(mac, "big") < 0xffffffffffff)
    return mac, psm


def sockaddr(mac, psm, kind):
    # Linux sockaddr_l2. Only the family is in native order. The PSM and bdaddr are Bluetooth order.
    return struct.pack("=H", socket.AF_BLUETOOTH) + struct.pack("<H6sHBx", psm, mac[::-1], 0, kind)


def connect_le(link, target):
    # Python's two-field L2CAP address cannot select LE random or an even LE PSM.
    # Use libc only for the two calls requiring the full BlueZ sockaddr_l2.
    libc = ctypes.CDLL(None, use_errno=True)
    sol_bluetooth, sndmtu, rcvmtu = 274, 12, 13
    le_public, le_random = 1, 2
    local = sockaddr(bytes(6), 0, le_public)
    remote = sockaddr(*target, le_random)
    link.setblocking(False)
    require(libc.bind(link.fileno(), local, len(local)) == 0)
    link.setsockopt(sol_bluetooth, rcvmtu, struct.pack("=H", SDU))
    if libc.connect(link.fileno(), remote, len(remote)) != 0:
        require(ctypes.get_errno() == errno.EINPROGRESS)
        require(select.select([], [link], [], 12)[1])
        require(link.getsockopt(socket.SOL_SOCKET, socket.SO_ERROR) == 0)
    mtu, = struct.unpack("=H", link.getsockopt(sol_bluetooth, sndmtu, 2))
    require(mtu >= 23)
    return min(mtu, SDU)


class Channel:
    """TLS byte stream over TCP or whole LE datagrams. Bound each complete exchange."""

    def __init__(self, link, device, mtu=None):
        self.link, self.mtu = link, mtu
        self.deadline = time.monotonic() + 20
        self.incoming, self.outgoing = ssl.MemoryBIO(), ssl.MemoryBIO()
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        # The pinned leaf is the trust anchor for this self-signed TV. Never learn a new pin.
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE
        context.options |= ssl.OP_NO_RENEGOTIATION
        self.tls = context.wrap_bio(self.incoming, self.outgoing)
        self.perform(self.tls.do_handshake)
        leaf = self.tls.getpeercert(binary_form=True)
        require(leaf and hmac.compare_digest(hashlib.sha256(leaf).hexdigest(), device["pin"].lower()))
        self.host = f'{device["host"]}:{device["port"]}'
        self.auth = device["auth"]

    def timeout(self):
        remaining = self.deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError()
        self.link.settimeout(remaining)

    def flush(self):
        while self.outgoing.pending:
            self.timeout()
            data = self.outgoing.read(self.mtu or 16384)
            if self.mtu:
                require(self.link.send(data) == len(data))
            else:
                self.link.sendall(data)

    def perform(self, operation, *args):
        while True:
            try:
                result = operation(*args)
            except ssl.SSLWantReadError:
                self.flush()
                self.timeout()
                # An extra byte detects oversize SDUs, including a truncated datagram.
                data = self.link.recv(SDU + 1 if self.mtu else 16384)
                require(data and (not self.mtu or len(data) <= SDU))
                self.incoming.write(data)
            else:
                self.flush()
                return result

    def request(self, trace, path, key=None, *, recovery=False):
        body = b""
        if key is not None:
            group, code = KEYS[key]
            body = json.dumps({"KEYLIST": [{"CODESET": group, "CODE": code, "ACTION": "KEYPRESS"}]}).encode()
        method = "PUT" if body else "GET"
        connection = "keep-alive" if self.mtu else "close"
        request = (f"{method} {path} HTTP/1.1\r\nHost: {self.host}\r\nAUTH: {self.auth}\r\n"
                   f"Connection: {connection}\r\nContent-Type: application/json\r\n"
                   f"Content-Length: {len(body)}\r\n\r\n").encode("ascii") + body
        # UTC for correlation with the receiver, monotonic time for all durations.
        record = {
            "link": "le" if self.mtu else "wifi",
            "request": {BLUETOOTH: "identity", POWER: "status", KEY: "key"}[path],
            "sentMs": time.time_ns() / 1_000_000, "answeredMs": None, "elapsedMs": None,
            "http": None, "result": None, "sentBytes": 0, "receivedBytes": 0, "recovery": recovery,
        }
        trace.append(record)
        start = time.monotonic_ns()
        self.deadline = time.monotonic() + 6
        record["sentBytes"] = self.perform(self.tls.write, request)
        require(record["sentBytes"] == len(request))

        def read():
            chunk = self.perform(self.tls.read, 4096)
            record["receivedBytes"] += len(chunk)
            return chunk

        try:
            return response(read, path, record)
        finally:
            if record["answeredMs"] is not None:
                record["elapsedMs"] = round((time.monotonic_ns() - start) / 1_000_000, 3)


def response(read, path, record=None):
    # Lumo Phone always emits one HTTP/1.1 response with an explicit byte count.
    data = bytearray()
    while b"\r\n\r\n" not in data:
        chunk = read()
        require(chunk and len(data) < 4096)
        data.extend(chunk)
    head, body = data.split(b"\r\n\r\n", 1)
    lines = bytes(head).split(b"\r\n")
    status_line = re.fullmatch(rb"HTTP/1\.1 ([1-5][0-9]{2}) [ -~]*", lines[0])
    require(len(head) <= 4096 and status_line)
    http = int(status_line[1])
    if record is not None:
        record["http"] = http
    headers = {}
    for line in lines[1:]:
        name, value = line.split(b":", 1)
        name = name.lower()
        require(re.fullmatch(rb"[a-z0-9-]+", name) and name not in headers)
        headers[name] = value.strip()
    require(b"transfer-encoding" not in headers and headers[b"content-length"].isdigit())
    length = int(headers[b"content-length"])
    require(0 < length <= 8192)
    while len(body) < length:
        chunk = read()
        require(chunk)
        body.extend(chunk)
    require(len(body) == length)
    if record is not None:
        record["answeredMs"] = time.time_ns() / 1_000_000
    result = json.loads(body.decode("utf-8"), object_pairs_hook=unique)
    word = result["STATUS"]["RESULT"]
    if record is not None and word in RESULTS:
        record["result"] = word
    require(http == 200 and word == "SUCCESS" and result["URI"] == path)
    return result


def status(le, trace, *, recovery=False):
    item, = le.request(trace, POWER, recovery=recovery)["ITEMS"]
    power = item["VALUE"]
    require(item["CNAME"] == "power_mode" and type(power) is int and power in (0, 1))
    return power


def summary(first, warm):
    return {
        "firstMs": first,
        "p95Ms": sorted(warm)[(95 * len(warm) - 1) // 100] if warm else None,
        "longestMs": max(warm, default=None),
        "medianMs": round(statistics.median(warm), 3) if warm else None,
    }


def main(args):
    if not (len(args) == 2 and args[1] in ("status", "measure", *KEYS)
            or len(args) == 3 and args[1] == "measure" and args[2] in KEYS):
        print("Usage: bluetooth.py PAIRING_FILE status|measure [KEY]|KEY", file=sys.stderr)
        return 2
    path, action = args[:2]
    key = args[-1] if args[-1] in KEYS else None
    count = 30 if action == "measure" else 1
    first, power, trace = None, None, []
    remaining = 1 + count + int(key is not None)
    stage = "private pairing file"
    try:
        device = pairing(path)
        stage = "Wi-Fi connection"
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as link:
            link.settimeout(8)
            link.connect((device["host"], device["port"]))
            stage = "Wi-Fi TLS and pin"
            wifi = Channel(link, device)
            stage = "Wi-Fi Bluetooth announcement"
            target = endpoint(wifi.request(trace, BLUETOOTH))
        stage = "LE channel"
        with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP) as link:
            start = time.monotonic()
            mtu = connect_le(link, target)
            stage = "LE TLS and pin"
            le = Channel(link, device, mtu)
            stage = "LE Bluetooth identity"
            try:
                require(endpoint(le.request(trace, BLUETOOTH)) == target)
                first = round((time.monotonic() - start) * 1000, 3)
                remaining -= 1
                stage = "LE power status"
                for _ in range(count):
                    power = status(le, trace)
                    remaining -= 1
                if key:
                    stage = "LE key confirmation"
                    le.request(trace, KEY, key)
                    remaining -= 1
            except ERRORS:
                # A complete refusal is an answer. On silence test the same stream once.
                # A late key reply cannot count as that read because its URI differs.
                if trace[-1]["link"] == "le" and trace[-1]["answeredMs"] is None:
                    status(le, trace, recovery=True)
                raise
        stage = None
    except ERRORS:
        # Never include exception text, response details, paths or device identifiers.
        pass
    warm = [r["elapsedMs"] for r in trace if r["link"] == "le" and r["request"] != "identity"
            and not r["recovery"] and r["elapsedMs"] is not None]
    print(json.dumps({"requests": trace, "ok": stage is None, "stage": stage,
                      "power": power if action == "status" else None,
                      "failures": remaining, **summary(first, warm)}, separators=(",", ":")))
    return int(stage is not None)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
