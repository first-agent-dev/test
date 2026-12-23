#!/usr/bin/env python3
"""The "phone app" (uid 2000, so its traffic goes into the TUN): DNS through HEV, then HTTPS.

  app.py get NAME...     download 200 KB from every name at the same time
  app.py idle NAME...    the same, then keep the connection open and silent for 6 s
  app.py ip NAME...      the same without DNS: only the address is known (rrNN.* is 10.0.7.NN)
  app.py hold NAME...    download slowly for 4 s
  app.py udp NAME...     50 datagrams to port 443
"""
import random
import socket
import ssl
import struct
import sys
import threading
import time

HEV_DNS = "10.203.0.2"


def resolve(name: str) -> str:
    query = struct.pack("!HHHHHH", random.randrange(65536), 0x100, 1, 0, 0, 0)
    query += b"".join(bytes([len(x)]) + x.encode() for x in name.split(".")) + b"\0\0\1\0\1"
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.settimeout(3)
        s.sendto(query, (HEV_DNS, 53))
        return socket.inet_ntoa(s.recv(1500)[-4:])


def get(name: str, hold: float = 0, address: str = "", pause: float = 0) -> None:
    started, size = time.time(), 0
    try:
        ctx = ssl._create_unverified_context()
        with ctx.wrap_socket(socket.create_connection((address or resolve(name), 443), 12), server_hostname=name) as s:
            s.settimeout(6)
            s.sendall(b"GET / HTTP/1.1\r\n\r\n")
            while size < 200_000:
                part = s.recv(4096 if pause else 65536)
                if not part:
                    break
                size += len(part)
                time.sleep(pause)
            time.sleep(hold)
        result = "OK" if size >= 200_000 else "SHORT"
    except OSError as error:
        result = type(error).__name__
    print(f"  app {name}: {result} {size} bytes {time.time() - started:.1f}s", flush=True)


def udp(name: str) -> None:
    got = 0
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.connect((resolve(name), 443))
        s.settimeout(0.1)
        for _ in range(50):
            s.send(b"q" * 1200)
            try:
                s.recv(2000)
                got += 1
            except OSError:
                pass
    print(f"  app {name}: {got}/50 UDP replies", flush=True)


COMMANDS = {
    "get": get,
    "idle": lambda name: get(name, hold=6),
    "ip": lambda name: get(name, address=f"10.0.7.{name[2:4]}"),
    "hold": lambda name: get(name, pause=0.08),
    "udp": udp,
}
threads = [threading.Thread(target=COMMANDS[sys.argv[1]], args=(n,)) for n in sys.argv[2:]]
for t in threads:
    t.start()
for t in threads:
    t.join()
