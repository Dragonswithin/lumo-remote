"""Offline Linux phone checks. Both peers run in memory. No sockets or paired devices."""
import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import ssl
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("phone", Path(__file__).with_name("bluetooth.py"))
phone = importlib.util.module_from_spec(spec)
spec.loader.exec_module(phone)
ITEM = {"ENABLED": True, "ADDRESS": "C1:02:03:04:05:06", "ADDRESS_TYPE": "random", "PSM": 128, "VERSION": 1}
TOKEN = "synthetic!only"


class Peer:
    """Pair of BIOs in place of the network. Split even the handshake at arbitrary boundaries."""

    def __init__(self, context, item=ITEM):
        self.item = item
        self.input, self.output = ssl.MemoryBIO(), ssl.MemoryBIO()
        self.tls = context.wrap_bio(self.input, self.output, server_side=True)
        self.ready = False
        self.sent = []
        self.requests = []

    def __enter__(self):
        return self

    def __exit__(self, *args):
        pass

    def settimeout(self, timeout):
        if timeout <= 0:
            raise AssertionError()

    def connect(self, address):
        if address != ("192.168.66.1", 7345):
            raise AssertionError()

    def recv(self, count):
        return self.output.read(min(count, 31))

    def sendall(self, data):
        self.send(data)

    def send(self, data):
        self.sent.append(len(data))
        self.input.write(data)
        try:
            if not self.ready:
                self.tls.do_handshake()
                self.ready = True
            while True:
                request = self.tls.read(4096)
                if not request:
                    break
                self.requests.append(request)
                uri = request.split(b" ")[1].decode()
                reply = {"URI": uri, "STATUS": {"RESULT": "SUCCESS"}}
                if uri == phone.BLUETOOTH:
                    reply["ITEM"] = self.item
                if uri == phone.POWER:
                    reply["ITEMS"] = [{"CNAME": "power_mode", "VALUE": 1}]
                body = json.dumps(reply).encode()
                self.tls.write(f"HTTP/1.1 200 OK\r\nContent-Length: {len(body)}\r\n".encode())
                self.tls.write(b"\r\n" + body[:3])
                self.tls.write(body[3:])
        except ssl.SSLWantReadError:
            pass
        return len(data)


def certificate(folder):
    cert, key = folder / "cert.pem", folder / "key.pem"
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                    "-subj", "/CN=fixture", "-keyout", key, "-out", cert], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    return context, hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).hexdigest()


