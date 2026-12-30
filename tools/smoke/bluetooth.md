# Linux phone check for Lumo TV

Only the TV session runs the client on hardware. Use a Linux host with
Python 3.11 or newer, BlueZ and an LE adapter. The client has no third-party
Python dependencies. It does no scanning, pairing or radio configuration.

**Run the input-role tests first.** BlueZ keeps an entry for the TV for a
while after the phone check. The input test tool refuses an already listed TV.

Supply one temporary Wi-Fi **phone** pairing in a private directory outside
the repository. Create the regular file with mode `0600` as the account running
the check. It must have one link and contain exactly these four JSON fields.
Replace the placeholders privately.

```json
{
  "host": "<paired TV private IPv4>",
  "port": 7345,
  "pin": "<64 hex digits of SHA-256 over the paired leaf certificate DER>",
  "auth": "<temporary phone AUTH_TOKEN>"
}
```

Use the paired RFC 1918 IPv4 address and its HTTPS port. A mapped port is
allowed except 9000. The token must be 1–256 printable ASCII characters
without whitespace. Keep it out of arguments, environment variables and logs.
Retire the temporary pairing and remove its file after the check.

From the remote repository, the TV session can request power status with

```sh
python3 -I -B tools/smoke/bluetooth.py /private/pairing.json status
```

Replace `status` with `up`, `down`, `left`, `right` or `back` for one real key
press. A missing reply leaves the outcome uncertain. The client never retries.

The client checks the saved leaf certificate before sending credentials on
each connection. Wi-Fi supplies the enabled version 1 endpoint through
`GET /lumo/bluetooth`. The client opens an LE L2CAP channel to its static
random address and PSM (128–255), splitting the TLS stream into packets of
at most 512 bytes. Over LE it repeats the authenticated endpoint read and
checks for a match before `GET /state/device/power_mode` or `PUT /key_command/`.
Both connections use the original IPv4 and port in the Host header.
Only the outcome or failing step is printed for these commands.

Use `measure` for a read-only timing check. The first time runs from the start
of the LE connect through TLS and the first authenticated Bluetooth endpoint
reply. The same stream carries 30 consecutive power status reads. The only
output is the first time, warm median, warm nearest-rank p95 and failure count.
The targets are 1,500 ms for the first and 150 ms for subsequent requests.
A broken stream ends the run. Missing answers count as failures and are
excluded from the timing distribution. The check never reconnects.

## Offline tests

This command uses OpenSSL for temporary synthetic certificates and in-memory
TLS peers. It creates no sockets and requires no pairing file or radio.

```sh
"$HOME/AIControl/scripts/project_step.py" python3 -I -B tools/smoke/bluetooth_test.py
```
