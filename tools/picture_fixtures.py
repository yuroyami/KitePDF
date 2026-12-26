#!/usr/bin/env python3
"""Writes the picture data of PictureFixtures and BigTiffFixture, which other tools hardly write (#1457).

- JBIG2 of a generic region in the extended template, with 12 adaptive pixels (ITU-T T.88 Amendment 2).
- JBIG2 of a symbol dictionary in Huffman coding that refines the symbols of another (T.88, 6.5.8.2).
- A fax page in Group 3 coding with a damaged row (ITU-T T.4). libtiff writes the page.
- JPEG 2000 whose COC and QCC come before the COD and the QCD (ITU-T T.800, A.3). OpenJPEG writes the
  picture, and this script puts the four segments in that order.
- A BigTIFF of one strip, compressed with Deflate, as the page of a comic.

Every picture is made here from numbers, so no file has another owner. The script stores the pixels that
another decoder reads: PDFium and Poppler for the refined dictionary and the fax, OpenJPEG for JPEG 2000
and libtiff for the BigTIFF. It stops when one of them reads other pixels than were written. MuPDF 1.27
gives up at the damaged row. None of these knows the extended template, but jbig2-imageio of Apache
PDFBox does. Give its jar with --jbig2-imageio to check that region too, which needs a JDK.

Usage: python3 tools/picture_fixtures.py [--jbig2-imageio jbig2-imageio-3.0.4.jar]
It needs Pillow and pypdfium2, and the programs pdfimages, opj_compress and opj_decompress.
The bytes are the same from run to run with the same versions of these.
"""
import argparse
import base64
import io
import random
import struct
import subprocess
import tempfile
import zlib
from pathlib import Path

import pypdfium2
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
CORE = ROOT / "kitepdf-core/test/io/github/yuroyami/kitepdf/core/render/PictureFixtures.kt"
CBZ = ROOT / "kitepdf-cbz/test/io/github/yuroyami/kitepdf/cbz/BigTiffFixture.kt"


# ---- bilevel pictures: a list of rows of 0 and 1, 1 for black ----------------------------------------

