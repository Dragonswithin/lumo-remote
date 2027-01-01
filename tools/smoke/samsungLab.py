"""Host Lumo TV Emulator's Samsung receiver on loopback for one Android smoke test.

The virtual TV and the encrypted phone protocol belong to the emulator checkout.
Only test choices and a redacted description of its screen travel over stdio.
Closing stdin discards the private receiver, certificate and approvals.
"""

from contextlib import ExitStack
import json
from pathlib import Path
import sys

from PySide6.QtCore import QCoreApplication, QSocketNotifier

sys.path.insert(0, str(Path(sys.argv[1]).resolve(strict=True)))
from sim import profile
from sim.samsung_phone import Receiver
from sim.samsung_remote import BEHAVIORS, RemoteBench


def run(stack):
    app = QCoreApplication([])
    board = RemoteBench(stack, model=profile.SAMSUNG_REMOTE)
    receiver = Receiver(board)
    stack.callback(receiver.close)
    if receiver.server.serverAddress().toString() != "127.0.0.1":
        raise RuntimeError("The Samsung lab requires a loopback-only receiver.")

    def command():
        line = sys.stdin.readline(64)
        if not line:
            app.quit()
            return
        action = line.strip()
        if action in ("block", "wait"):
            receiver.blocked = action == "block"
        elif action == "forget":
            receiver.forget()
        elif action in ("allow", "deny") and receiver.pending:
            receiver.decide(action == "allow")
        elif action in BEHAVIORS:
            board.behavior = action
        elif action != "status":
            app.exit(1)
            return
        state = board.summary()
        state.update(pending=bool(receiver.pending), connected=bool(receiver.channels),
                     approved=len(receiver.grants), held=any(c.held for c in receiver.channels.values()))
        print(json.dumps(state), flush=True)

    reader = QSocketNotifier(sys.stdin.fileno(), QSocketNotifier.Type.Read)
    reader.activated.connect(command)
    return app.exec()


if __name__ == "__main__":
    with ExitStack() as resources:
        sys.exit(run(resources))
