#!/usr/bin/env python3
"""Toy DPI box: bridges two interfaces and silently drops a flow once it reads a blocked SNI.

The same `Inspector` is used live (this file as a script) and offline by strategies.py, which replays a
recorded trace through every model. This is a model of published field studies, NOT a real TSPU.

Models (how ClientHello segments are put together):
  arrival  in the order they arrive, sequence numbers ignored
  stream   by sequence number, no limit; the first copy of a byte wins
  stream8  by sequence number, but gives up after 8 out-of-order segments
Every model exists twice: the urgent (OOB) byte is kept in the data or removed from it.
"""
import json
import select
import socket
import struct
import sys
from typing import Optional

BLOCKED = (b".googlevideo.com", b"youtube.com")
MODELS = [(m, strip) for m in ("arrival", "stream", "stream8") for strip in (False, True)]
OUT_OF_ORDER_LIMIT = 8
FREEZE_AFTER_PACKETS = 25


def _hello_sni(hs: bytes) -> Optional[bytes]:
    """None = need more bytes, b"" = no SNI / not a ClientHello."""
    if len(hs) < 4:
        return None
    if hs[0] != 1:
        return b""
    if len(hs) < 4 + int.from_bytes(hs[1:4], "big"):
        return None
    p = 38
    p += 1 + hs[p]
    p += 2 + int.from_bytes(hs[p:p + 2], "big")
    p += 1 + hs[p]
    end = p + 2 + int.from_bytes(hs[p:p + 2], "big")
    p += 2
    while p + 4 <= end:
        kind, size = struct.unpack("!HH", hs[p:p + 4])
        p += 4
        if kind == 0:
            return hs[p + 5:p + size]
        p += size
    return b""


class Inspector:
    """One direction of one TCP flow. feed() returns True = block, False = let go, None = undecided."""

    def __init__(self, model: str, strip_urgent: bool, first_seq: int) -> None:
        self.model, self.strip, self.first_seq = model, strip_urgent, first_seq
        self.buf = b""
        self.cuts: set[int] = set()
        self.pending: dict[int, bytes] = {}
        self.verdict: Optional[bool] = None

    def feed(self, seq: int, data: bytes, urgent: bool) -> Optional[bool]:
        if self.verdict is not None:
            return self.verdict
        if urgent and self.strip:
            data = data[:-1]
        if self.model == "arrival":
            self._append(data)
        else:
            offset = (seq - self.first_seq) & 0xFFFFFFFF
            if offset < len(self.buf):
                return None
            if offset > len(self.buf):
                self.pending[offset] = data
                if self.model == "stream8" and len(self.pending) >= OUT_OF_ORDER_LIMIT:
                    self.verdict = False
                return self.verdict
            self._append(data)
            while len(self.buf) in self.pending:
                self._append(self.pending.pop(len(self.buf)))
        sni = self._parse()
        if sni is not None:
            self.verdict = bool(sni) and any(sni.endswith(name) for name in BLOCKED)
        return self.verdict

    def _append(self, data: bytes) -> None:
        self.buf += data
        self.cuts.add(len(self.buf))

    def _parse(self) -> Optional[bytes]:
        buf, handshake, p = self.buf, b"", 0
        if len(buf) < 5:
            return None if not buf or buf[:1] == b"\x16" else b""
        if buf[0] != 0x16 or buf[1] != 3:
            return b""
        while True:
            if p + 5 > len(buf):
                return None
            if buf[p] != 0x16:
                return b""
            size = int.from_bytes(buf[p + 3:p + 5], "big")
            if p + 5 + size > len(buf):
                return None
            handshake += buf[p + 5:p + 5 + size]
            p += 5 + size
            sni = _hello_sni(handshake)
            if sni is not None:
                return sni
            # Field study: TLS records are joined only when a record ends on a segment border.
            if self.model == "arrival" and p not in self.cuts:
                return b""


class Box:
    """mode: a model name, or trace | ipdrop | reply (server data lost) | freeze (dies after 25 packets)."""

    def __init__(self, mode: str, strip_urgent: bool) -> None:
        self.mode, self.strip = mode, strip_urgent
        self.flows: dict[tuple[int, int], dict] = {}

    def allow(self, frame: bytes, up: bool) -> bool:
        if frame[12:14] != b"\x08\0" or frame[23] != 6:
            return True
        ip = frame[14:]
        tcp = ip[(ip[0] & 15) * 4:int.from_bytes(ip[2:4], "big")]
        sport, dport, seq = struct.unpack("!HHI", tcp[:8])
        flags, data = tcp[13], bytes(tcp[(tcp[12] >> 4) * 4:])
        if self.mode == "trace":
            if data:
                print(json.dumps([up, seq, bool(flags & 0x20), ip[8], data.hex()]), flush=True)
            return True
        if self.mode == "ipdrop":
            return False
        key = (sport, dport) if up else (dport, sport)
        if up and flags & 2:
            self.flows[key] = {"dead": False, "n": 0, "look": Inspector(self.mode, self.strip, (seq + 1) & 0xFFFFFFFF)}
            return True
        flow = self.flows.get(key)
        if flow is None:
            return True
        if data and not flow["dead"]:
            if self.mode == "freeze":
                flow["n"] += 1
                flow["dead"] = flow["n"] > FREEZE_AFTER_PACKETS
            elif self.mode == "reply":
                flow["dead"] = not up
            elif up:
                flow["dead"] = flow["look"].feed(seq, data, bool(flags & 0x20)) is True
        return not flow["dead"]


def _tap(name: str) -> socket.socket:
    s = socket.socket(socket.AF_PACKET, socket.SOCK_RAW, socket.htons(3))
    s.bind((name, 0))
    return s


def main() -> None:
    box = Box(sys.argv[1], sys.argv[2:] == ["strip"])
    left, right = _tap("da"), _tap("db")
    while True:
        for s in select.select([left, right], [], [])[0]:
            frame, addr = s.recvfrom(65535)
            if addr[2] != socket.PACKET_OUTGOING and box.allow(frame, s is left):
                try:
                    (right if s is left else left).send(frame)
                except OSError:
                    pass


if __name__ == "__main__":
    main()
