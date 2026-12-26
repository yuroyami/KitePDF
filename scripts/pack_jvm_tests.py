#!/usr/bin/env python3
"""Puts the JVM tests of a module, with everything they need, into one folder of jars.

A system that the Kotlin Toolchain does not run on, such as Alpine Linux, or Windows for Arm with a Java of its own
architecture, then needs only Java to run them (#1460):

    ./kotlin test -p jvm -m kitepdf-javascript --include-classes='*FormScriptTest*'
    python3 scripts/pack_jvm_tests.py kitepdf-javascript build/form-tests
    java -cp 'build/form-tests/*' org.junit.runner.JUnitCore io.github.yuroyami.kitepdf.javascript.FormScriptTest

Run the tests of the module on this machine first, because this takes the classes and jars that such a run leaves.
"""
import argparse
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
CACHE = Path.home() / ("Library/Caches/JetBrains/Kotlin" if sys.platform == "darwin" else ".cache/JetBrains/Kotlin")


def dependencies(module):
    """The dependency graph of the module's tests, as the toolchain prints it."""
    result = subprocess.run([str(ROOT / "kotlin"), "show", "dependencies", "-m", module, "-p", "jvm", "--include-tests",
                             "--scope=runtime"], cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.returncode != 0:
        raise RuntimeError(f"cannot read the dependencies of {module}:\n{result.stdout[-4000:]}")
    return result.stdout


def library_jars(graph):
    """The jars of the Maven dependencies that [graph] names."""
    # A line names a Maven dependency as group:artifact:version, with " -> version" when another version won.
    coordinate = re.compile(r"(?<![\w.:-])([\w.-]+):([\w.-]+):([\w.+-]+)(?: -> ([\w.+-]+))?(?: \(\*\))?\s*$", re.M)
    jars = set()
    for group, artifact, asked, won in coordinate.findall(graph):
        version = won or asked
        jar = CACHE / ".m2.cache" / group.replace(".", "/") / artifact / version / f"{artifact}-{version}.jar"
        if jar.is_file():
            jars.add(jar)
    return sorted(jars)


def pack(module, folder, graph):
    """Fills [folder], and answers how many jars it holds."""
    folder.mkdir(parents=True, exist_ok=True)
    if any(folder.iterdir()):
        raise RuntimeError(f"{folder} is not empty")
    tests = ROOT / f"build/artifacts/CompiledJvmArtifact/{module}jvmTest/kotlin-output"
    if not tests.is_dir():
        raise RuntimeError(f"no test classes in {tests}: run the JVM tests of {module} first")
    own = [ROOT / f"build/tasks/_{name}_jarJvm/{name}-jvm.jar" for name in sorted(set(re.findall(r"\bkitepdf[a-z-]*", graph)) | {module})]
    libraries = library_jars(graph)
    if not libraries:
        raise RuntimeError(f"found no jars of the dependencies of {module} in {CACHE}")
    for jar in [j for j in own if j.is_file()] + libraries:
        shutil.copy(jar, folder / jar.name)
    with zipfile.ZipFile(folder / f"{module}-tests.jar", "w", zipfile.ZIP_DEFLATED) as out:
        for file in sorted(tests.rglob("*")):
            if file.is_file():
                out.write(file, file.relative_to(tests).as_posix())
    return len(list(folder.iterdir()))


def main():
    parser = argparse.ArgumentParser(description="Put the JVM tests of a module into a folder of jars.")
    parser.add_argument("module")
    parser.add_argument("folder", type=Path)
    args = parser.parse_args()
    count = pack(args.module, args.folder, dependencies(args.module))
    print(f"{args.folder}: {count} jars")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