class Check(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        folder = tempfile.TemporaryDirectory(dir=os.environ.get("TMPDIR", "/var/tmp"))
        cls.addClassCleanup(folder.cleanup)
        cls.path = Path(folder.name) / "private.json"
        cls.context, cls.pin = certificate(cls.path.parent)
        cls.changed, _ = certificate(cls.path.parent)

    def setUp(self):
        self.device = {"host": "192.168.66.1", "port": 7345, "pin": self.pin, "auth": TOKEN}
        self.path.write_text(json.dumps(self.device))
        self.path.chmod(0o600)
        self.wifi, self.le = Peer(self.context), Peer(self.context)

    def invoke(self, action="status", mtu=37):
        output = io.StringIO()
        with (patch.object(phone.socket, "socket", side_effect=[self.wifi, self.le]) as sockets,
              patch.object(phone, "connect_le", return_value=mtu) as connect,
              contextlib.redirect_stdout(output), contextlib.redirect_stderr(output)):
            code = phone.main([str(self.path), action])
        for text in (TOKEN, self.pin, self.device["host"], ITEM["ADDRESS"], str(self.path)):
            self.assertNotIn(text, output.getvalue())
        if code == 0:
            self.assertEqual(sockets.call_count, 2)
            connect.assert_called_once_with(self.le, phone.endpoint({"ITEM": ITEM}))
            self.assertLessEqual(max(self.le.sent), mtu)
            self.assertGreater(len(self.le.sent), 5)
            for request in self.wifi.requests + self.le.requests:
                self.assertIn(b"\r\nHost: 192.168.66.1:7345\r\n", request)
                self.assertIn(f"\r\nAUTH: {TOKEN}\r\n".encode(), request)
        self.output = output.getvalue()
        return code

    def test_measure_uses_one_connection_and_only_reads(self):
        self.assertEqual(self.invoke("measure"), 0)
        self.assertRegex(self.output, r"^first=[0-9.]+ms median=[0-9.]+ms p95=[0-9.]+ms failures=0\n$")
        self.assertEqual(len(self.le.requests), 31)
        self.assertTrue(all(r.startswith(b"GET /state/device/power_mode ") for r in self.le.requests[1:]))
        self.assertTrue(all(b"Connection: keep-alive" in r for r in self.le.requests[:-1]))
        self.assertIn(b"Connection: close", self.le.requests[-1])

    def test_measure_never_reconnects_or_prints_device_errors(self):
        self.le = Peer(self.changed)
        self.assertEqual(self.invoke("measure"), 1)
        self.assertEqual(self.output, "first=unavailable median=unavailable p95=unavailable failures=31\n")
        self.assertFalse(self.le.requests)

    def test_measure_nearest_rank_and_missing_results(self):
        with contextlib.redirect_stdout(io.StringIO()) as report:
            phone.report(1500, list(range(30, 0, -1)))
            phone.report(111, [7, 10])
        self.assertEqual(report.getvalue(), "first=1500.0ms median=15.5ms p95=29.0ms failures=0\n"
                         "first=111.0ms median=8.5ms p95=10.0ms failures=28\n")

    def test_status(self):
        self.assertEqual(self.invoke(), 0)
        self.assertEqual(len(self.wifi.requests), 1)
        self.assertTrue(self.wifi.requests[0].startswith(b"GET /lumo/bluetooth "))
        first, second = self.le.requests
        self.assertTrue(first.startswith(b"GET /lumo/bluetooth "))
        self.assertTrue(second.startswith(b"GET /state/device/power_mode "))

    def test_one_key(self):
        self.assertEqual(self.invoke("back"), 0)
        self.assertEqual(len(self.le.requests), 2)
        self.assertTrue(self.le.requests[1].startswith(b"PUT /key_command/ "))
        self.assertEqual(json.loads(self.le.requests[1].split(b"\r\n\r\n")[1]),
                         {"KEYLIST": [{"CODESET": 4, "CODE": 0, "ACTION": "KEYPRESS"}]})

    def test_pin_before_auth_on_both_links(self):
        self.wifi = Peer(self.changed)
        self.assertEqual(self.invoke("up"), 1)
        self.assertFalse(self.wifi.requests or self.le.sent)
        self.wifi, self.le = Peer(self.context), Peer(self.changed)
        self.assertEqual(self.invoke("up"), 1)
        self.assertTrue(self.wifi.requests)
        self.assertFalse(self.le.requests)

    def test_refuse_wrong_endpoint_before_key(self):
        self.le = Peer(self.context, dict(ITEM, PSM=255))
        self.assertEqual(self.invoke("right"), 1)
        self.assertEqual(len(self.le.requests), 1)

    def test_address_and_mtu(self):
        address, psm = phone.endpoint({"ITEM": ITEM})
        self.assertEqual(phone.sockaddr(address, psm, 2), struct.pack("=H", phone.socket.AF_BLUETOOTH)
                         + bytes.fromhex("8000 0605040302c1 0000 02 00"))
        for mtu in (23, 512, 1024):
            with (patch.object(phone.ctypes, "CDLL") as native, unittest.mock.MagicMock() as link):
                native.return_value.bind.return_value = native.return_value.connect.return_value = 0
                link.getsockopt.return_value = struct.pack("=H", mtu)
                self.assertEqual(phone.connect_le(link, (address, psm)), min(mtu, 512))
                link.setsockopt.assert_called_once_with(274, 13, struct.pack("=H", 512))

    def test_invalid_advertisement(self):
        for change in ({"ENABLED": False}, {"ADDRESS_TYPE": "public"}, {"VERSION": True}, {"VERSION": 2},
                       {"PSM": 127}, {"PSM": 256}, {"PSM": 128.0}, {"ADDRESS": "41:02:03:04:05:06"},
                       {"ADDRESS": "C0:00:00:00:00:00"}, {"ADDRESS": "FF:FF:FF:FF:FF:FF"}):
            with self.assertRaises(ValueError):
                phone.endpoint({"ITEM": dict(ITEM, **change)})

    def test_private_file_and_allowlist(self):
        self.assertEqual(self.invoke("power"), 2)
        self.path.chmod(0o640)
        self.assertEqual(self.invoke(), 1)
        self.path.chmod(0o600)
        for change in ({"host": "127.0.0.1"}, {"host": "example.com"}, {"host": "192.0.2.1"},
                       {"auth": "bad\r\nAUTH: test"}, {"auth": ""}, {"pin": "abc"}, {"port": 9000},
                       {"port": True}, {"extra": "unknown"}):
            self.path.write_text(json.dumps(dict(self.device, **change)))
            self.assertEqual(self.invoke(), 1)
        self.assertFalse(self.wifi.sent or self.le.sent)

    def test_framing_and_refusal(self):
        for headers in (b"Content-Length: 8193", b"Content-Length: 1\r\nContent-Length: 1",
                        b"Transfer-Encoding: chunked", b"Content-Length: 0"):
            read = iter([b"HTTP/1.1 200 OK\r\n" + headers + b"\r\n\r\n", b""])
            with self.assertRaises(ValueError):
                phone.response(lambda: next(read), phone.KEY)
        body = b'{"URI":"/key_command/","STATUS":{"RESULT":"REQUIRES_PAIRING"}}'
        with self.assertRaises(ValueError):
            phone.response(lambda: f"HTTP/1.1 200 OK\r\nContent-Length: {len(body)}\r\n\r\n".encode() + body, phone.KEY)


if __name__ == "__main__":
    unittest.main()
