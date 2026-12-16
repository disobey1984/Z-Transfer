#!/usr/bin/env python3
"""Fake Nikon PTP/IP camera for testing the app's PTP/IP client.

Simulates the behaviour documented for Nikon Z bodies in "Verbinden mit dem Computer" mode:
- unpaired profile: any GUID accepted, file access denied until pairing
- pairing: 0x952B (must be first op after OpenSession) -> code, 0x935A(0x2001) -> OK,
  then event 0x4008, link reset, Wi-Fi "restart" (port closed for a few seconds)
- paired profile: other GUIDs get Init_Fail(1)
- probe requests on the event channel
- data phases split into random packet sizes
- options "drop" / "dropforever": the Wi-Fi link breaks in the middle of a video transfer
  (twice, then the camera comes back after a short Wi-Fi restart; with "dropforever" it never does)
"""
import os, random, socket, struct, sys, threading, time, hashlib

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 15740
OUTDIR = sys.argv[2] if len(sys.argv) > 2 else "/tmp/fakecam"
OPTS = set(sys.argv[3].split(",")) if len(sys.argv) > 3 else set()
PARTIAL = "nopartial" not in OPTS
EX = "noex" not in OPTS
CAP = 1024 * 1024 if "cap" in OPTS else None
REQUIRE_PAIRING = "nopairing" not in OPTS
DROP_FOREVER = "dropforever" in OPTS
DROP = "drop" in OPTS or DROP_FOREVER
DROP_HANDLE = 0x104
DROP_POINTS = [5_000_000, 9_000_001]  # absolute byte offsets in the MOV where the link breaks

CAM_GUID = bytes.fromhex("04b00458000000000000001234567890")
CODE = [4, 7, 1, 1]

rnd = random.Random(42)
def blob(n):
    return bytes(rnd.getrandbits(8) for _ in range(n)) if n < 200000 else os.urandom(n)

FILES = {}  # handle -> dict
def add(handle, name, fmt, size, date):
    data = blob(size)
    FILES[handle] = dict(name=name, fmt=fmt, data=data, date=date, parent=0x100)
    os.makedirs(OUTDIR, exist_ok=True)
    with open(os.path.join(OUTDIR, name), "wb") as f:
        f.write(data)

FILES[0x100] = dict(name="100NZ50_", fmt=0x3001, data=b"", date="20261201T120000", parent=0)
add(0x101, "DSC_0001.JPG", 0x3801, 3_456_789, "20261201T120001")
add(0x102, "DSC_0001.NEF", 0x3000, 9_876_543, "20261201T120001")
add(0x103, "DSC_0002.HIF", 0xB802, 2_222_222, "20261202T080000")
add(0x104, "DSC_0003.MOV", 0x300D, 12_345_678, "20261203T090000")
add(0x105, "DSC_0004.MP4", 0x300B, 777_777, "20261204T100000")

state = dict(paired_guid=None, wifi_down_until=0.0, probes_answered=0, conns=0, drops=0)
lock = threading.Lock()
event_socks = {}

def pkt(t, payload=b""):
    return struct.pack("<II", len(payload) + 8, t) + payload

def recv_exact(s, n):
    b = b""
    while len(b) < n:
        c = s.recv(n - len(b))
        if not c:
            raise EOFError
        b += c
    return b

def recv_pkt(s):
    ln, t = struct.unpack("<II", recv_exact(s, 8))
    return t, recv_exact(s, ln - 8)

def ptp_str(s):
    if not s:
        return b"\x00"
    enc = (s + "\x00").encode("utf-16-le")
    return bytes([len(s) + 1]) + enc

def send_data(s, tid, data):
    s.sendall(pkt(9, struct.pack("<IQ", tid, len(data))))
    pos = 0
    while len(data) - pos > 0:
        n = min(len(data) - pos, rnd.choice([1, 100, 4096, 65536, 200000, 1 << 20]))
        last = pos + n >= len(data)
        if last and rnd.random() < 0.5:
            s.sendall(pkt(10, struct.pack("<I", tid) + data[pos:pos + n]))
            s.sendall(pkt(12, struct.pack("<I", tid)))
        elif last:
            s.sendall(pkt(12, struct.pack("<I", tid) + data[pos:pos + n]))
        else:
            s.sendall(pkt(10, struct.pack("<I", tid) + data[pos:pos + n]))
        pos += n
    if not data:
        s.sendall(pkt(12, struct.pack("<I", tid)))

