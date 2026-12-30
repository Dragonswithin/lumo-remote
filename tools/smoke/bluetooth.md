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

Replace `status` with `up`, `down`, `left`, `right` or `back` for one status read
followed by one real key press on the same stream. To time 30 status reads
and one key in a single visit, use the following command. Omit the last
argument for a read-only measurement.

```sh
python3 -I -B tools/smoke/bluetooth.py /private/pairing.json measure back
```

The client checks the saved leaf certificate before sending credentials on
each connection. Wi-Fi supplies the enabled version 1 endpoint through
`GET /lumo/bluetooth`. The client opens an LE L2CAP channel to its static
random address and PSM (128–255), splitting the TLS stream into packets of
at most 512 bytes. Over LE it repeats the authenticated endpoint read and
checks for a match before `GET /state/device/power_mode` or `PUT /key_command/`.
Both connections use the original IPv4 and port in the Host header.

Each run prints one JSON document on standard output. Each item of `requests`
has a link, a request type (identity, status or key), UTC epoch milliseconds
in `sentMs` and `answeredMs`, monotonic duration in `elapsedMs`, HTTP status
in `http`, an allowlisted `result` word and HTTP byte counts `sentBytes` and
`receivedBytes` including headers, before TLS. Missing values are null.
Only `status` includes a power value (0 or 1). The report omits identifiers,
credentials, response details and which key was sent.

`firstMs` includes LE connection, TLS and the authenticated endpoint read.
`longestMs`, `medianMs` and nearest-rank `p95Ms` cover answered status and key
requests on that warm LE stream. Targets are 1,500 ms for the first and
150 ms for subsequent requests. `failures` counts planned LE requests that
failed or could no longer run.

After a missing LE reply the client attempts exactly one status read on the
same stream, marked `recovery` and excluded from timing statistics. The
six-second deadline applies separately to each exchange. A complete refusal
ends the check without that read. A missing key reply leaves its effect
uncertain even if the read succeeds. The run exits with status 1 on either
failure. It never reconnects or replays a key.

## Offline tests

This command uses OpenSSL for temporary synthetic certificates and in-memory
TLS peers. It creates no sockets and requires no pairing file or radio.

```sh
"$HOME/AIControl/scripts/project_step.py" python3 -I -B tools/smoke/bluetooth_test.py
```
