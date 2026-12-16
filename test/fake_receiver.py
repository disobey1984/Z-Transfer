#!/usr/bin/env python3
"""Simulated Chromecast (Cast v2 over TLS) for the JVM tests: speaks just enough of the
protocol for Default Media Receiver sessions and fetches every LOADed URL like a TV would
(a Range request plus the whole file). Writes what it saw to a log file."""
import hashlib, json, socket, ssl, struct, sys, threading, urllib.request

PORT, CERT, KEY, LOG = int(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
log_lock = threading.Lock()

def log(line):
    with log_lock, open(LOG, "a") as f:
        f.write(line + "\n")

def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)

def encode(src, dst, ns, payload):
    def s(field, v):
        b = v.encode()
        return varint(field << 3 | 2) + varint(len(b)) + b
    return varint(1 << 3) + varint(0) + s(2, src) + s(3, dst) + s(4, ns) + varint(5 << 3) + varint(0) + s(6, payload)

def decode(b):
    i, f = 0, {}
    def rv():
        nonlocal i
        r = shift = 0
        while True:
            x = b[i]; i += 1
            r |= (x & 0x7F) << shift
            if not x & 0x80:
                return r
            shift += 7
    while i < len(b):
        key = rv(); field, wt = key >> 3, key & 7
        if wt == 0:
            rv()
        elif wt == 2:
            n = rv(); f[field] = b[i:i + n].decode(); i += n
        else:
            raise ValueError("wire type %d" % wt)
    return f.get(2, ""), f.get(3, ""), f.get(4, ""), f.get(6, "")

def recv_exact(c, n):
    buf = b""
    while len(buf) < n:
        d = c.recv(n - len(buf))
        if not d:
            raise EOFError
        buf += d
    return buf

def fetch(url):
    req = urllib.request.Request(url, headers={"Range": "bytes=0-99"})
    with urllib.request.urlopen(req, timeout=10) as r:
        part, code, crange = r.read(), r.status, r.headers.get("Content-Range")
    with urllib.request.urlopen(url, timeout=10) as r:
        full = r.read()
    return part, code, crange, full

def session(c):
    lock = threading.Lock()
    def send(src, dst, ns, obj):
        body = encode(src, dst, ns, json.dumps(obj))
        with lock:
            c.sendall(struct.pack(">I", len(body)) + body)
    media_ns = "urn:x-cast:com.google.cast.media"
    send("receiver-0", "sender-0", "urn:x-cast:com.google.cast.tp.heartbeat", {"type": "PING"})
    msid = 0
    try:
        while True:
            n = struct.unpack(">I", recv_exact(c, 4))[0]
            src, dst, ns, payload = decode(recv_exact(c, n))
            m = json.loads(payload)
            t = m.get("type")
            rid = m.get("requestId", 0)
            if ns.endswith("heartbeat"):
                if t == "PING":
                    log("PING from %s" % src)
                    send(dst, src, ns, {"type": "PONG"})
                else:
                    log("PONG from %s" % src)
            elif ns.endswith("connection"):
                log("CONNECT %s" % dst)
            elif ns.endswith("receiver"):
                if t == "LAUNCH":
                    log("LAUNCH %s" % m.get("appId"))
                    send("receiver-0", src, ns, {"type": "RECEIVER_STATUS", "requestId": 0, "status": {"applications": []}})
                    send("receiver-0", src, ns, {"type": "RECEIVER_STATUS", "requestId": rid, "status": {"applications": [
                        {"appId": m.get("appId"), "transportId": "web-7", "sessionId": "sess-7", "displayName": "Default Media Receiver"}]}})
                elif t == "STOP":
                    log("STOP %s" % m.get("sessionId"))
                    send("web-7", src, "urn:x-cast:com.google.cast.tp.connection", {"type": "CLOSE"})
                    return
            elif ns == media_ns:
                if t == "LOAD":
                    media = m["media"]
                    part, code, crange, full = fetch(media["contentId"])
                    log("LOAD %s|%s|%s|%d|%s|%d|%s|%s" % (
                        media["metadata"]["title"], media["contentType"], media["streamType"], len(full),
                        hashlib.md5(full).hexdigest(), code, crange, hashlib.md5(part).hexdigest()))
                    msid += 1
                    send(dst, src, ns, {"type": "MEDIA_STATUS", "requestId": rid, "status": [
                        {"mediaSessionId": msid, "playerState": "BUFFERING", "currentTime": 0, "media": {"duration": 12.5}}]})
                    if b"PCMTRACK" in full:
                        send(dst, src, ns, {"type": "MEDIA_STATUS", "requestId": 0, "status": [
                            {"mediaSessionId": msid, "playerState": "IDLE", "idleReason": "ERROR"}]})
                    else:
                        send(dst, src, ns, {"type": "MEDIA_STATUS", "requestId": 0, "status": [
                            {"mediaSessionId": msid, "playerState": "PLAYING", "currentTime": 0.1, "media": {"duration": 12.5}}]})
                elif t in ("PAUSE", "PLAY"):
                    log("%s %d" % (t, m.get("mediaSessionId", -1)))
                    send(dst, src, ns, {"type": "MEDIA_STATUS", "requestId": rid, "status": [
                        {"mediaSessionId": msid, "playerState": "PAUSED" if t == "PAUSE" else "PLAYING", "currentTime": 3.0, "media": {"duration": 12.5}}]})
    except (EOFError, ConnectionError, ssl.SSLError):
        pass
    finally:
        c.close()

ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
ctx.load_cert_chain(CERT, KEY)
srv = socket.socket()
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("127.0.0.1", PORT))
srv.listen(4)
print("listening", flush=True)
while True:
    raw, _ = srv.accept()
    try:
        conn = ctx.wrap_socket(raw, server_side=True)
    except ssl.SSLError:
        continue
    threading.Thread(target=session, args=(conn,), daemon=True).start()
