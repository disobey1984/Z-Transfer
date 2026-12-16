#!/usr/bin/env python3
"""Test files for ExifLite: JPEG and HEIF with EXIF shooting data, plus a NEF-like TIFF with Exif IFD."""
import io, os, struct, sys
from PIL import Image
from PIL.TiffImagePlugin import IFDRational

out = sys.argv[1] if len(sys.argv) > 1 else "/tmp/exif"
os.makedirs(out, exist_ok=True)
LENS = "NIKKOR Z DX 16-50mm f/3.5-6.3 VR"

def make_exif(orientation, iso, f, exp, focal, lens, w, h, rei=None):
    ex = Image.Exif()
    ex[0x010F] = "NIKON CORPORATION"
    ex[0x0110] = "NIKON Z50_2"
    ex[0x0112] = orientation
    ifd = ex.get_ifd(0x8769)
    ifd[0x829A] = IFDRational(exp[0], exp[1])
    ifd[0x829D] = IFDRational(int(f * 10), 10)
    ifd[0x8827] = iso
    if rei:
        ifd[0x8830] = 2
        ifd[0x8832] = rei
    ifd[0x920A] = IFDRational(int(focal * 10), 10)
    ifd[0xA434] = lens
    ifd[0xA002] = w
    ifd[0xA003] = h
    return ex

# JPEG, portrait (orientation 6), stored landscape
im = Image.new("RGB", (600, 400), (120, 80, 40))
im.save(os.path.join(out, "portrait.jpg"), exif=make_exif(6, 3200, 5.6, (1, 250), 35, LENS, 600, 400))
# JPEG, landscape, very high ISO via RecommendedExposureIndex
im.save(os.path.join(out, "highiso.jpg"), exif=make_exif(1, 65535, 2.8, (1, 60), 16, "SIGMA 18-50mm F2.8 DC DN | C", 600, 400, rei=102400))

# HEIF with EXIF
import pillow_heif
pillow_heif.register_heif_opener()
him = Image.new("RGB", (640, 480), (30, 90, 160))
ex = make_exif(1, 800, 4.0, (1, 1000), 50, LENS, 640, 480)
him.save(os.path.join(out, "test.heif"), format="HEIF", exif=ex.tobytes())

# NEF-like TIFF: IFD0 (thumb 160x120, orientation 8) -> SubIFDs (raw 6048x4032) + Exif IFD
def nef():
    buf = bytearray(b"II*\x00" + struct.pack("<I", 0))
    def pad():
        while len(buf) % 2: buf.append(0)
    def put(b):
        pad(); o = len(buf); buf.extend(b); return o
    def ifd(entries):
        pad(); start = len(buf)
        buf.extend(struct.pack("<H", len(entries)))
        fix = []
        for tag, typ, cnt, val in sorted(entries, key=lambda e: e[0]):
            if isinstance(val, int):
                vb = struct.pack("<H", val) + b"\0\0" if typ == 3 else struct.pack("<I", val)
                buf.extend(struct.pack("<HHI", tag, typ, cnt) + vb)
            else:
                fix.append((len(buf) + 8, val)); buf.extend(struct.pack("<HHI", tag, typ, cnt) + b"\0\0\0\0")
        buf.extend(struct.pack("<I", 0))
        for pos, val in fix:
            o = put(val); buf[pos:pos + 4] = struct.pack("<I", o)
        return start
    lens = LENS.encode() + b"\0"
    exif = ifd([(0x829A, 5, 1, struct.pack("<II", 1, 500)), (0x829D, 5, 1, struct.pack("<II", 63, 10)),
                (0x8827, 3, 1, 1600), (0x920A, 5, 1, struct.pack("<II", 500, 10)), (0xA434, 2, len(lens), lens)])
    sub0 = ifd([(0x00FE, 4, 1, 1), (0x0100, 4, 1, 6048), (0x0101, 4, 1, 4032)])
    model = b"NIKON Z50_2\0"
    ifd0 = ifd([(0x00FE, 4, 1, 1), (0x0100, 4, 1, 160), (0x0101, 4, 1, 120), (0x010F, 2, 18, b"NIKON CORPORATION\0"),
                (0x0110, 2, len(model), model), (0x0112, 3, 1, 8), (0x014A, 4, 1, sub0), (0x8769, 4, 1, exif)])
    buf[4:8] = struct.pack("<I", ifd0)
    return bytes(buf)
open(os.path.join(out, "test.nef"), "wb").write(nef())
print("written to", out)
