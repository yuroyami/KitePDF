#!/usr/bin/env python3
"""Write the DATA of kitepdf-core's PresentationForms.kt from Python's Unicode Character Database.

  python3 tools/text/generate_presentation_forms.py

Each Armenian, Hebrew and Arabic presentation form maps to its normalization form KC, without the
space or the tatweel that a spacing form of a mark starts with.
"""
import re
import unicodedata
from pathlib import Path

OUT = Path(__file__).resolve().parents[2] / "kitepdf-core/src/io/github/yuroyami/kitepdf/core/PresentationForms.kt"
BLOCKS = [(0xFB13, 0xFB17), (0xFB1D, 0xFB4F), (0xFB50, 0xFDFF), (0xFE70, 0xFEFC)]


def letters(code):
    char = chr(code)
    if not unicodedata.decomposition(char):
        return ""
    text = unicodedata.normalize("NFKC", char)
    return text[1:] if code >= 0xFB50 and len(text) > 1 and text[0] in " \u0640" else text


def block(first, last):
    codes = ["".join("%04X" % ord(c) for c in letters(code)) for code in range(first, last + 1)]
    return "%04X:%s" % (first, ",".join(codes).rstrip(","))


def main():
    data = ";".join(block(*b) for b in BLOCKS)
    chunks = [data[i:i + 100] for i in range(0, len(data), 100)]
    body = " +\n".join('        "%s"' % c for c in chunks)
    source = OUT.read_text(encoding="utf-8")
    source = re.sub(r"(const val DATA: String =\n).*(\n}\n)$", lambda m: m[1] + body + m[2], source, flags=re.S)
    OUT.write_text(source, encoding="utf-8")


main()
