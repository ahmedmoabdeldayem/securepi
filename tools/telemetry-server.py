#!/usr/bin/env python3
"""Receiver for the signed health reports of securepi-telemetry.

Every connection needs a client certificate from the device CA (mutual TLS
1.3). The certificate's common name selects the device's directory:

  <devices>/<common name>/ak.pem     attestation key, stored at enrollment
  <devices>/<common name>/pcr8.txt   accepted PCR 8 values, one per line,
                                     # starts a comment

  GET /nonce     a random number, valid once, for 60 seconds, for this device
  POST /report   "key=value" health lines, an empty line, then the TPM quote
                 as quote.msg=, quote.sig= and quote.pcrs= in base64

A report counts only if tpm2_checkquote accepts the quote with the device's
key over SHA-256(nonce line + health lines) and PCR 8 has an accepted value.
Problems (a rejected report, a bad health value, no valid report for
--max-age seconds) are printed when they change, and posted to the URL in the
environment variable ALERT_URL if it is set.

Needs Python 3.10 and tpm2-tools.
"""
import argparse
import base64
import hashlib
import http.server
import os
import pathlib
import re
import secrets
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

NONCE_SECONDS = 60
MAX_BODY = 64 * 1024
DATA_LIMIT = 85
QUOTE_FILES = ("msg", "sig", "pcrs")


class Rejected(Exception):
    """The report is not proven to come from the device in the expected state."""


def log(device, text):
    # Values come from the network: no control characters in the log
    print(f"{device}: {re.sub(r'[^ -~]', '?', text)}", flush=True)


class Devices:
    def __init__(self, directory, max_age):
        self.directory = pathlib.Path(directory)
        self.max_age = max_age
        self.lock = threading.Lock()
        self.nonces = {}
        self.problems = {}
        # A device that never reports is found too, counted from the start
        self.last_valid = {name: time.monotonic() for name in self.names()}

    def names(self):
        return sorted(p.name for p in self.directory.iterdir() if (p / "ak.pem").is_file())

    def new_nonce(self, device):
        nonce = secrets.token_hex(32)
        with self.lock:
            self.nonces[device] = (nonce, time.monotonic() + NONCE_SECONDS)
        return nonce

    def take_nonce(self, device):
        """The open nonce of the device. It is gone afterwards, whatever the result."""
        with self.lock:
            nonce, expires = self.nonces.pop(device, (None, 0))
        if nonce is None or time.monotonic() > expires:
            raise Rejected("no open nonce, replayed or late report")
        return nonce

    def accepted_pcr8(self, device):
        try:
            lines = (self.directory / device / "pcr8.txt").read_text().splitlines()
        except FileNotFoundError:
            return set()
        values = (line.split("#")[0].strip().lower().removeprefix("0x") for line in lines)
        return {v for v in values if v}

    def set_problems(self, device, problems, valid):
        with self.lock:
            if valid:
                self.last_valid[device] = time.monotonic()
            changed = self.problems.get(device, []) != problems
            self.problems[device] = problems
        if changed:
            text = "; ".join(problems) if problems else "all problems solved"
            log(device, f"ALERT {text}" if problems else text)
            threading.Thread(target=post_alert, args=(device, text), daemon=True).start()

    def watch(self):
        while True:
            time.sleep(min(30, self.max_age / 4))
            now = time.monotonic()
            for device in self.names():
                with self.lock:
                    silent = now - self.last_valid.setdefault(device, now) > self.max_age
                if silent:
                    self.set_problems(device, [f"no valid report for {self.max_age} seconds"], False)


def post_alert(device, text):
    url = os.environ.get("ALERT_URL")
    if not url:
        return
    request = urllib.request.Request(url, data=re.sub(r"[^ -~]", "?", text)[:3500].encode(),
                                     headers={"Title": f"{device}: telemetry"})
    try:
        urllib.request.urlopen(request, timeout=20).close()
    except OSError as error:
        log(device, f"could not send the alert ({type(error).__name__})")


def check_quote(ak, quote, qualifier):
    """PCR 8 from the quote, once tpm2_checkquote accepted key, data and digest."""
    with tempfile.TemporaryDirectory() as tmp:
        for name, content in quote.items():
            pathlib.Path(tmp, name).write_bytes(content)
        result = subprocess.run(
            ["tpm2_checkquote", "-u", str(ak), "-m", "msg", "-s", "sig", "-f", "pcrs",
             "-g", "sha256", "-q", qualifier],
            cwd=tmp, capture_output=True, text=True, errors="replace", timeout=10)
    # The PCR values are printed even when the check fails
    if result.returncode != 0:
        raise Rejected("TPM signature does not match this device, nonce and report")
    # Exactly PCR 8 of the SHA-256 bank: root can quote any other PCR, and may
    # have extended one to a value that looks right
    pcrs = re.search(r"^pcrs:\n((?:[ \t]+.*\n)+)", result.stdout, re.M)
    match = pcrs and re.fullmatch(r"\s*sha256:\s*8\s*:\s*0x([0-9A-Fa-f]{64})\s*", pcrs[1])
    if not match:
        raise Rejected("the quote is not over PCR 8 alone")
    return match[1].lower()


