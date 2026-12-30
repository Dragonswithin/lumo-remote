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
import time
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("phone", Path(__file__).with_name("bluetooth.py"))
phone = importlib.util.module_from_spec(spec)
spec.loader.exec_module(phone)
ITEM = {"ENABLED": True, "ADDRESS": "C1:02:03:04:05:06", "ADDRESS_TYPE": "random", "PSM": 128, "VERSION": 1}
TOKEN = "synthetic!only"
UNKNOWN_RESULT = "PRIVATE_TV_FAILURE"


class Peer:
    """Pair of BIOs in place of the network. Split even the handshake at arbitrary boundaries."""

    def __init__(self, context, item=ITEM, *, drop=None, key_result="SUCCESS", key_http=200):
        self.item = item
        self.drop = drop
        self.key_result = key_result
        self.key_http = key_http
        self.input, self.output = ssl.MemoryBIO(), ssl.MemoryBIO()
        self.tls = context.wrap_bio(self.input, self.output, server_side=True)
        self.ready = False
        self.sent = []
        self.requests = []
        self.responses = []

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
        chunk = self.output.read(min(count, 31))
        if not chunk:
            raise TimeoutError()
        return chunk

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
                if len(self.requests) == self.drop:
                    # The TV may have acted on the request. Lose only its reply, not the stream.
                    self.responses.append(b"")
                    continue
                uri = request.split(b" ")[1].decode()
                result = self.key_result if uri == phone.KEY else "SUCCESS"
                status = self.key_http if uri == phone.KEY else 200
                reply = {"URI": uri, "STATUS": {"RESULT": result}}
                if uri == phone.BLUETOOTH:
                    reply["ITEM"] = self.item
                if uri == phone.POWER:
                    reply["ITEMS"] = [{"CNAME": "power_mode", "VALUE": 1}]
                body = json.dumps(reply).encode()
                reason = "OK" if status == 200 else "Forbidden"
                head = f"HTTP/1.1 {status} {reason}\r\nContent-Length: {len(body)}\r\n".encode()
                self.responses.append(head + b"\r\n" + body)
                self.tls.write(head)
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
        output, errors = io.StringIO(), io.StringIO()
        before = time.time_ns() // 1_000_000
        with (patch.object(phone.socket, "socket", side_effect=[self.wifi, self.le]) as sockets,
              patch.object(phone, "connect_le", return_value=mtu) as connect,
              contextlib.redirect_stdout(output), contextlib.redirect_stderr(errors)):
            code = phone.main([str(self.path), *action.split()])
        after = time.time_ns() // 1_000_000
        for text in (TOKEN, self.pin, self.device["host"], ITEM["ADDRESS"], str(self.path),
                     UNKNOWN_RESULT, phone.BLUETOOTH, phone.POWER, phone.KEY):
            self.assertNotIn(text, output.getvalue() + errors.getvalue())
        if code == 2:
            sockets.assert_not_called()
            self.assertFalse(output.getvalue())
            self.assertIn("Usage:", errors.getvalue())
            return code
        self.report = json.loads(output.getvalue())
        self.assertIs(self.report["ok"], code == 0)
        self.assertIs(self.report["stage"] is None, code == 0)
        self.records = self.report["requests"]
        self.assertLessEqual(sockets.call_count, 2)
        if self.le.sent:
            self.assertEqual(sockets.call_count, 2)
            connect.assert_called_once_with(self.le, phone.endpoint({"ITEM": ITEM}))
            self.assertLessEqual(max(self.le.sent), mtu)
            self.assertGreater(len(self.le.sent), 5)
        if code == 0:
            self.assertEqual(self.report["failures"], 0)
        elif code == 1:
            self.assertGreaterEqual(self.report["failures"], 1)

        # Compare the independent TLS peer's HTTP messages against every reported operation.
        methods = {b"GET /lumo/bluetooth": "identity", b"GET /state/device/power_mode": "status",
                   b"PUT /key_command/": "key"}
        self.assertEqual(len(self.records), len(self.wifi.requests) + len(self.le.requests))
        rows = iter(self.records)
        for link, peer in (("wifi", self.wifi), ("le", self.le)):
            for request, reply in zip(peer.requests, peer.responses, strict=True):
                row = next(rows)
                self.assertIn(b"\r\nHost: 192.168.66.1:7345\r\n", request)
                self.assertIn(f"\r\nAUTH: {TOKEN}\r\n".encode(), request)
                if link == "le":
                    self.assertIn(b"\r\nConnection: keep-alive\r\n", request)
                self.assertEqual(set(row), {"link", "request", "sentMs", "answeredMs", "http", "result",
                                            "sentBytes", "receivedBytes", "elapsedMs", "recovery"})
                self.assertEqual(row["link"], link)
                self.assertEqual(row["request"], methods[request.split(b" HTTP/")[0]])
                self.assertEqual(row["sentBytes"], len(request))
                self.assertEqual(row["receivedBytes"], len(reply))
                self.assertIs(type(row["recovery"]), bool)
                self.assertLessEqual(before, row["sentMs"])
                self.assertLessEqual(row["sentMs"], after + 1)
                if reply:
                    self.assertLessEqual(row["sentMs"], row["answeredMs"])
                    self.assertLessEqual(row["answeredMs"], after + 1)
                    self.assertGreaterEqual(row["elapsedMs"], 0)
                    self.assertEqual(row["http"], int(reply.split(b" ")[1]))
                    result = json.loads(reply.split(b"\r\n\r\n")[1])["STATUS"]["RESULT"]
                    self.assertEqual(row["result"], None if result == UNKNOWN_RESULT else result)
                else:
                    for field in ("answeredMs", "http", "result", "elapsedMs"):
                        self.assertIsNone(row[field])
        return code

    def assert_sequence(self, *operations, recovery=False):
        self.assertEqual([r["request"] for r in self.records], ["identity", "identity", *operations])
        self.assertEqual(len(self.wifi.requests), 1)
        self.assertEqual([r["recovery"] for r in self.records], [False] * (len(self.records) - 1) + [recovery])
        warm = [r["elapsedMs"] for r in self.records[2:] if not r["recovery"] and r["answeredMs"] is not None]
        for name, value in phone.summary(self.report["firstMs"], warm).items():
            self.assertEqual(self.report[name], value)

    def test_measure_uses_one_connection_and_only_reads(self):
        self.assertEqual(self.invoke("measure"), 0)
        self.assert_sequence(*(["status"] * 30))
        self.assertGreaterEqual(self.report["firstMs"], 0)
        self.assertGreaterEqual(self.report["medianMs"], 0)
        self.assertLessEqual(self.report["medianMs"], self.report["p95Ms"])
        self.assertLessEqual(self.report["p95Ms"], self.report["longestMs"])

    def test_measure_then_back_on_same_connection(self):
        self.assertEqual(self.invoke("measure back"), 0)
        self.assert_sequence(*(["status"] * 30), "key")
        self.assert_back()

    def test_measure_never_reconnects_or_prints_device_errors(self):
        self.le = Peer(self.changed)
        self.assertEqual(self.invoke("measure"), 1)
        self.assertEqual(self.report["failures"], 31)
        for field in ("firstMs", "medianMs", "p95Ms", "longestMs"):
            self.assertIsNone(self.report[field])
        self.assertFalse(self.le.requests)

    def test_measure_nearest_rank_and_missing_results(self):
        self.assertEqual(phone.summary(1500, list(range(30, 0, -1))),
                         {"firstMs": 1500, "medianMs": 15.5, "p95Ms": 29, "longestMs": 30})
        self.assertEqual(phone.summary(111, [7, 10]),
                         {"firstMs": 111, "medianMs": 8.5, "p95Ms": 10, "longestMs": 10})
        self.assertEqual(phone.summary(None, []),
                         {"firstMs": None, "medianMs": None, "p95Ms": None, "longestMs": None})

    def test_status(self):
        self.assertEqual(self.invoke(), 0)
        self.assert_sequence("status")
        self.assertEqual(self.report["power"], 1)

    def test_one_key(self):
        self.assertEqual(self.invoke("back"), 0)
        self.assert_sequence("status", "key")
        self.assert_back()

    def assert_back(self):
        keys = [r for r in self.le.requests if r.startswith(b"PUT /key_command/ ")]
        self.assertEqual(len(keys), 1)
        self.assertEqual(json.loads(keys[0].split(b"\r\n\r\n")[1]),
                         {"KEYLIST": [{"CODESET": 4, "CODE": 0, "ACTION": "KEYPRESS"}]})

    def test_missing_key_reply_checks_status_once_without_replaying_key(self):
        self.le = Peer(self.context, drop=32)
        self.assertEqual(self.invoke("measure back"), 1)
        self.assert_sequence(*(["status"] * 30), "key", "status", recovery=True)
        self.assert_back()
        self.assertEqual(self.report["failures"], 1)
        self.assertEqual(self.records[-1]["result"], "SUCCESS")

    def test_missing_pre_key_status_never_sends_key(self):
        self.le = Peer(self.context, drop=2)
        self.assertEqual(self.invoke("back"), 1)
        self.assert_sequence("status", "status", recovery=True)

    def test_missing_status_does_not_pass_on_recovery(self):
        self.le = Peer(self.context, drop=2)
        self.assertEqual(self.invoke("status"), 1)
        self.assert_sequence("status", "status", recovery=True)
        self.assertIsNone(self.report["power"])

    def test_missing_measurement_stops_run_after_one_recovery(self):
        self.le = Peer(self.context, drop=5)
        self.assertEqual(self.invoke("measure back"), 1)
        self.assert_sequence(*(["status"] * 5), recovery=True)

    def test_received_refusal_is_not_a_lost_reply(self):
        for result, http in (("BLOCKED", 200), (UNKNOWN_RESULT, 200), ("BLOCKED", 403)):
            with self.subTest(result=result, http=http):
                self.wifi = Peer(self.context)
                self.le = Peer(self.context, key_result=result, key_http=http)
                self.assertEqual(self.invoke("back"), 1)
                self.assert_sequence("status", "key")
                self.assert_back()
                self.assertEqual(self.records[-1]["http"], http)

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
        self.assert_sequence()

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
        for action in ("power", "measure power", "status back", "measure back up"):
            self.assertEqual(self.invoke(action), 2)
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
