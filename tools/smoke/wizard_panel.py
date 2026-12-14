"""Desktop buttons, TV terms and network switches for two simulated devices. No network or saved state."""
import json
import sys
import tkinter as tk
from tkinter import ttk

root = tk.Tk()
root.title("Lumo · Simulated TV and soundbar")
root.resizable(False, False)
style = ttk.Style(root)
style.theme_use("clam")
style.configure("TButton", padding=(8, 5))
style.configure("Link.TCheckbutton", background="#28352e", foreground="#ffffff")
style.map("Link.TCheckbutton", background=[("active", "#35473c")])
outer = tk.Frame(root, bg="#16201b", padx=14, pady=10)
outer.pack(fill="both", expand=True)


def label(parent, size, color, text=""):
    widget = tk.Label(parent, text=text, font=("Sans", size), fg=color, bg=parent["bg"], anchor="w")
    widget.pack(fill="x")
    return widget


def row(parent):
    frame = tk.Frame(parent, bg=parent["bg"])
    frame.pack(fill="x", pady=3)
    return frame


def card(title):
    box = tk.Frame(outer, bg="#28352e", padx=12, pady=7)
    box.pack(fill="x", pady=3)
    label(box, 13, "#b1e7be", title)
    return box


def send(command):
    print(command, flush=True)


def button(parent, title, callback):
    widget = ttk.Button(parent, text=title, command=callback)
    widget.pack(side="left", padx=(0, 4))
    return widget


holds = {
    "tv": [
        ("Input + Volume Up", "Leave initial setup to reveal the pairing PIN", "input-volume-up"),
        ("Input + Volume Down", "Show the factory reset prompt", "input-volume-down"),
        ("Hold Input", "Confirm the reset prompt or exit store demo", "hold-input"),
    ],
    "bar": [
        ("Power + Volume Up", "Toggle TV remote support", "power-volume-up"),
        ("Power + Volume Down", "Toggle Energy Star", "power-volume-down"),
        ("Bluetooth + Volume Down", "Restore soundbar factory settings", "bluetooth-volume-down"),
        ("Hold Bluetooth", "Start Bluetooth pairing", "hold-bluetooth"),
        ("Hold Power", "Start subwoofer pairing", "hold-power"),
        ("Hold Input", "Find the active audio input", "hold-input"),
    ],
}


def show_holds(kind):
    name = "holds_" + kind
    if name in root.children:
        window = root.children[name]
        window.lift()
        window.focus_set()
        return
    window = tk.Toplevel(root, name=name, bg="#28352e", padx=12, pady=10)
    window.title(("TV" if kind == "tv" else "Soundbar") + " button combinations")
    window.resizable(False, False)
    window.transient(root)
    label(window, 11, "#b1e7be", "One click simulates the full button hold.")
    grid = row(window)
    for index, (title, effect, key) in enumerate(holds[kind]):
        ttk.Button(grid, text=title, command=lambda k=key: send(f"press {kind} {k}")).grid(
            row=index, column=0, sticky="ew", pady=2)
        tk.Label(grid, text=effect, bg=grid["bg"], fg="#ffffff").grid(row=index, column=1, sticky="w", padx=8)
    ttk.Button(window, text="Close", command=window.destroy).pack(anchor="e")


def device_card(kind, title):
    box = card(title)
    display = label(box, 16, "#ffffff")
    status = label(box, 10, "#d1ddd4")
    network = row(box)
    switches = {}
    for key, caption in (("ethernet", "Ethernet cable plugged in"), ("wifi", "Wi-Fi radio on")):
        var = tk.BooleanVar()
        switches[key] = var
        ttk.Checkbutton(network, text=caption, variable=var, style="Link.TCheckbutton",
                        command=lambda k=key, v=var: send(f"link {kind} {k} {'on' if v.get() else 'off'}")
                        ).pack(side="left", padx=(0, 10))
    saved = tk.BooleanVar()
    profile = ttk.Checkbutton(row(box), variable=saved, style="Link.TCheckbutton",
                              command=lambda: send(("save " if saved.get() else "forget ") + kind))
    profile.pack(side="left")
    keys = row(box)
    buttons = [("Power", "power"), ("Input", "input"), ("Vol −", "volume-down"), ("Vol +", "volume-up")]
    if kind == "bar":
        buttons.append(("Bluetooth", "bluetooth"))
    for caption, key in buttons:
        button(keys, caption, lambda k=key: send(f"press {kind} {k}"))
    actions = row(box)
    button(actions, "Button combinations…", lambda: show_holds(kind))
    button(actions, "Factory reset " + ("TV" if kind == "tv" else "soundbar"), lambda: send("factory-reset " + kind))
    return display, status, switches, saved, profile