def boxes(seed, width, height, count=9):
    """A picture of filled boxes and single pixels."""
    rng = random.Random(seed)
    rows = [[0] * width for _ in range(height)]
    for _ in range(count):
        x, y = rng.randrange(width - 8), rng.randrange(height - 8)
        for j in range(y, min(height, y + rng.randrange(4, 24))):
            for i in range(x, min(width, x + 6 + (seed + y) % 17)):
                rows[j][i] ^= 1
    for _ in range(width * height // 60):
        rows[rng.randrange(height)][rng.randrange(width)] ^= 1
    return rows


def packed(rows):
    out = bytearray()
    for row in rows:
        for x in range(0, len(row), 8):
            byte = 0
            for i, bit in enumerate(row[x:x + 8]):
                byte |= bit << (7 - i)
            out.append(byte)
    return bytes(out)


def pixel(rows, x, y):
    return rows[y][x] if 0 <= y < len(rows) and 0 <= x < len(rows[0]) else 0


# ---- the MQ coder (T.88, Annex E) --------------------------------------------------------------------

QE = [
    (0x5601, 1, 1, 1), (0x3401, 2, 6, 0), (0x1801, 3, 9, 0), (0x0AC1, 4, 12, 0), (0x0521, 5, 29, 0), (0x0221, 38, 33, 0),
    (0x5601, 7, 6, 1), (0x5401, 8, 14, 0), (0x4801, 9, 14, 0), (0x3801, 10, 14, 0), (0x3001, 11, 17, 0), (0x2401, 12, 18, 0),
    (0x1C01, 13, 20, 0), (0x1601, 29, 21, 0), (0x5601, 15, 14, 1), (0x5401, 16, 14, 0), (0x5101, 17, 15, 0), (0x4801, 18, 16, 0),
    (0x3801, 19, 17, 0), (0x3401, 20, 18, 0), (0x3001, 21, 19, 0), (0x2801, 22, 19, 0), (0x2401, 23, 20, 0), (0x2201, 24, 21, 0),
    (0x1C01, 25, 22, 0), (0x1801, 26, 23, 0), (0x1601, 27, 24, 0), (0x1401, 28, 25, 0), (0x1201, 29, 26, 0), (0x1101, 30, 27, 0),
    (0x0AC1, 31, 28, 0), (0x09C1, 32, 29, 0), (0x08A1, 33, 30, 0), (0x0521, 34, 31, 0), (0x0441, 35, 32, 0), (0x02A1, 36, 33, 0),
    (0x0221, 37, 34, 0), (0x0141, 38, 35, 0), (0x0111, 39, 36, 0), (0x0085, 40, 37, 0), (0x0049, 41, 38, 0), (0x0025, 42, 39, 0),
    (0x0015, 43, 40, 0), (0x0009, 44, 41, 0), (0x0005, 45, 42, 0), (0x0001, 45, 43, 0), (0x5601, 46, 46, 0),
]


class Mq:
    def __init__(self):
        self.a, self.c, self.ct, self.out = 0x8000, 0, 12, bytearray(1)

    def encode(self, contexts, at, bit):
        index, mps = contexts.get(at, (0, 0))
        qe, nmps, nlps, switch = QE[index]
        self.a -= qe
        if bit == mps:
            if self.a & 0x8000:
                self.c += qe
                return
            if self.a < qe:
                self.a = qe
            else:
                self.c += qe
            contexts[at] = (nmps, mps)
        else:
            if self.a < qe:
                self.c += qe
            else:
                self.a = qe
            contexts[at] = (nlps, mps ^ switch)
        while not self.a & 0x8000:
            self.a <<= 1
            self.c <<= 1
            self.ct -= 1
            if self.ct == 0:
                self._byte()

    def _byte(self):
        if self.out[-1] != 0xFF and self.c >= 0x8000000:
            self.out[-1] += 1
            self.c &= 0x7FFFFFF
        if self.out[-1] == 0xFF:
            self.out.append((self.c >> 20) & 0xFF)
            self.c &= 0xFFFFF
            self.ct = 7
        else:
            self.out.append((self.c >> 19) & 0xFF)
            self.c &= 0x7FFFF
            self.ct = 8

    def finish(self):
        top = self.c + self.a
        self.c |= 0xFFFF
        if self.c >= top:
            self.c -= 0x8000
        for _ in range(2):
            self.c <<= self.ct
            self._byte()
        if self.out[-1] != 0xFF:
            self.out.append(0xFF)
        return bytes(self.out[1:]) + b"\xAC"


# ---- JBIG2 (T.88) ------------------------------------------------------------------------------------

def segment(number, kind, refs, body):
    return struct.pack(">IBB", number, kind, len(refs) << 5) + bytes(refs) + struct.pack(">BI", 1, len(body)) + body


def page_info(width, height):
    return segment(0, 48, [], struct.pack(">IIIIBH", width, height, 0, 0, 0, 0))


def region_info(width, height):
    return struct.pack(">IIIIB", width, height, 0, 0, 0)


# The four pixels of the extended template that do not move, and the twelve that do (Amendment 2). Most of
# the twelve stand at other places here than the nominal ones.
FIXED = [(-1, 0), (1, -1), (0, -1), (-1, -1)]
ADAPTIVE = [(-2, 0), (5, -3), (-6, -1), (-1, -2), (1, -4), (2, -1), (-8, 0), (-4, 0), (2, -2), (7, -1), (-2, -9), (-3, -1)]


def extended_template(rows):
    mq, contexts = Mq(), {}
    for y in range(len(rows)):
        for x in range(len(rows[0])):
            mq.encode(contexts, tuple(pixel(rows, x + i, y + j) for i, j in FIXED + ADAPTIVE), rows[y][x])
    at = b"".join(struct.pack("bb", *p) for p in ADAPTIVE)
    body = region_info(len(rows[0]), len(rows)) + b"\x10" + at + mq.finish()
    return page_info(len(rows[0]), len(rows)) + segment(1, 38, [], body)


class Bits:
    def __init__(self):
        self.text = ""

    def put(self, value, count):
        self.text += format(value, "b").zfill(count)[-count:] if count else ""

    def align(self):
        self.text += "0" * (-len(self.text) % 8)

    def raw(self, data):
        self.align()
        self.text += "".join(format(b, "08b") for b in data)

    def bytes(self):
        self.align()
        return int("1" + self.text, 2).to_bytes(len(self.text) // 8 + 1, "big")[1:]


class Table:
    """A table of Annex B as (prefix length, range length, low end), then the lower, the upper and the OOB line."""

    def __init__(self, oob, *lines):
        self.lines, self.oob, self.codes = lines, oob, {}
        code = 0
        for length in range(1, 33):
            code <<= 1
            for i, line in enumerate(lines):
                if line[0] == length:
                    self.codes[i] = code
                    code += 1

    def put(self, bits, value):
        if value is None:
            bits.put(self.codes[len(self.lines) - 1], self.lines[-1][0])
            return
        for i, (prefix, length, low) in enumerate(self.lines[:-3 if self.oob else -2]):
            if prefix and low <= value < low + (1 << length):
                bits.put(self.codes[i], prefix)
                bits.put(value - low, length)
                return
        raise ValueError(value)


B1 = Table(False, (1, 4, 0), (2, 8, 16), (3, 16, 272), (0, 32, -1), (3, 32, 65808))
B2 = Table(True, (1, 0, 0), (2, 0, 1), (3, 0, 2), (4, 3, 3), (5, 6, 11), (0, 32, -1), (6, 32, 75), (6, 0, 0))
B4 = Table(False, (1, 0, 1), (2, 0, 2), (3, 0, 3), (4, 3, 4), (5, 6, 12), (0, 32, -1), (5, 32, 76))
B6 = Table(
    False, (5, 10, -2048), (4, 9, -1024), (4, 8, -512), (4, 7, -256), (5, 6, -128), (5, 5, -64), (4, 5, -32),
    (2, 7, 0), (3, 7, 128), (3, 8, 256), (4, 9, 512), (4, 10, 1024), (6, 32, -2049), (6, 32, 2048),
)
B8 = Table(
    True, (8, 3, -15), (9, 1, -7), (8, 1, -5), (9, 0, -3), (7, 0, -2), (4, 0, -1), (2, 1, 0), (5, 0, 2), (6, 0, 3), (3, 4, 4),
    (6, 1, 20), (4, 4, 22), (4, 5, 38), (5, 6, 70), (5, 7, 134), (6, 7, 262), (7, 8, 390), (6, 10, 646), (9, 32, -16),
    (9, 32, 1670), (2, 0, 0),
)
B11 = Table(
    False, (1, 0, 1), (2, 1, 2), (4, 0, 4), (4, 1, 5), (5, 1, 7), (5, 2, 9), (6, 2, 13), (7, 2, 17), (7, 3, 21), (7, 4, 29),
    (7, 5, 45), (7, 6, 77), (0, 32, -1), (7, 32, 141),
)
B15 = Table(
    False, (7, 4, -24), (6, 2, -8), (5, 1, -4), (4, 0, -2), (3, 0, -1), (1, 0, 0), (3, 0, 1), (4, 0, 2), (5, 1, 3), (6, 2, 5),
    (7, 4, 9), (7, 32, -25), (7, 32, 25),
)

SIZE = 12


def refine(mq, contexts, target, reference, dx, dy):
    """Refinement coding with template 1 (6.3.5.3, Figure 13)."""
    for y in range(SIZE):
        for x in range(SIZE):
            coded = [pixel(target, x + i, y + j) for i, j in ((-1, 0), (1, -1), (0, -1), (-1, -1))]
            seen = [pixel(reference, x - dx + i, y - dy + j) for i, j in ((1, 1), (0, 1), (1, 0), (0, 0), (-1, 0), (0, -1))]
            mq.encode(contexts, tuple(coded + seen), target[y][x])


def refined_dictionary():
    """A dictionary of three symbols, one that refines each of them, and a text region of the refined ones."""
    known = [boxes(seed, SIZE, SIZE, 2) for seed in (11, 12, 13)]
    refined = []
    for seed, glyph in enumerate(known):
        rng = random.Random(seed)
        copy = [row[:] for row in glyph]
        for _ in range(9):
            copy[rng.randrange(SIZE)][rng.randrange(SIZE)] ^= 1
        refined.append(copy)

    # Huffman coding, one height class, and the three symbols side by side without compression (6.5.9).
    bits = Bits()
    B4.put(bits, SIZE)
    for width in (SIZE, 0, 0, None):
        B2.put(bits, width)
    B1.put(bits, 0)
    bits.raw(packed([known[0][y] + known[1][y] + known[2][y] for y in range(SIZE)]))
    B1.put(bits, 0)
    B1.put(bits, 3)
    plain = segment(1, 0, [], struct.pack(">HII", 1, 3, 3) + bits.bytes())

    # SDHUFF, SDREFAGG and SDRTEMPLATE 1 (7.4.2.1.1). Six symbols make a symbol ID of three bits.
    bits, contexts = Bits(), {}
    B4.put(bits, SIZE)
    for i, glyph in enumerate(refined):
        B2.put(bits, SIZE if i == 0 else 0)
        B1.put(bits, 1)
        bits.put(i, 3)
        dx, dy = i - 1, 2 * i - 3
        B15.put(bits, dx)
        B15.put(bits, dy)
        mq = Mq()
        refine(mq, contexts, glyph, known[i], dx, dy)
        data = mq.finish()
        B1.put(bits, len(data))
        bits.raw(data)
    B2.put(bits, None)
    B1.put(bits, 3)
    B1.put(bits, 3)
    second = segment(2, 0, [1], struct.pack(">HII", 0x1003, 3, 3) + bits.bytes())

    # Four rows of five symbols, 14 pixels apart, with the top left as the corner (6.4.5).
    width, height = 72, 60
    page = [[0] * width for _ in range(height)]
    bits = Bits()
    for code in range(35):
        bits.put(1 if code in (1, 2) else 0, 4)
    # The run codes 1 and 2 give the lengths 1, 2 and 2 of the symbol codes 0, 10 and 11.
    for code in (0, 1, 1):
        bits.put(code, 1)
    bits.align()
    B11.put(bits, 1)
    strip = -1
    for row in range(4):
        top = 1 + 15 * row
        B11.put(bits, top - strip)
        strip = top
        B6.put(bits, 2 if row == 0 else 0)
        for column in range(5):
            if column:
                B8.put(bits, 14 - (SIZE - 1))
            symbol = (row + column) % 3
            bits.put((0, 2, 3)[symbol], (1, 2, 2)[symbol])
            for y in range(SIZE):
                for x in range(SIZE):
                    page[top + y][2 + 14 * column + x] |= refined[symbol][y][x]
        B8.put(bits, None)
    # SBHUFF and the corner TOPLEFT, then the standard tables B.6, B.8 and B.11.
    text = segment(3, 6, [2], region_info(width, height) + struct.pack(">HHI", 0x0011, 0, 20) + bits.bytes())
    return page_info(width, height) + plain + second + text, page


# ---- a PDF of one picture, for the other decoders ----------------------------------------------------

def pdf(width, height, data, entries):
    """A page of [width] by [height] points that the picture fills, so a pixel of the page is one of the picture."""
    content = b"%d 0 0 %d 0 0 cm /P Do" % (width, height)
    objects = [
        b"<</Type/Catalog/Pages 2 0 R>>",
        b"<</Type/Pages/Kids[3 0 R]/Count 1>>",
        b"<</Type/Page/Parent 2 0 R/MediaBox[0 0 %d %d]/Contents 4 0 R/Resources<</XObject<</P 5 0 R>>>>>>" % (width, height),
        b"<</Length %d>>stream\n%s\nendstream" % (len(content), content),
        b"<</Type/XObject/Subtype/Image/Width %d/Height %d%s/Length %d>>stream\n%s\nendstream"
        % (width, height, entries.encode(), len(data), data),
    ]
    out, offsets = bytearray(b"%PDF-1.7\n"), []
    for number, body in enumerate(objects, 1):
        offsets.append(len(out))
        out += b"%d 0 obj\n%s\nendobj\n" % (number, body)
    xref = len(out)
    out += b"xref\n0 6\n0000000000 65535 f \n" + b"".join(b"%010d 00000 n \n" % o for o in offsets)
    out += b"trailer\n<</Size 6/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF\n" % xref
    return bytes(out)


def rows_of(image):
    gray = image.convert("L")
    data = gray.tobytes()
    return [[1 if v < 128 else 0 for v in data[y * gray.width:(y + 1) * gray.width]] for y in range(gray.height)]


def by_pdfium(data, folder):
    return pypdfium2.PdfDocument(data)[0].render(scale=1).to_pil()


def by_poppler(data, folder):
    (folder / "p.pdf").write_bytes(data)
    subprocess.run(["pdfimages", "-png", "p.pdf", "poppler"], cwd=folder, check=True, capture_output=True)
    return Image.open(folder / "poppler-000.png")


JBIG2 = "/ColorSpace/DeviceGray/BitsPerComponent 1/Filter/JBIG2Decode"

IMAGEIO = """
import java.nio.file.*;
import javax.imageio.*;
import javax.imageio.stream.*;
public class Read {
    public static void main(String[] a) throws Exception {
        ImageReader r = ImageIO.getImageReadersByFormatName("JBIG2").next();
        r.setInput(ImageIO.createImageInputStream(new java.io.File(a[0])));
        ImageIO.write(r.read(0), "png", new java.io.File(a[1]));
    }
}
"""


def by_jbig2_imageio(jar, stream, folder):
    # The file organisation of Annex D.1 in sequential order, with one page, and the end of the page and of the file.
    header = bytes([0x97, 0x4A, 0x42, 0x32, 0x0D, 0x0A, 0x1A, 0x0A, 1]) + struct.pack(">I", 1)
    (folder / "p.jb2").write_bytes(header + stream + segment(8, 49, [], b"") + segment(9, 51, [], b""))
    (folder / "Read.java").write_text(IMAGEIO)
    subprocess.run(["java", "-cp", str(jar), "Read.java", "p.jb2", "imageio.png"], cwd=folder, check=True, capture_output=True)
    return Image.open(folder / "imageio.png")


def expect(name, wanted, got):
    if wanted != got:
        raise SystemExit(f"{name} reads other pixels than were written")


# ---- the other three ---------------------------------------------------------------------------------

def tiff_tag(data, wanted, default=None):
    """The value of the tag [wanted] of a classic little-endian TIFF, when it is one number, or else [default]."""
    at = struct.unpack_from("<I", data, 4)[0]
    for i in range(struct.unpack_from("<H", data, at)[0]):
        tag, kind, _, value = struct.unpack_from("<HHII", data, at + 2 + 12 * i)
        if tag == wanted:
            return value & 0xFFFF if kind == 3 else value
    if default is None:
        raise SystemExit(f"the TIFF has no tag {wanted}")
    return default


FAX_WIDTH, FAX_HEIGHT, DAMAGED_ROW = 160, 48, 20


def fax():
    """The data of a Group 3 page whose row DAMAGED_ROW holds a code that does not exist, and the page before that."""
    rows = boxes(203, FAX_WIDTH, FAX_HEIGHT, 14)
    # Pillow says that 0 is black, and libtiff codes a bit of 1 as black whatever the TIFF says.
    image = Image.frombytes("1", (FAX_WIDTH, FAX_HEIGHT), packed(rows))
    file = io.BytesIO()
    image.save(file, "TIFF", compression="group3")
    data = file.getvalue()
    start, length = tiff_tag(data, 273), tiff_tag(data, 279)
    if tiff_tag(data, 266, 1) != 1:
        raise SystemExit("the fax has its bits in the other order")
    bits = "".join(format(b, "08b") for b in data[start:start + length])
    # Each row follows an EOL of 11 zeros and a one. Eight zeros in a row start no other code (T.4, 4.1).
    at, eol = -1, "000000000001"
    for _ in range(DAMAGED_ROW + 1):
        at = bits.index(eol, at + 1)
    row = at + len(eol)
    end = bits.index(eol, row)
    if end - row < 40:
        raise SystemExit("the damaged row has too few bits")
    bits = bits[:row + 12] + "00000000" + bits[row + 20:]
    return int("1" + bits, 2).to_bytes(len(bits) // 8 + 1, "big")[1:], rows


def jpeg2000(folder):
    """A JP2 with the COC and the QCC before the COD and the QCD, one with the usual order, and the picture."""
    width, height = 40, 32
    gray = bytes((x * 6 + y * 3 + (90 if (x // 8 + y // 8) % 2 else 0)) & 0xFF for y in range(height) for x in range(width))
    (folder / "p.pgm").write_bytes(b"P5\n%d %d\n255\n" % (width, height) + gray)
    subprocess.run(["opj_compress", "-i", "p.pgm", "-o", "p.jp2", "-n", "3"], cwd=folder, check=True, capture_output=True)
    data = (folder / "p.jp2").read_bytes()
    box = data.index(b"jp2c") - 4
    stream = data[box + 8:]

    def marker(code):
        at = stream.index(bytes([0xFF, code]))
        return at, at + 2 + struct.unpack_from(">H", stream, at + 2)[0]

    def written(code, body):
        return bytes([0xFF, code]) + struct.pack(">H", len(body) + 2) + body

    cod, cod_end = marker(0x52)
    qcd, qcd_end = marker(0x5C)
    if cod_end != qcd:
        raise SystemExit("the QCD does not follow the COD")
    style, steps = stream[cod + 4:cod_end], stream[qcd + 4:qcd_end]
    coc = written(0x53, b"\x00\x00" + style[5:])
    qcc = written(0x5D, b"\x00" + steps)
    # Defaults that the picture was not coded with: one level less, other code-blocks and other exponents.
    other_cod = written(0x52, style[:5] + bytes([style[5] - 1, 2, 2]) + style[8:])
    other_qcd = written(0x5C, steps[:1] + bytes(b - 8 for b in steps[1:-3]))

    def file(middle):
        code = stream[:cod] + middle + stream[qcd_end:]
        return data[:box] + struct.pack(">I", 8 + len(code)) + b"jp2c" + code

    return file(coc + qcc + other_cod + other_qcd), file(other_cod + other_qcd + coc + qcc), width, height, gray


def by_openjpeg(data, folder):
    (folder / "o.jp2").write_bytes(data)
    subprocess.run(["opj_decompress", "-i", "o.jp2", "-o", "o.pgm"], cwd=folder, check=True, capture_output=True)
    return Image.open(folder / "o.pgm").convert("L").tobytes()


def big_tiff():
    width, height = 30, 42
    rgb = bytes(v & 0xFF for y in range(height) for x in range(width) for v in (x * 8, y * 6, (x // 5 + y // 5) % 2 * 200))
    strip = zlib.compress(rgb, 9)
    # Every tag is a LONG8 of one value, but for the three bit depths, which are SHORT. One strip follows them.
    tags = [
        (256, width), (257, height), (258, None), (259, 8), (262, 2), (273, 16 + 8 + 10 * 20 + 8), (277, 3),
        (278, height), (279, len(strip)), (284, 1),
    ]
    data = b"II" + struct.pack("<HHHQQ", 43, 8, 0, 16, len(tags))
    for tag, value in tags:
        data += struct.pack("<HHQ3HH", tag, 3, 3, 8, 8, 8, 0) if value is None else struct.pack("<HHQQ", tag, 16, 1, value)
    data += struct.pack("<Q", 0) + strip
    read = Image.open(io.BytesIO(data))
    read.load()
    expect("libtiff", rgb, read.tobytes())
    return data, width, height, read.tobytes()


# ---- the Kotlin files --------------------------------------------------------------------------------

def constant(name, doc, data):
    text = base64.b64encode(data).decode()
    lines = [text[i:i + 110] for i in range(0, len(text), 110)]
    joined = " +\n".join(f'            "{line}"' for line in lines)
    return f"    /** {doc} */\n    val {name}: ByteArray by lazy {{\n        Base64.decode(\n{joined},\n        )\n    }}\n"


def kotlin(path, package, name, doc, parts):
    path.write_text(
        f"package {package}\n\nimport kotlin.io.encoding.Base64\n\n"
        f"/** {doc} Written by `tools/picture_fixtures.py`, which describes each file (#1457). Do not edit. */\n"
        f"internal object {name} {{\n" + "\n".join(parts) + "}\n"
    )
    print(f"wrote {path.relative_to(ROOT)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jbig2-imageio", type=Path, metavar="JAR")
    jar = parser.parse_args().jbig2_imageio
    with tempfile.TemporaryDirectory() as name:
        folder = Path(name)

        page = boxes(320, 90, 70)
        extended = extended_template(page)
        if jar:
            expect("jbig2-imageio", page, rows_of(by_jbig2_imageio(jar.resolve(), extended, folder)))
        else:
            print("no --jbig2-imageio, so no other decoder checked the extended template")

        refined, text = refined_dictionary()
        document = pdf(len(text[0]), len(text), refined, JBIG2)
        for decoder in (by_pdfium, by_poppler):
            expect(decoder.__name__, text, rows_of(decoder(document, folder)))

        damaged, whole = fax()
        entries = f"/ColorSpace/DeviceGray/BitsPerComponent 1/Filter/CCITTFaxDecode/DecodeParms<</K 0/EndOfLine true/Columns {FAX_WIDTH}/Rows {FAX_HEIGHT}>>"
        document = pdf(FAX_WIDTH, FAX_HEIGHT, damaged, entries)
        for decoder in (by_pdfium, by_poppler):
            shown = rows_of(decoder(document, folder))
            expect(decoder.__name__, whole[:DAMAGED_ROW] + whole[DAMAGED_ROW + 1:], shown[:DAMAGED_ROW] + shown[DAMAGED_ROW + 1:])

        first, usual, width, height, gray = jpeg2000(folder)
        expect("OpenJPEG", gray, by_openjpeg(usual, folder))
        tiff, tiff_width, tiff_height, rgb = big_tiff()

    kotlin(CORE, "io.github.yuroyami.kitepdf.core.render", "PictureFixtures", "Picture data that few programs write, with its pixels.", [
        f"    const val EXTENDED_WIDTH = {len(page[0])}\n    const val EXTENDED_HEIGHT = {len(page)}\n",
        constant("jbig2ExtendedTemplate", "JBIG2 of a generic region with 12 adaptive pixels.", extended),
        constant("jbig2ExtendedTemplatePixels", "Its pixels, one bit each and 1 for black.", packed(page)),
        f"    const val REFINED_WIDTH = {len(text[0])}\n    const val REFINED_HEIGHT = {len(text)}\n",
        constant("jbig2RefinedDictionary", "JBIG2 of a refined symbol dictionary in Huffman coding.", refined),
        constant("jbig2RefinedDictionaryPixels", "Its pixels as PDFium and Poppler read them, one bit each and 1 for black.", packed(text)),
        f"    const val FAX_WIDTH = {FAX_WIDTH}\n    const val FAX_HEIGHT = {FAX_HEIGHT}\n    const val FAX_DAMAGED_ROW = {DAMAGED_ROW}\n",
        constant("damagedFax", "Group 3 fax data with an EOL before each row, and one damaged row.", damaged),
        constant("damagedFaxPixels", "Its pixels as Poppler reads them, one bit each and 1 for black. The damaged row counts for nothing.", packed(shown)),
        f"    const val JPX_WIDTH = {width}\n    const val JPX_HEIGHT = {height}\n",
        constant("jpxComponentStyleFirst", "JPEG 2000 with the COC and the QCC before the COD and the QCD.", first),
        constant("jpxPixels", "Its gray pixels as OpenJPEG reads them with the four segments in the usual order.", gray),
    ])
    kotlin(CBZ, "io.github.yuroyami.kitepdf.cbz", "BigTiffFixture", "A BigTIFF, with its pixels.", [
        f"    const val WIDTH = {tiff_width}\n    const val HEIGHT = {tiff_height}\n",
        constant("file", "The file.", tiff),
        constant("rgb", "Its pixels as libtiff reads them.", rgb),
    ])


if __name__ == "__main__":
    main()