def send_data_and_break(s, tid, data, cut, conn):
    """Starts a data phase for all of `data`, sends `cut` bytes, then the link breaks."""
    s.sendall(pkt(9, struct.pack("<IQ", tid, len(data))))
    pos = 0
    while pos < cut:
        n = min(cut - pos, rnd.choice([100, 4096, 65536, 200000]))
        s.sendall(pkt(10, struct.pack("<I", tid) + data[pos:pos + n]))
        pos += n
    with lock:
        state["drops"] += 1
        n_drop = state["drops"]
        state["wifi_down_until"] = time.time() + (3600.0 if DROP_FOREVER else 2.0)
    print(f"[cam] *** link drop #{n_drop} after {cut} bytes of this chunk", flush=True)
    if n_drop % 2 == 1:  # first drop: hard reset (RST), second: normal close (FIN)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
    ev = event_socks.get(conn)
    try:
        s.close()
    finally:
        if ev:
            try:
                ev.close()
            except Exception:
                pass
    raise EOFError

def maybe_break(s, tid, h, off, chunk, conn):
    """With the drop option, breaks the link when this chunk crosses the next drop point."""
    if not DROP or h != DROP_HANDLE:
        return
    with lock:
        i = state["drops"]
    if i >= len(DROP_POINTS):
        return
    point = DROP_POINTS[i]
    if off < point <= off + len(chunk):
        send_data_and_break(s, tid, chunk, point - off, conn)

def respond(s, code, tid, params=()):
    s.sendall(pkt(7, struct.pack("<HI", code, tid) + b"".join(struct.pack("<I", p) for p in params)))

def device_info():
    d = struct.pack("<HIH", 100, 0xFFFFFFFF, 100) + ptp_str("") + struct.pack("<H", 0)
    ops = [0x1001, 0x1002, 0x1003, 0x1004, 0x1007, 0x1008, 0x1009, 0x952B, 0x935A]
    d += struct.pack("<I", len(ops)) + b"".join(struct.pack("<H", o) for o in ops)
    d += struct.pack("<I", 0) * 4
    d += ptp_str("Nikon Corporation") + ptp_str("Z50_2") + ptp_str("C 1.11") + ptp_str("6012345")
    return d

def object_info(h):
    f = FILES[h]
    size = len(f["data"])
    d = struct.pack("<IHHIHIIIIIIIHII", 0x00010001, f["fmt"], 0, size, 0x3801, 4000, 160, 120,
                    6048 if f["fmt"] != 0x3001 else 0, 4032 if f["fmt"] != 0x3001 else 0, 24,
                    f["parent"], 1 if f["fmt"] == 0x3001 else 0, 0, 0)
    d += ptp_str(f["name"]) + ptp_str(f["date"]) + ptp_str(f["date"]) + ptp_str("")
    return d

def handle_event_channel(s, conn):
    event_socks[conn] = s
    s.sendall(pkt(4))
    def prober():
        try:
            while True:
                time.sleep(1.0)
                s.sendall(pkt(13))
        except Exception:
            pass
    threading.Thread(target=prober, daemon=True).start()
    try:
        while True:
            t, p = recv_pkt(s)
            if t == 14:
                with lock:
                    state["probes_answered"] += 1
    except Exception:
        pass

