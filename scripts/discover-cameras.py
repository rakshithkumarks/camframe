#!/usr/bin/env python3
"""
Generic ONVIF + RTSP camera scanner for any local /24 network.
Works on Windows, Linux, macOS, and non-rooted Android Termux (zero external packages).

Usage:
  python discover-cameras.py
  python discover-cameras.py --write-config go2rtc.yaml
"""

import argparse
import concurrent.futures
import os
import re
import socket
import uuid

COMMON_RTSP_PORTS = [554, 5543, 8554, 10554]
COMMON_RTSP_PATHS = [
    "/live/channel1",
    "/cam/realmonitor?channel=1&subtype=1",
    "/stream1",
    "/onvif1",
    "/h264",
    "/live/ch0",
    "/live",
]


def get_subnet_prefix() -> str:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        return ".".join(ip.split(".")[:3])
    except Exception:
        return "192.168.1"
    finally:
        s.close()


def onvif_multicast_ips(timeout: float = 1.8) -> set:
    ips = set()
    probe = (
        '<?xml version="1.0" encoding="UTF-8"?>'
        '<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" '
        'xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" '
        'xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" '
        'xmlns:dn="http://www.onvif.org/ver10/network/wsdl">'
        f'<e:Header><w:MessageID>uuid:{uuid.uuid4()}</w:MessageID>'
        '<w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04/discovery</w:To>'
        '<w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>'
        '<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>'
    )
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.settimeout(timeout)
        sock.sendto(probe.encode("utf-8"), ("239.255.255.250", 3702))
        while True:
            _, addr = sock.recvfrom(4096)
            ips.add(addr[0])
    except Exception:
        pass
    finally:
        sock.close()
    return ips


def tcp_open(ip: str, port: int, timeout: float = 0.4) -> bool:
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(timeout)
    try:
        return s.connect_ex((ip, port)) == 0
    except Exception:
        return False
    finally:
        s.close()


def rtsp_request(ip: str, port: int, method: str, path: str, timeout: float = 1.0) -> str:
    try:
        with socket.create_connection((ip, port), timeout=timeout) as s:
            s.settimeout(timeout)
            req = f"{method} rtsp://{ip}:{port}{path} RTSP/1.0\r\nCSeq: 1\r\n\r\n"
            s.sendall(req.encode("ascii"))
            return s.recv(1024).decode("ascii", errors="ignore")
    except Exception:
        return ""


def probe_host(ip: str):
    for port in COMMON_RTSP_PORTS:
        if not tcp_open(ip, port):
            continue
        opt = rtsp_request(ip, port, "OPTIONS", "/")
        if "RTSP/1.0" not in opt:
            continue
        realm_m = re.search(r'realm="([^"]+)"', opt)
        realm = realm_m.group(1) if realm_m else ""
        if "401" in opt:
            path = "/cam/realmonitor?channel=1&subtype=1" if "login to" in realm.lower() else "/stream1"
            hd = "/cam/realmonitor?channel=1&subtype=0" if "login to" in realm.lower() else ""
            return {"ip": ip, "port": port, "path": path, "hd_path": hd, "auth": True, "realm": realm}
        for path in COMMON_RTSP_PATHS:
            desc = rtsp_request(ip, port, "DESCRIBE", path)
            if "RTSP/1.0 200" in desc:
                hd = ""
                if path.endswith("channel1"):
                    hd = path.replace("channel1", "channel0")
                elif "subtype=1" in path:
                    hd = path.replace("subtype=1", "subtype=0")
                return {"ip": ip, "port": port, "path": path, "hd_path": hd, "auth": False, "realm": ""}
            if "401" in desc:
                rm = re.search(r'realm="([^"]+)"', desc)
                return {"ip": ip, "port": port, "path": path, "hd_path": "", "auth": True, "realm": rm.group(1) if rm else ""}
        return {"ip": ip, "port": port, "path": "/stream1", "hd_path": "", "auth": False, "realm": realm}
    return None


def write_go2rtc_yaml(cameras: list, out_path: str):
    lines = [
        "api:",
        '  listen: ":1984"',
        '  static_dir: "www"',
        '  origin: "*"',
        "",
        "rtsp:",
        '  listen: ":8554"',
        "",
        "webrtc:",
        '  listen: ":8555"',
        "",
        "streams:",
    ]
    if not cameras:
        lines.append("  {}")
    for idx, cam in enumerate(cameras, start=1):
        cid = f"cam_{idx}"
        if cam["auth"]:
            lines.append(f"  # {cid} requires credentials (replace USER:PASSWORD and uncomment):")
            lines.append(f"  # {cid}:")
            lines.append(f"  #   - rtsp://USER:PASSWORD@{cam['ip']}:{cam['port']}{cam['path']}")
            if cam["hd_path"]:
                lines.append(f"  # {cid}_hd:")
                lines.append(f"  #   - rtsp://USER:PASSWORD@{cam['ip']}:{cam['port']}{cam['hd_path']}")
        else:
            lines.append(f"  {cid}:")
            lines.append(f"    - rtsp://{cam['ip']}:{cam['port']}{cam['path']}")
            if cam["hd_path"]:
                lines.append(f"  {cid}_hd:")
                lines.append(f"    - rtsp://{cam['ip']}:{cam['port']}{cam['hd_path']}")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print(f"Wrote {out_path} ({len(cameras)} camera(s)).")


def main():
    parser = argparse.ArgumentParser(description="Generic ONVIF/RTSP camera scanner")
    parser.add_argument("--subnet", help="Subnet prefix (e.g. 192.168.1). Auto-detected if omitted.")
    parser.add_argument("--write-config", help="Write discovered streams to a go2rtc.yaml file.")
    args = parser.parse_args()

    subnet = args.subnet or get_subnet_prefix()
    print(f"Scanning {subnet}.0/24 for ONVIF / RTSP cameras...")
    onvif_ips = onvif_multicast_ips()
    if onvif_ips:
        print(f"ONVIF WS-Discovery replies: {', '.join(sorted(onvif_ips))}")

    ips = [f"{subnet}.{i}" for i in range(1, 255)]
    found = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=32) as ex:
        for res in ex.map(probe_host, ips):
            if res:
                found.append(res)

    found.sort(key=lambda c: [int(x) for x in c["ip"].split(".")])
    if not found:
        print("No RTSP cameras found.")
    for i, c in enumerate(found, 1):
        status = f"AUTH REQUIRED ({c['realm']})" if c["auth"] else "OPEN"
        print(f"  [{i}] {c['ip']}:{c['port']}{c['path']}  [{status}]")

    if args.write_config:
        write_go2rtc_yaml(found, args.write_config)


if __name__ == "__main__":
    main()
