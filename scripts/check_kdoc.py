#!/usr/bin/env python3
"""Fails when one KDoc block follows another in a source file.

Kotlin uses only the second of two KDoc blocks in a row. A declaration inserted between a block
and the declaration it describes thus takes the docs away from the older one (#1147).
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
FOLLOWED = re.compile(r"\*/[ \t]*\n\s*/\*\*")


def orphans(text):
    """The line numbers of the KDoc blocks of text that another KDoc block follows."""
    for match in FOLLOWED.finditer(text):
        start = text.rfind("/*", 0, match.start())
        if text[start:start + 3] == "/**":
            yield text.count("\n", 0, start) + 1


def main():
    found = []
    for path in sorted(ROOT.glob("*/src*/**/*.kt")):
        name = path.relative_to(ROOT).as_posix()
        if name.startswith("build/"):
            continue
        found += [f"{name}:{line}" for line in orphans(path.read_text(encoding="utf-8"))]
    for place in found:
        print(f"{place}: this KDoc block describes nothing, because another one follows it")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
