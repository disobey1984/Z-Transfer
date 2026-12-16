#!/usr/bin/env python3
"""Creates test media: a synthetic Nikon-style NEF and MOV/MP4 files with various PCM audio formats."""
import io, os, struct, subprocess, sys
from PIL import Image, ImageDraw

out = sys.argv[1] if len(sys.argv) > 1 else "/tmp/media"
os.makedirs(out, exist_ok=True)

def jpeg(w, h, color, text):
    im = Image.new("RGB", (w, h), color)
    d = ImageDraw.Draw(im)
    d.rectangle([w // 10, h // 10, w // 3, h // 3], fill=(255, 255, 255))
    d.text((w // 2, h // 2), text, fill=(0, 0, 0))
    b = io.BytesIO(); im.save(b, "JPEG", quality=85); return b.getvalue()

full = jpeg(2400, 1600, (200, 30, 30), "FULL")
mid = jpeg(640, 424, (30, 200, 30), "MAKERNOTE")
raw = os.urandom(300_000)
thumb_rgb = bytes(160 * 120 * 3)

# --- build little-endian TIFF/NEF ---
buf = bytearray(b"II*\x00" + struct.pack("<I", 0))
def here(): return len(buf)
def pad():
    while len(buf) % 2: buf.append(0)
def put(b):
    pad(); o = here(); buf.extend(b); return o
def ifd(entries, next_ifd=0):
    """entries: list of (tag, type, count, value_bytes_or_int)"""
    pad(); start = here()
    buf.extend(struct.pack("<H", len(entries)))
    fix = []
    for tag, typ, cnt, val in sorted(entries, key=lambda e: e[0]):
        if isinstance(val, int):
            vb = struct.pack("<H", val) + b"\0\0" if typ == 3 else struct.pack("<I", val)
            buf.extend(struct.pack("<HHI", tag, typ, cnt) + vb)
        else:
            fix.append((here() + 8, val))
            buf.extend(struct.pack("<HHI", tag, typ, cnt) + b"\0\0\0\0")
    buf.extend(struct.pack("<I", next_ifd))
    for pos, val in fix:
        o = put(val)
        buf[pos:pos + 4] = struct.pack("<I", o)
    return start

full_off = put(full)
mid_off = None
raw_off = put(raw)
thumb_off = put(thumb_rgb)

# MakerNote with embedded TIFF (offsets relative to its own header)
mn = bytearray(b"Nikon\x00\x02\x10\x00\x00" + b"II*\x00" + struct.pack("<I", 8))
# preview IFD inside makernote at relative offset after main mn IFD
mn_ifd_rel = 8
mn_main = struct.pack("<H", 1) + struct.pack("<HHII", 0x0011, 13, 1, 0) + struct.pack("<I", 0)
prev_ifd_rel = mn_ifd_rel + len(mn_main)
prev_ifd = struct.pack("<H", 2) + struct.pack("<HHII", 0x0201, 4, 1, 0) + struct.pack("<HHII", 0x0202, 4, 1, len(mid)) + struct.pack("<I", 0)
jpeg_rel = prev_ifd_rel + len(prev_ifd)
mn_main = struct.pack("<H", 1) + struct.pack("<HHII", 0x0011, 13, 1, prev_ifd_rel) + struct.pack("<I", 0)
prev_ifd = struct.pack("<H", 2) + struct.pack("<HHII", 0x0201, 4, 1, jpeg_rel) + struct.pack("<HHII", 0x0202, 4, 1, len(mid)) + struct.pack("<I", 0)
mn += mn_main + prev_ifd + mid

exif_ifd_off = None
sub0 = ifd([(0x00FE, 4, 1, 1), (0x0103, 3, 1, 6), (0x0201, 4, 1, full_off), (0x0202, 4, 1, len(full))])
sub1 = ifd([(0x00FE, 4, 1, 0), (0x0103, 3, 1, 34713), (0x0111, 4, 1, raw_off), (0x0117, 4, 1, len(raw))])
exif = ifd([(0x927C, 7, len(mn), bytes(mn))])
ifd0 = ifd([(0x00FE, 4, 1, 1), (0x010F, 2, 18, b"NIKON CORPORATION\x00"), (0x0110, 2, 6, b"Z50_2\x00"),
            (0x0112, 3, 1, 6), (0x0103, 3, 1, 1), (0x0111, 4, 1, thumb_off), (0x0117, 4, 1, len(thumb_rgb)),
            (0x014A, 4, 2, struct.pack("<II", sub0, sub1)), (0x8769, 4, 1, exif)])
buf[4:8] = struct.pack("<I", ifd0)
open(os.path.join(out, "TEST.NEF"), "wb").write(buf)
open(os.path.join(out, "TEST_full.jpg"), "wb").write(full)
print("NEF written", len(buf), "full at", full_off, "len", len(full))

# --- MOV/MP4 files with different audio formats ---
def ff(args, name):
    cmd = ["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=25:duration=3",
           "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=3,aformat=channel_layouts=stereo",
           "-c:v", "libx264", "-pix_fmt", "yuv420p"] + args + [os.path.join(out, name)]
    subprocess.run(cmd, check=True)

ff(["-c:a", "pcm_s24le"], "a_s24le.mov")
ff(["-c:a", "pcm_s24be"], "a_s24be.mov")
ff(["-c:a", "pcm_s16le"], "a_s16le.mov")
ff(["-c:a", "pcm_s16be"], "a_s16be.mov")
ff(["-c:a", "pcm_s32le"], "a_s32le.mov")
ff(["-c:a", "pcm_f32le"], "a_f32le.mov")

def make_lpcm_v2(src, dst):
    """Rewrites a 24-bit LE 'in24' MOV (moov after mdat) into an Apple-style 'lpcm' version-2 sample entry."""
    data = bytearray(open(src, "rb").read())
    def boxes(start, end):
        p = start
        while p + 8 <= end:
            sz, typ = struct.unpack(">I4s", data[p:p + 8])
            if sz == 1: sz = struct.unpack(">Q", data[p + 8:p + 16])[0]
            yield p, typ.decode("latin1"), sz
            p += sz
    def find_path(start, end, path):
        for p, t, sz in boxes(start, end):
            if t == path[0]:
                if len(path) == 1: return [(p, sz)]
                r = find_path(p + 8, p + sz, path[1:])
                if r: return [(p, sz)] + r
        return None
    moov = [b for b in boxes(0, len(data)) if b[1] == "moov"][0]
    mdat = [b for b in boxes(0, len(data)) if b[1] == "mdat"][0]
    moov_first = moov[0] < mdat[0]
    # find the audio trak (second trak)
    traks = [b for b in boxes(moov[0] + 8, moov[0] + moov[2]) if b[1] == "trak"]
    for tp, _, tsz in traks:
        chain = find_path(tp + 8, tp + tsz, ["mdia", "minf", "stbl", "stsd"])
        if not chain: continue
        stsd_p, stsd_sz = chain[-1]
        ent_p = stsd_p + 16
        ent_sz, ent_t = struct.unpack(">I4s", data[ent_p:ent_p + 8])
        if ent_t != b"in24": continue
        new = bytearray(b"lpcm" + b"\0" * 6 + struct.pack(">H", 1))
        new += struct.pack(">HHI", 2, 0, 0)
        new += struct.pack(">HHhHI", 3, 16, -2, 0, 0x10000)
        new += struct.pack(">IdIIIIII", 72, 48000.0, 2, 0x7F000000, 24, 12, 6, 1)
        new = struct.pack(">I", len(new) + 4) + new
        delta = len(new) - ent_sz
        data[ent_p:ent_p + ent_sz] = new
        # fix sizes of ancestors: moov, trak, mdia, minf, stbl, stsd
        for (bp, bsz) in [moov[:3:2], (tp, tsz)] + chain:
            cur = struct.unpack(">I", data[bp:bp + 4])[0]
            data[bp:bp + 4] = struct.pack(">I", cur + delta)
        # stsz sample size -> bytes per frame
        stbl_p, stbl_sz = chain[-2]
        stbl_sz += delta
        for bp, bt, bsz in boxes(stbl_p + 8, stbl_p + stbl_sz):
            if bt == "stsz":
                old = struct.unpack(">I", data[bp + 12:bp + 16])[0]
                print("   stsz sample size was", old)
                if old == 1:
                    data[bp + 12:bp + 16] = struct.pack(">I", 6)
        if moov_first:
            # mdat moved by delta: fix every chunk offset table
            moov_sz = moov[2] + delta
            def fix(start, end):
                for bp, bt, bsz in boxes(start, end):
                    if bt in ("trak", "mdia", "minf", "stbl"):
                        fix(bp + 8, bp + bsz)
                    elif bt == "stco":
                        n = struct.unpack(">I", data[bp + 12:bp + 16])[0]
                        for i in range(n):
                            q = bp + 16 + 4 * i
                            data[q:q + 4] = struct.pack(">I", struct.unpack(">I", data[q:q + 4])[0] + delta)
                    elif bt == "co64":
                        n = struct.unpack(">I", data[bp + 12:bp + 16])[0]
                        for i in range(n):
                            q = bp + 16 + 8 * i
                            data[q:q + 8] = struct.pack(">Q", struct.unpack(">Q", data[q:q + 8])[0] + delta)
            fix(moov[0] + 8, moov[0] + moov_sz)
        open(dst, "wb").write(data)
        return
    raise SystemExit("no in24 track")

make_lpcm_v2(os.path.join(out, "a_s24le.mov"), os.path.join(out, "a_lpcm24.mov"))
ff(["-c:a", "aac", "-b:a", "128k"], "a_aac.mp4")
for f in sorted(os.listdir(out)):
    if f.endswith((".mov", ".mp4")):
        tag = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries",
                              "stream=codec_tag_string,codec_name,bits_per_raw_sample,bits_per_sample",
                              "-of", "csv=p=0", os.path.join(out, f)], capture_output=True, text=True).stdout.strip()
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", os.path.join(out, f), "-vn", "-f", "f32le", "-ac", "2",
                        os.path.join(out, f + ".f32")], check=True)
        print(f, "->", tag)
