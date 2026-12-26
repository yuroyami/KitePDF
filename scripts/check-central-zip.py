#!/usr/bin/env python3
"""Check a Maven Central zip of KAR publications against the module.yaml of each published module.

Each multiplatform module needs its .kar.xz file, and one artifact each for jvm and android if it has these
platforms. A JVM module (product: jvm/lib) needs one artifact with a .jar file.
The KAR must hold the klib of every other platform and nothing for a platform that module.yaml does not name.
Each artifact needs its sources, javadoc, POM and Gradle module file. Every file needs .asc, .md5 and .sha1.

Usage: python3 scripts/check-central-zip.py <zip> <version> <module>...
"""
from pathlib import Path
import io
import lzma
import re
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
GROUP = "io/github/yuroyami"
SIDE_FILES = (".asc", ".md5", ".sha1")
EXTRA_CHECKSUMS = (".sha256", ".sha512")
SEPARATE = {"jvm": ".jar", "android": ".aar"}


def platforms(module):
    """The list of `platforms:` in the module file, or None for a JVM module."""
    text = (ROOT / module / "module.yaml").read_text()
    if re.search(r"^product: jvm/lib$", text, re.M):
        return None
    line = re.search(r"^  platforms: \[([^]]*)\]", text, re.M)
    if line:
        return re.findall(r"\w+", line.group(1))
    block = re.search(r"^  platforms:\n((?:    (?:- \w+|#.*)\n)+)", text, re.M)
    if not block:
        sys.exit(f"{module}/module.yaml has no list of platforms")
    return re.findall(r"^    - (\w+)", block.group(1), re.M)


def platforms_in_kar(data):
    """The platforms whose klib is in the KAR, which is a zip file inside an XZ stream."""
    with zipfile.ZipFile(io.BytesIO(lzma.decompress(data))) as kar:
        return {n.split("/")[1] for n in kar.namelist() if re.fullmatch(r"platform/\w+/default/manifest", n)}


def main():
    if len(sys.argv) < 4:
        sys.exit(__doc__.strip().splitlines()[-1])
    zip_path, version, modules = sys.argv[1], sys.argv[2], sys.argv[3:]
    errors = []
    folders = set()
    packed = 0
    with zipfile.ZipFile(zip_path) as bundle:
        names = {n for n in bundle.namelist() if not n.endswith("/")}
        files = {n for n in names if not n.endswith(SIDE_FILES + EXTRA_CHECKSUMS)}
        for module in modules:
            declared = platforms(module)
            if declared is None:
                artifacts = {module: ".jar"}
            else:
                artifacts = {module: ".kar.xz"}
                artifacts.update({f"{module}-{p}": SEPARATE[p] for p in declared if p in SEPARATE})
            for artifact, library in artifacts.items():
                folder = f"{GROUP}/{artifact}/{version}"
                folders.add(folder)
                for suffix in (library, "-sources.jar", "-javadoc.jar", ".pom", ".module"):
                    path = f"{folder}/{artifact}-{version}{suffix}"
                    if path not in files:
                        errors.append(f"missing: {path}")

            kar = f"{GROUP}/{module}/{version}/{module}-{version}.kar.xz"
            if kar in files:
                expected = {p for p in declared if p not in SEPARATE}
                found = platforms_in_kar(bundle.read(kar))
                packed += len(found)
                errors += [f"{module}: the KAR has no klib for {p}" for p in sorted(expected - found)]
                errors += [f"{module}: the KAR has a klib for {p}, not in module.yaml" for p in sorted(found - expected)]

    errors += [f"not expected: {n}" for n in sorted(files) if n.rsplit("/", 1)[0] not in folders]
    errors += [f"no {s} file for {n}" for n in sorted(files) for s in SIDE_FILES if n + s not in names]
    if errors:
        print(f"{zip_path} has {len(errors)} problems:", file=sys.stderr)
        for error in errors:
            print(f"  {error}", file=sys.stderr)
        sys.exit(1)
    print(f"{zip_path}: {len(folders)} artifacts at {version}, {packed} klibs in the KARs, {len(files)} signed files")


if __name__ == "__main__":
    main()
