"""Host Lumo TV Emulator's Samsung receiver on loopback for one Android smoke test.

The virtual TV and the encrypted phone protocol belong to the emulator checkout.
An optional model or local setup reply uses the desktop's model reader and pairing limits.
Only test choices and a redacted description of its screen travel over stdio.
Closing stdin discards the private receiver, certificate and approvals.
The guide check reads built-in profiles and project documentation without opening a receiver.
"""

from contextlib import ExitStack
import csv
import json
import os
from pathlib import Path
import sys

from PySide6.QtCore import QCoreApplication, QSocketNotifier

sys.path.insert(0, str(Path(sys.argv[1]).resolve(strict=True)))
from sim import profile
from sim.samsung_phone import Receiver
from sim.samsung_remote import BEHAVIORS, RemoteBench


def selected_device(model):
    from sim import samsung_sets
    if model != "--reply":
        return samsung_sets.BY_MODEL[model]
    # The emulator keeps the model fields and generates its own name and address.
    try:
        return samsung_sets.from_file(Path(os.environ["LUMO_SMOKE_SAMSUNG_REPLY"]))
    except ValueError:
        raise SystemExit("Choose a Samsung setup reply with model, group, network type and resolution.") from None


def check_guide():
    """Report new or changed lab cases. A lab result cannot confirm a physical TV."""
    from sim.samsung_sets import BY_MODEL, address_kind
    docs = Path(__file__).resolve().parents[2] / "docs"
    with (docs / "tv-models.csv").open(encoding="utf-8", newline="") as source:
        cases = {
            row["Model"]: row["Why this model is listed"]
            for row in csv.DictReader(source)
            if row["Series"].startswith("Samsung ") and
            any(value.endswith("#samsung-model-profiles") for value in row.values())
        }
    changed = set(cases) ^ set(BY_MODEL)
    for model in cases.keys() & BY_MODEL.keys():
        device = BY_MODEL[model]
        note = cases[model]
        if device.token:
            fields = device.info(False)["device"]
            expected = (True, not device.power, address_kind(fields) != "synthetic")
            described = ("Encrypted pairing and keys worked in the emulator." in note,
                         "profile omits power status" in note, "entered MAC address" in note)
            if described != expected:
                changed.add(model)
        elif "Discovery only in the emulator." not in note:
            changed.add(model)
    if changed:
        raise SystemExit("Review Samsung compatibility results for " + ", ".join(sorted(changed)))
    print(f"Matched {len(cases)} Samsung profiles to the model list.")


def run(stack, model):
    app = QCoreApplication([])
    board = RemoteBench(stack, model=profile.SAMSUNG_REMOTE)
    expected = None
    if model:
        board.device = selected_device(model)
        info = board.device.info(False)["device"]
        mac = info.get("wifiMac", "none")
        expected = dict(model=board.device.model, discoveryOnly=board.discovery_only,
                        power=board.device.power, mac=None if mac == "none" else mac.lower())
    receiver = Receiver(board)
    stack.callback(receiver.close)
    if model:
        receiver.blocked = board.discovery_only
    if receiver.server.serverAddress().toString() != "127.0.0.1":
        raise RuntimeError("The Samsung lab requires a loopback-only receiver.")

    def command():
        line = sys.stdin.readline(64)
        if not line:
            app.quit()
            return
        action = line.strip()
        if action in ("block", "wait"):
            receiver.blocked = action == "block" or bool(model and board.discovery_only)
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
        state.update(profile=expected, pending=bool(receiver.pending), connected=bool(receiver.channels),
                     approved=len(receiver.grants), held=any(c.held for c in receiver.channels.values()))
        print(json.dumps(state), flush=True)

    reader = QSocketNotifier(sys.stdin.fileno(), QSocketNotifier.Type.Read)
    reader.activated.connect(command)
    return app.exec()


if __name__ == "__main__":
    if sys.argv[2:] == ["--check-guide"]:
        check_guide()
        sys.exit(0)
    if sys.argv[2:] == ["--models"]:
        from sim.samsung_sets import BY_MODEL
        print(json.dumps(list(BY_MODEL)))
        sys.exit(0)
    with ExitStack() as resources:
        sys.exit(run(resources, sys.argv[2] if len(sys.argv) > 2 else None))