def handle_cmd(s, payload):
    guid = payload[:16]
    name = payload[16:-4].decode("utf-16-le").rstrip("\x00")
    with lock:
        paired = state["paired_guid"]
        state["conns"] += 1
        conn = state["conns"]
    print(f"[cam] init from guid={guid.hex()} name={name!r} paired={paired.hex() if paired else None}", flush=True)
    if paired is not None and guid != paired:
        s.sendall(pkt(5, struct.pack("<I", 1)))
        s.close()
        return
    s.sendall(pkt(2, struct.pack("<I", conn) + CAM_GUID + "Z50_2\x00".encode("utf-16-le") + struct.pack("<I", 0x10000)))
    is_paired = paired is not None and guid == paired
    first_after_open = False
    code_given = False
    try:
        while True:
            t, p = recv_pkt(s)
            if t != 6:
                continue
            phase, op, tid = struct.unpack("<IHI", p[:10])
            params = list(struct.unpack("<%dI" % ((len(p) - 10) // 4), p[10:]))
            was_first = first_after_open
            first_after_open = False
            if "busy" in OPTS and is_paired and op in (0x1008, 0x100A, 0x101B, 0x9431, 0x1009) and rnd.random() < 0.25:
                respond(s, 0x2019, tid)  # Device Busy: client must retry
                continue
            if op == 0x1002:
                if tid != 0:
                    print(f"[cam] WARNING OpenSession tid={tid}", flush=True)
                first_after_open = True
                respond(s, 0x2001, tid)
            elif op == 0x1001:
                send_data(s, tid, device_info()); respond(s, 0x2001, tid)
            elif op == 0x952B:
                if is_paired or not was_first:
                    respond(s, 0x200F, tid)
                else:
                    code_given = True
                    send_data(s, tid, struct.pack("<I", len(CODE)) + bytes(CODE)); respond(s, 0x2001, tid)
            elif op == 0x935A:
                if not code_given or params != [0x2001]:
                    respond(s, 0x2002, tid); continue
                respond(s, 0x2001, tid)
                print("[cam] pairing confirmed by host, waiting for user OK on camera ...", flush=True)
                time.sleep(1.0)
                ev = event_socks.get(conn)
                if ev:
                    ev.sendall(pkt(8, struct.pack("<HI", 0x4008, 0xFFFFFFFF)))
                time.sleep(0.5)
                with lock:
                    state["paired_guid"] = guid
                    state["wifi_down_until"] = time.time() + 4.0
                print("[cam] paired, resetting link + wifi restart", flush=True)
                try:
                    ev.close()
                except Exception:
                    pass
                s.close()
                return
            elif not is_paired and REQUIRE_PAIRING and op not in (0x1003,):
                respond(s, 0x200F, tid)
            elif op == 0x1004:
                send_data(s, tid, struct.pack("<II", 1, 0x00010001)); respond(s, 0x2001, tid)
            elif op == 0x1007:
                hs = sorted(FILES.keys())
                send_data(s, tid, struct.pack("<I", len(hs)) + b"".join(struct.pack("<I", h) for h in hs)); respond(s, 0x2001, tid)
            elif op == 0x1008:
                if params[0] not in FILES:
                    respond(s, 0x2009, tid)
                else:
                    send_data(s, tid, object_info(params[0])); respond(s, 0x2001, tid)
            elif op == 0x100A:
                send_data(s, tid, b"\xff\xd8THUMB" + struct.pack("<I", params[0]) + b"\xff\xd9"); respond(s, 0x2001, tid)
            elif op == 0x101B:
                if not PARTIAL:
                    respond(s, 0x2005, tid); continue
                h, off, mx = params
                n = mx if CAP is None else min(mx, CAP)
                chunk = FILES[h]["data"][off:off + n]
                maybe_break(s, tid, h, off, chunk, conn)
                send_data(s, tid, chunk); respond(s, 0x2001, tid, [len(chunk)])
            elif op == 0x9431:
                if not EX:
                    respond(s, 0x2005, tid); continue
                h, lo, hi, mlo, mhi = params
                off = lo | (hi << 32); mx = mlo | (mhi << 32)
                n = mx if CAP is None else min(mx, CAP)
                chunk = FILES[h]["data"][off:off + n]
                maybe_break(s, tid, h, off, chunk, conn)
                send_data(s, tid, chunk); respond(s, 0x2001, tid, [len(chunk), 0])
            elif op == 0x1009:
                maybe_break(s, tid, params[0], 0, FILES[params[0]]["data"], conn)
                send_data(s, tid, FILES[params[0]]["data"]); respond(s, 0x2001, tid)
            elif op == 0x9803:
                send_data(s, tid, struct.pack("<Q", len(FILES[params[0]]["data"]))); respond(s, 0x2001, tid)
            elif op == 0x1003:
                respond(s, 0x2001, tid)
            else:
                respond(s, 0x2005, tid)
    except (EOFError, ConnectionResetError, BrokenPipeError, OSError):
        pass
    finally:
        try:
            s.close()
        except Exception:
            pass

def serve():
    srv = None
    while True:
        if time.time() < state["wifi_down_until"]:
            if srv:
                srv.close(); srv = None
                print("[cam] wifi down", flush=True)
            time.sleep(0.2); continue
        if srv is None:
            srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            srv.bind(("127.0.0.1", PORT)); srv.listen(8); srv.settimeout(0.2)
            print(f"[cam] listening on {PORT} opts={sorted(OPTS)}", flush=True)
        try:
            c, _ = srv.accept()
        except socket.timeout:
            continue
        c.settimeout(None)
        try:
            t, p = recv_pkt(c)
        except Exception:
            c.close(); continue
        if t == 1:
            threading.Thread(target=handle_cmd, args=(c, p), daemon=True).start()
        elif t == 3:
            conn = struct.unpack("<I", p[:4])[0]
            threading.Thread(target=handle_event_channel, args=(c, conn), daemon=True).start()
        else:
            c.close()

def reporter():
    while True:
        time.sleep(5)
        print(f"[cam] probes answered so far: {state['probes_answered']}", flush=True)

threading.Thread(target=reporter, daemon=True).start()
serve()
