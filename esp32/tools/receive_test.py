"""Connects to the real glasses from a PC and checks the stream: discovery beacon, FPS,
JPEG frames and ultrasonic readings. Saves the last frame as last_frame.jpg.

Usage: python receive_test.py [--host IP] [--seconds 10]
"""
import argparse
import socket
import struct
import time


def find_glasses(timeout: float) -> tuple[str, int]:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("", 8889))
    s.settimeout(timeout)
    try:
        while True:
            data, (ip, _) = s.recvfrom(64)
            parts = data.decode("ascii", "replace").split()
            if len(parts) == 2 and parts[0] == "CLEARPATH":
                return ip, int(parts[1])
    finally:
        s.close()


def read_exact(sock: socket.socket, n: int) -> bytes:
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("glasses closed the connection")
        buf += chunk
    return buf


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--host")
    ap.add_argument("--seconds", type=float, default=10)
    ap.add_argument("--out", default="last_frame.jpg")
    args = ap.parse_args()

    if args.host:
        host, port = args.host, 8888
    else:
        print("waiting for beacon on udp/8889 ...", flush=True)
        host, port = find_glasses(6)
        print(f"beacon from {host}, tcp port {port}", flush=True)

    sock = socket.create_connection((host, port), timeout=5)
    frames = sonar = 0
    sizes = []
    last_jpeg = last_sonar = None
    start = time.time()
    while time.time() - start < args.seconds:
        while read_exact(sock, 1) != b"\xBA":
            pass
        if read_exact(sock, 1) != b"\xC1":
            continue
        ptype = read_exact(sock, 1)[0]
        (length,) = struct.unpack("<I", read_exact(sock, 4))
        payload = read_exact(sock, length)
        if ptype == 0x01:
            frames += 1
            sizes.append(length)
            last_jpeg = payload
        elif ptype == 0x10:
            sonar += 1
            vals = struct.unpack(f"<{length // 2}H", payload)
            last_sonar = [-1 if v == 0xFFFF else v for v in vals]
    elapsed = time.time() - start
    sock.close()

    print(f"frames: {frames} in {elapsed:.1f}s = {frames / elapsed:.1f} FPS, "
          f"avg JPEG {sum(sizes) / max(1, len(sizes)) / 1024:.1f} KB")
    print(f"ultrasonic packets: {sonar}, last reading (cm, left/centre/right): {last_sonar}")
    if last_jpeg:
        open(args.out, "wb").write(last_jpeg)
        print(f"saved {args.out}, valid JPEG: {last_jpeg[:2] == b'\xff\xd8' and last_jpeg[-2:] == b'\xff\xd9'}")


if __name__ == "__main__":
    main()