def verify(devices, device, body):
    """The health values of a report that passed every check."""
    nonce = devices.take_nonce(device)
    report, separator, tail = body.partition(b"\n\n")
    if not separator:
        raise Rejected("malformed report")
    report += b"\n"
    try:
        fields = dict(line.split("=", 1) for line in tail.decode("ascii").splitlines())
        quote = {n: base64.b64decode(fields[f"quote.{n}"], validate=True) for n in QUOTE_FILES}
        health = dict(line.split("=", 1) for line in report.decode("ascii").splitlines())
    except (ValueError, KeyError) as error:
        raise Rejected("malformed report") from error
    qualifier = hashlib.sha256(nonce.encode() + b"\n" + report).hexdigest()
    pcr8 = check_quote((devices.directory / device / "ak.pem").resolve(), quote, qualifier)
    if pcr8 not in devices.accepted_pcr8(device):
        raise Rejected(f"unexpected boot state, PCR 8 is {pcr8}")
    return health


def health_problems(health):
    problems = []
    if health.get("selinux") != "1":
        problems.append("SELinux is not enforcing")
    if health.get("firewall") != "active":
        problems.append("the firewall is not active")
    if health.get("failed_units") != "0":
        problems.append(f"failed units: {health.get('failed_units', '?')} {health.get('failed_names', '')}".strip())
    used = health.get("data_used_percent", "")
    if not re.fullmatch(r"[0-9]{1,3}", used):
        problems.append("data partition not mounted")
    elif int(used) >= DATA_LIMIT:
        problems.append(f"data partition {used}% full")
    return problems


class Handler(http.server.BaseHTTPRequestHandler):
    server_version = "securepi-telemetry"
    sys_version = ""
    timeout = 20

    def setup(self):
        # The handshake runs in the connection's own thread, with a time
        # limit, so a client that stalls does not block the others
        self.request.settimeout(self.timeout)
        self.request.do_handshake()
        super().setup()

    def device(self):
        subject = self.request.getpeercert()["subject"]
        names = [value for part in subject for key, value in part if key == "commonName"]
        # Only a name from the directory listing is ever used as a path
        return names[0] if len(names) == 1 and names[0] in self.server.devices.names() else None

    def answer(self, status, text=""):
        body = (text + "\n").encode()
        self.send_response(status)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        device = self.device()
        if device is None:
            log(self.client_address[0], "certificate of a device that is not enrolled")
            self.answer(403, "unknown device")
        elif self.path != "/nonce":
            self.answer(404, "not found")
        else:
            self.answer(200, self.server.devices.new_nonce(device))

    def do_POST(self):
        self.close_connection = True
        device = self.device()
        if device is None:
            log(self.client_address[0], "certificate of a device that is not enrolled")
            return self.answer(403, "unknown device")
        length = self.headers.get("Content-Length", "")
        if self.path != "/report" or not re.fullmatch(r"[0-9]{1,6}", length) or int(length) > MAX_BODY:
            return self.answer(400, "bad request")
        body = self.rfile.read(int(length))
        try:
            health = verify(self.server.devices, device, body)
        except (Rejected, subprocess.TimeoutExpired) as error:
            log(device, f"REJECTED {error}")
            self.server.devices.set_problems(device, [f"report rejected: {error}"], False)
            return self.answer(403, "rejected")
        log(device, "valid " + " ".join(f"{k}={v}" for k, v in health.items()))
        self.server.devices.set_problems(device, health_problems(health), True)
        self.answer(200, "ok")

    def log_message(self, *args):
        pass


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):
        # Failed handshakes land here: no certificate, or one from another CA
        log(client_address[0], f"connection refused or broken: {sys.exc_info()[1]}")


def main():
    parser = argparse.ArgumentParser(description="Receiver for signed SecurePi health reports")
    parser.add_argument("--listen", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8443)
    parser.add_argument("--cert", required=True, help="server certificate")
    parser.add_argument("--key", required=True, help="server private key")
    parser.add_argument("--ca", required=True, help="CA that signs the device certificates")
    parser.add_argument("--devices", required=True, help="directory with one directory per device")
    parser.add_argument("--max-age", type=int, default=1800,
                        help="seconds without a valid report before an alert (default 1800)")
    args = parser.parse_args()

    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_3
    context.load_cert_chain(args.cert, args.key)
    context.load_verify_locations(args.ca)
    context.verify_mode = ssl.CERT_REQUIRED

    server = Server((args.listen, args.port), Handler)
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    server.devices = Devices(args.devices, args.max_age)
    threading.Thread(target=server.devices.watch, daemon=True).start()
    print(f"listening on {args.listen}:{args.port}, devices: {', '.join(server.devices.names()) or 'none'}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