tv_card = device_card("tv", "Simulated TV")
bar_card = device_card("bar", "Simulated soundbar")
phone = card("Emulator Wi-Fi")
phone_state = label(phone, 10, "#d1ddd4")
networks = row(phone)
phone_buttons = {key: button(networks, "", lambda k=key: send("phone " + k)) for key in ("home", "tv", "bar")}
button(row(outer), "Restart wizard", lambda: send("reset"))
note = label(outer, 10, "#d1ddd4")


def update(_file, _mask):
    line = sys.stdin.readline()
    if not line:
        root.destroy()
        return
    state = json.loads(line)
    names = state["networkNames"]
    current = state["phoneNetwork"]
    for kind, control in phone_buttons.items():
        available = kind == "home" or state["links"][kind]["hotspot"]
        control.config(text=names[kind])
        control.state(["!disabled"] if available and current != kind else ["disabled"])
    for kind, (_, _, switches, saved, profile) in (("tv", tv_card), ("bar", bar_card)):
        network = state["links"][kind]
        for link, var in switches.items():
            var.set(network[link])
        saved.set(bool(network["savedSsid"]))
        profile.config(text="Saved password for " + names["home"])
    tv_screen, tv_status = tv_card[:2]
    bar_screen, bar_status = bar_card[:2]
    overlay = {"language": "Choose a language", "demo": "Store demo", "reset": "Hold Input to confirm factory reset"}
    picture = f"Antenna  ·  Channel {state['channel']}" if state["channel"] else state["source"]
    tv_screen.config(text=("Standby" if not state["tvPower"] else overlay.get(state["overlay"])
                           or ("Pairing PIN   0123" if state["pinVisible"] else state["termsScreen"] or picture)))
    tv_audio = "Speakers off" if state["speakers"] == "Off" else f"Volume {state['tvVolume']}"
    bar_audio = "Muted" if state["barMute"] == "On" else f"Volume {state['barVolume']}"
    bar_screen.config(text=f"{state['barInput']}  ·  {bar_audio}" if state["barPower"] else "Standby")

    def link_status(kind):
        links = state["links"][kind]
        if links["hotspot"]:
            return names[kind] + (" · phone connected" if current == kind else " · available")
        if not links["active"]:
            return "Offline"
        home = "Ethernet" if links["active"] == "Ethernet" else links["savedSsid"]
        return "Connected via " + home

    tv_status.config(text="  ·  ".join((link_status("tv"), state["powerMode"], tv_audio,
                                       "Phone paired" if state["paired"] else "Ready to pair")))
    system = state["barSystem"]
    bar_status.config(text="  ·  ".join(filter(None, (link_status("bar"), f"TV remote {system['vizio_tv_remote']}",
                           f"Energy Star {system['eco_power']}", state["barMessage"]))))
    network = names.get(current)
    connection = f"Connected to {network}" if network else "Wi-Fi disconnected"
    if current in ("tv", "bar"):
        connection += "  ·  No internet"
    phone_state.config(text=connection)
    hint = f'{names["home"]} password in Lumo  {state["homePassword"]}  ·  Manual address  10.0.2.2'
    note.config(text=state["notice"] or hint)


root.tk.createfilehandler(sys.stdin, tk.READABLE, update)
root.mainloop()
