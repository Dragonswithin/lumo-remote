"""Forward the isolated AVD's 127.0.0.1:7345 to one guest Unix socket per client.

Run with Python 3.11+ and the guest's absolute socket path. Wait for "up" in
$TMPDIR/guest-relay.state. SIGUSR1 closes all connections and publishes "down".
SIGUSR2 restores the listener. SIGTERM stops the relay and removes its state.
Only the two fixed states are written. The paired TLS stream stays opaque.
"""
import asyncio
import os
from pathlib import Path
import signal
import socket
import sys


def isolated():
    return {name for _, name in socket.if_nameindex()} == {"lo"}


async def copy(source, destination):
    loop = asyncio.get_running_loop()
    while data := await loop.sock_recv(source, 65536):
        await loop.sock_sendall(destination, data)
    destination.shutdown(socket.SHUT_WR)


async def forward(client, path):
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as guest:
        guest.setblocking(False)
        try:
            async with asyncio.timeout(3):
                await asyncio.get_running_loop().sock_connect(guest, path)
            async with asyncio.TaskGroup() as pair:
                pair.create_task(copy(client, guest))
                pair.create_task(copy(guest, client))
        except* OSError:
            # Either end can go away. Close only this pair and never reconnect it.
            pass


async def accept(listener, path):
    loop = asyncio.get_running_loop()
    async with asyncio.TaskGroup() as clients:
        while True:
            client, _ = await loop.sock_accept(listener)
            task = clients.create_task(forward(client, path))
            # A cut can cancel the new task before its first instruction.
            task.add_done_callback(lambda _, connection=client: connection.close())


async def relay(path, state):
    commands = asyncio.Queue()
    loop = asyncio.get_running_loop()
    for sig, command in ((signal.SIGUSR1, "down"), (signal.SIGUSR2, "up"),
                         (signal.SIGTERM, "stop"), (signal.SIGINT, "stop"), (signal.SIGHUP, "stop")):
        loop.add_signal_handler(sig, commands.put_nowait, command)

    async def wait(current):
        state.write_text(current + "\n")
        while (command := await commands.get()) == current:
            pass
        return command

    state.touch(mode=0o600, exist_ok=False)
    try:
        while True:
            if not isolated():
                raise RuntimeError()
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
                listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                listener.bind(("127.0.0.1", 7345))
                listener.listen()
                listener.setblocking(False)
                async with asyncio.TaskGroup() as group:
                    serving = group.create_task(accept(listener, path))
                    command = await wait("up")
                    serving.cancel()
            # TaskGroup has joined every copy task and closed both ends before the acknowledgement.
            if command == "stop" or await wait("down") == "stop":
                break
    finally:
        state.unlink(missing_ok=True)


def main():
    if not isolated() or len(sys.argv) != 2:
        raise SystemExit("Guest relay needs an isolated network and one guest socket.")
    path = Path(sys.argv[1])
    scratch = Path(os.environ["TMPDIR"]).resolve(strict=True)
    info = scratch.stat()
    if Path("/var/tmp") not in scratch.parents or info.st_uid != os.geteuid() or info.st_mode & 0o077:
        raise SystemExit("Guest relay needs private scratch under /var/tmp.")
    if not path.is_absolute() or not path.is_socket():
        raise SystemExit("Guest relay needs an existing absolute Unix socket.")
    asyncio.run(relay(str(path), scratch / "guest-relay.state"))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        raise SystemExit("Guest relay stopped unexpectedly.") from None
