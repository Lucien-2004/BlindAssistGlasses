"""Pretend to be the ESP32 glasses over Wi-Fi so the Android app can be tested without hardware.

Usage:  python fake_glasses.py image1.jpg [image2.jpg ...] [--port 8888] [--fps 5] [--sonar 300,120,400]
Then in the app choose 影像來源 → 眼鏡（Wi-Fi） and leave the IP blank: like the real glasses,
this script broadcasts a "CLEARPATH <port>" UDP beacon on port 8889 so the phone finds it.
(The Android emulator cannot receive the broadcast; there use `adb reverse tcp:8888 tcp:8888`
and enter 127.0.0.1.)
Protocol: docs/esp32_protocol.md
"""
import argparse
import socket
import struct
import threading
import time


def packet(ptype: int, payload: bytes) -> bytes:
    return b"\xBA\xC1" + bytes([ptype]) + struct.pack("<I", len(payload)) + payload


def beacon_loop(port: int) -> None:
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    while True:
        try:
            sock.sendto(f"CLEARPATH {port}".encode(), ("255.255.255.255", 8889))
        except OSError:
            pass
        time.sleep(1)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("images", nargs="+")
    ap.add_argument("--port", type=int, default=8888)
    ap.add_argument("--fps", type=float, default=5)
    ap.add_argument("--sonar", default="", help="left,center,right in cm; -1 = no echo")
    args = ap.parse_args()

    frames = [open(p, "rb").read() for p in args.images]
    sonar = [int(v) for v in args.sonar.split(",")] if args.sonar else []
    sonar_payload = struct.pack(f"<{len(sonar)}H", *[0xFFFF if v < 0 else v for v in sonar])

    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", args.port))
    srv.listen(1)
    threading.Thread(target=beacon_loop, args=(args.port,), daemon=True).start()
    print(f"fake glasses listening on :{args.port}, beacon on udp/8889", flush=True)
    while True:
        conn, addr = srv.accept()
        print("phone connected from", addr, flush=True)
        i = 0
        try:
            while True:
                conn.sendall(packet(0x01, frames[i % len(frames)]))
                if sonar:
                    conn.sendall(packet(0x10, sonar_payload))
                i += 1
                time.sleep(1 / args.fps)
        except OSError:
            print("phone disconnected", flush=True)
        finally:
            conn.close()


if __name__ == "__main__":
    main()
