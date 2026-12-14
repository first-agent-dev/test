#!/usr/bin/env python3
"""Local deterministic HTTP origin for API-37 test-UID traffic through the VPN TUN."""
from __future__ import annotations

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self) -> None:
        if self.path != "/vpn-check":
            self.send_error(404)
            return
        body = b"vpn-fixture-ok"
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt: str, *args: object) -> None:
        # The Android test-UID client sends this marker; the runner's host-side
        # preflight does not. Record only its presence, never the UUID itself.
        # E374: send_error can fire before headers are parsed (malformed request
        # line through the VPN chain) — reading self.headers then raised
        # AttributeError, killed the connection with EOF instead of the 400, and
        # masked the actual corruption; log the raw requestline either way.
        peer = self.client_address[0]
        source = "host-loopback" if peer in {"127.0.0.1", "::1"} else "non-loopback-client"
        headers = getattr(self, "headers", None)
        probe = "test-uid-probe" if (headers is not None and headers.get("X-Arena-Probe-Id")) else "no-probe-id"
        requestline = getattr(self, "requestline", None) or "<unparsed>"
        print(
            f"vpn-fixture source={source} peer={peer} probe={probe} requestline={requestline!r} " + (fmt % args),
            flush=True,
        )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18080)
    parser.add_argument("--ready-file", type=Path, required=True)
    args = parser.parse_args()
    server = ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    server.daemon_threads = True
    args.ready_file.parent.mkdir(parents=True, exist_ok=True)
    args.ready_file.write_text(f"{args.port}\n", encoding="ascii")
    print(f"vpn-fixture listening on 0.0.0.0:{args.port}", flush=True)
    try:
        server.serve_forever(poll_interval=0.2)
    finally:
        server.server_close()
        args.ready_file.unlink(missing_ok=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
