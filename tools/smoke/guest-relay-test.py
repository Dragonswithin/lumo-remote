"""Exercise guest-relay.py with synthetic traffic in a private network namespace with lo up."""
from contextlib import ExitStack
import os
from pathlib import Path
import signal
import socket
import subprocess
import sys
import tempfile
import time
import unittest


class GuestRelayTest(unittest.TestCase):
    def test_streams_outage_and_recovery(self):
        self.assertEqual({name for _, name in socket.if_nameindex()}, {"lo"})
        address = ("127.0.0.1", 7345)
        script = Path(__file__).with_name("guest-relay.py")
        with ExitStack() as stack:
            folder = stack.enter_context(tempfile.TemporaryDirectory(dir=os.environ["TMPDIR"]))
            path = Path(folder, "guest.sock")
            state = Path(folder, "guest-relay.state")
            guest = stack.enter_context(socket.socket(socket.AF_UNIX, socket.SOCK_STREAM))
            guest.settimeout(3)
            guest.bind(str(path))
            guest.listen()
            relay = stack.enter_context(subprocess.Popen(
                [sys.executable, "-I", "-B", script, path], env=dict(os.environ, TMPDIR=folder),
            ))

            def wait(value):
                deadline = time.monotonic() + 3
                while not state.exists() or state.read_text().strip() != value:
                    self.assertIsNone(relay.poll())
                    self.assertLess(time.monotonic(), deadline)
                    time.sleep(.01)

            def pair():
                client = stack.enter_context(socket.create_connection(address, timeout=3))
                server = stack.enter_context(guest.accept()[0])
                server.settimeout(3)
                return client, server

            try:
                wait("up")
                first = pair()
                second = pair()
                for number, (client, server) in enumerate((first, second)):
                    client.sendall(bytes([number]))
                    self.assertEqual(server.recv(1), bytes([number]))
                relay.send_signal(signal.SIGUSR1)
                wait("down")
                for connection in first + second:
                    self.assertEqual(connection.recv(1), b"")
                with self.assertRaises(ConnectionRefusedError):
                    stack.enter_context(socket.create_connection(address, timeout=3))
                relay.send_signal(signal.SIGUSR2)
                wait("up")
                client, server = pair()
                message = bytes(range(256)) * 300
                client.sendall(message)
                client.shutdown(socket.SHUT_WR)
                with server.makefile("rb") as stream:
                    self.assertEqual(stream.read(), message)
                server.sendall(message[::-1])
                server.shutdown(socket.SHUT_WR)
                with client.makefile("rb") as stream:
                    self.assertEqual(stream.read(), message[::-1])
            finally:
                relay.terminate()
                try:
                    relay.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    relay.kill()
                    raise
            self.assertEqual(relay.returncode, 0)
            self.assertFalse(state.exists())


if __name__ == "__main__":
    unittest.main()
