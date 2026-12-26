#!/usr/bin/env python3
"""Fails when a page names another Compose Multiplatform version than the modules depend on (#1044).

`compose.module-template.yaml` sets the version of kitepdf-compose-viewer and kitepdf-media, and
README.md and docs/compose-viewer.md tell an app which one it gets.
"""

import re
import sys
from pathlib import Path

PAGES = ("README.md", "docs/compose-viewer.md")
NUMBER = r"\d+\.\d+\.\d+(?:-[A-Za-z0-9.]*[A-Za-z0-9])?"


def template_version(text: str) -> str:
    """The version under `compose:` in the text of the template."""
    match = re.search(rf"^  compose:\n(?:    .*\n)*?    version: *[\"']?({NUMBER})", text, re.MULTILINE)
    if match is None:
        raise ValueError("compose.module-template.yaml sets no settings.compose.version")
    return match.group(1)


def named_versions(text: str) -> list[tuple[int, str]]:
    """The line and the number of each version on a line that names Compose Multiplatform with one."""
    found = []
    for number, line in enumerate(text.splitlines(), 1):
        if re.search(rf"Compose Multiplatform {NUMBER}", line):
            found += [(number, version) for version in re.findall(NUMBER, line)]
    return found


def problems(root: Path) -> list[str]:
    expected = template_version((root / "compose.module-template.yaml").read_text(encoding="utf-8"))
    out = []
    for page in PAGES:
        versions = named_versions((root / page).read_text(encoding="utf-8"))
        if not versions:
            out.append(f"{page} names no Compose Multiplatform version; the modules depend on {expected}")
        out += [f"{page}:{line} names Compose {version}, and the modules depend on {expected}" for line, version in versions if version != expected]
    return out


def main() -> int:
    found = problems(Path(__file__).resolve().parent.parent)
    for problem in found:
        print(problem, file=sys.stderr)
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
