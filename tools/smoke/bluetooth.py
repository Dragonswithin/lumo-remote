"""One Linux phone check. Only the TV session runs this against a paired TV.

The Wi-Fi and LE connections each have to prove the original certificate pin
before the phone sends AUTH. No discovery, pairing, retries or saved results.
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
    """TLS byte stream over TCP or whole LE datagrams. One deadline covers all reads and writes."""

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

    def request(self, path, key=None, keep=False):
        body = b""
        if key is not None:
            group, code = KEYS[key]
            body = json.dumps({"KEYLIST": [{"CODESET": group, "CODE": code, "ACTION": "KEYPRESS"}]}).encode()
        method = "PUT" if body else "GET"
        connection = "keep-alive" if keep else "close"
        request = (f"{method} {path} HTTP/1.1\r\nHost: {self.host}\r\nAUTH: {self.auth}\r\n"
                   f"Connection: {connection}\r\nContent-Type: application/json\r\n"
                   f"Content-Length: {len(body)}\r\n\r\n").encode("ascii") + body
        require(self.perform(self.tls.write, request) == len(request))
        return response(lambda: self.perform(self.tls.read, 4096), path)


def response(read, path):
    # Lumo Phone always emits one HTTP/1.1 response with an explicit byte count.
    data = bytearray()
    while b"\r\n\r\n" not in data:
        chunk = read()
        require(chunk and len(data) < 4096)
        data.extend(chunk)
    head, body = data.split(b"\r\n\r\n", 1)
    lines = bytes(head).split(b"\r\n")
    require(len(head) <= 4096 and lines[0] == b"HTTP/1.1 200 OK")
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
    result = json.loads(body.decode("utf-8"), object_pairs_hook=unique)
    require(result["STATUS"]["RESULT"] == "SUCCESS" and result["URI"] == path)
    return result


def status(le, keep=False):
    item, = le.request(POWER, keep=keep)["ITEMS"]
    power = item["VALUE"]
    require(item["CNAME"] == "power_mode" and type(power) is int and power in (0, 1))
    return power


def report(first, warm):
    def ms(value):
        return f"{value:.1f}ms" if value is not None else "unavailable"

    median = statistics.median(warm) if warm else None
    p95 = sorted(warm)[(95 * len(warm) - 1) // 100] if warm else None
    failures = 30 - len(warm) + int(first is None)
    print(f"first={ms(first)} median={ms(median)} p95={ms(p95)} failures={failures}")


def main(args):
    if len(args) != 2 or args[1] not in ("status", "measure", *KEYS):
        print("Usage: bluetooth.py PAIRING_FILE status|measure|up|down|left|right|back", file=sys.stderr)
        return 2
    path, action = args
    first, warm = None, []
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
            target = endpoint(wifi.request(BLUETOOTH))
        stage = "LE channel"
        with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP) as link:
            start = time.monotonic()
            mtu = connect_le(link, target)
            stage = "LE TLS and pin"
            le = Channel(link, device, mtu)
            stage = "LE Bluetooth identity"
            require(endpoint(le.request(BLUETOOTH, keep=True)) == target)
            if action == "measure":
                first = (time.monotonic() - start) * 1000
                for index in range(30):
                    start = time.monotonic()
                    status(le, keep=index < 29)
                    warm.append((time.monotonic() - start) * 1000)
                report(first, warm)
            elif action == "status":
                stage = "LE power status"
                power = status(le)
                print("LE status OK, TV on." if power else "LE status OK, TV off.")
            else:
                stage = "LE key confirmation"
                le.request(KEY, action)
                print("LE key accepted.")
        return 0
    except (OSError, ValueError, TypeError, KeyError, RecursionError, AttributeError, struct.error):
        # Even exception text could contain credentials, device identifiers or a path.
        if action == "measure":
            report(first, warm)
        else:
            print(f"Check failed during {stage}.", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
