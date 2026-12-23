"""Turn off segmentation/receive offloads on one interface (there is no ethtool in the sandbox)."""
import array
import fcntl
import socket
import struct
import sys

SIOCETHTOOL = 0x8946
SETTERS = (0x15, 0x17, 0x19, 0x1F, 0x22, 0x24, 0x2C)  # rx/tx checksum, sg, tso, ufo, gso, gro

with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
    for command in SETTERS:
        value = array.array("B", struct.pack("II", command, 0))
        try:
            fcntl.ioctl(s, SIOCETHTOOL, struct.pack("16sP", sys.argv[1].encode(), value.buffer_info()[0]))
        except OSError:
            pass  # not every driver has every setting
