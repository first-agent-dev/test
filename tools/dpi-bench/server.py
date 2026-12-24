#!/usr/bin/env python3
"""Target side of the bench (namespace s): HTTPS 443, UDP echo 443, DNS on 10.0.7.53."""
import os
import socket
import ssl
import struct
import threading
import time

WORK = os.environ.get("DPI_BENCH_DIR", "/tmp/dpi-bench")
BODY = b"x" * 200_000
NEAREST = b"10.0.1.2 => bench (10.0.1.0/24)\n"  # redirector.googlevideo.com: which video servers are near the client


def https() -> None:
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(f"{WORK}/cert.pem", f"{WORK}/key.pem")

    def one(raw: socket.socket) -> None:
        try:
            raw.settimeout(20)
            with ctx.wrap_socket(raw, server_side=True) as t:
                body = NEAREST if t.recv(4096).startswith(b"GET /report_mapping") else BODY
                t.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: %d\r\n\r\n" % len(body) + body)
                t.recv(1)  # keep-alive: the client closes first
        except (OSError, ValueError):
            pass

    with socket.create_server(("0.0.0.0", 443), backlog=100) as s:
        while True:
            threading.Thread(target=one, args=(s.accept()[0],), daemon=True).start()


def udp_echo() -> None:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind(("0.0.0.0", 443))
    while True:
        data, peer = s.recvfrom(2048)
        s.sendto(data, peer)


def dns() -> None:
    """rrNN.* -> 10.0.7.NN, slow* answers after 4 s, everything else -> 10.0.7.2. No IPv6."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind(("10.0.7.53", 53))

    def one(query: bytes, peer: tuple) -> None:
        labels, p = [], 12
        while query[p]:
            labels.append(query[p + 1:p + 1 + query[p]].decode())
            p += 1 + query[p]
        kind, first = struct.unpack("!H", query[p + 1:p + 3])[0], labels[0]
        if first.startswith("slow"):
            time.sleep(4)
        ip = f"10.0.7.{first[2:4]}" if first[:2] == "rr" and first[2:4].isdigit() else "10.0.7.2"
        answer = b"\xc0\x0c" + struct.pack("!HHIH", 1, 1, 60, 4) + socket.inet_aton(ip) if kind == 1 else b""
        s.sendto(query[:2] + b"\x81\x80" + struct.pack("!HHHH", 1, bool(answer), 0, 0)
                 + query[12:p + 5] + answer, peer)

    while True:
        threading.Thread(target=one, args=s.recvfrom(1500), daemon=True).start()


threads = [threading.Thread(target=f) for f in (https, udp_echo, dns)]
for thread in threads:
    thread.start()
