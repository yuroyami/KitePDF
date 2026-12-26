#!/usr/bin/env bash
# Publishes every library of KitePDF to Maven Local as a release has it: the KAR with the JS, Wasm and native code,
# and the JVM and Android artifacts. Signing reads KOTLIN_TOOLCHAIN_SIGNING_KEY and
# KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE.
#
# Usage: scripts/publish-local.sh [<module>...]
set -euo pipefail
cd "$(dirname "$0")/.."

if [ $# -eq 0 ]; then
  set -- kitepdf kitepdf-core kitepdf-pdf kitepdf-epub kitepdf-hyphenation kitepdf-cbz kitepdf-svg kitepdf-xps kitepdf-javascript kitepdf-media kitepdf-net kitepdf-native-renderer kitepdf-skia-renderer kitepdf-compose-viewer
fi
# kar-publish compiles with a second toolchain, one module after the other, so one module per call costs nothing
# and names the module that fails.
for module in "$@"; do
  echo "== $module"
  ./kotlin task ":$module:publishKarToMavenLocal@kar-publish"
done
