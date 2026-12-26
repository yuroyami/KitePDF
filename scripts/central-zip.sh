#!/usr/bin/env bash
# Builds the signed Maven Central zip of each module and merges the zips into one. Uploaded as one
# deployment, the merged zip makes Central check the whole release first, then publish all of it or
# nothing. The kar-publish plugin packs a multiplatform module as a Kotlin Archive (KAR). A JVM module
# has nothing to put into a KAR, so the toolchain makes its zip in the standard format.
#
# Usage: scripts/central-zip.sh <output zip> <module>...
# Signing reads KOTLIN_TOOLCHAIN_SIGNING_KEY and KOTLIN_TOOLCHAIN_SIGNING_KEY_PASSPHRASE.
set -euo pipefail

if [ $# -lt 2 ]; then
  echo "usage: $0 <output zip> <module>..." >&2
  exit 2
fi
out=$1
shift
case $out in
  /*) ;;
  *) out=$PWD/$out ;;
esac
cd "$(dirname "$0")/.."

kar_tasks=()
jvm_tasks=()
zips=()
for module in "$@"; do
  if grep -q '^product: jvm/lib$' "$module/module.yaml"; then
    jvm_tasks+=(":$module:prepareMavenCentralBundle")
    zips+=("build/tasks/_${module}_prepareMavenCentralBundle/$module-central-bundle.zip")
  else
    kar_tasks+=(":$module:packKarForMavenCentral@kar-publish")
    zips+=("build/tasks/_${module}_packKarForMavenCentral@kar-publish/central-bundle.zip")
  fi
done
rm -f "${zips[@]}"
# kar-publish starts a second toolchain in the same build folder, so the two groups run one after the other.
if [ ${#kar_tasks[@]} -gt 0 ]; then ./kotlin task "${kar_tasks[@]}"; fi
if [ ${#jvm_tasks[@]} -gt 0 ]; then ./kotlin task "${jvm_tasks[@]}"; fi

for zip in "${zips[@]}"; do
  if [ ! -f "$zip" ]; then
    echo "error: the toolchain wrote no $zip. Check the name and the output folder of the task that makes it." >&2
    exit 1
  fi
done

# Each artifact has its own folder, so two zips never hold the same file. Stop if they do.
dupes=$(for zip in "${zips[@]}"; do zipinfo -1 "$zip"; done | sed '/\/$/d' | sort | uniq -d)
if [ -n "$dupes" ]; then
  echo "error: these files are in more than one zip:" >&2
  echo "$dupes" >&2
  exit 1
fi

stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
for zip in "${zips[@]}"; do
  unzip -q -n "$zip" -d "$stage"
done

# Central refuses a file without its signature and both checksums. Stop here instead, before the upload.
missing=$(cd "$stage" && find . -type f ! -name '*.asc' ! -name '*.md5' ! -name '*.sha1' | sed 's|^\./||' | sort |
  while read -r file; do
    for suffix in asc md5 sha1; do
      [ -f "$file.$suffix" ] || echo "$file.$suffix"
    done
  done)
if [ -n "$missing" ]; then
  echo "error: the zips do not hold these files:" >&2
  echo "$missing" >&2
  exit 1
fi

mkdir -p "$(dirname "$out")"
rm -f "$out"
(cd "$stage" && zip -q -r -X -D "$out" .)

files=$(zipinfo -1 "$out" | wc -l | tr -d ' ')
echo "$out: $files files, $(du -h "$out" | cut -f1 | tr -d ' '), in these folders:"
zipinfo -1 "$out" | sed 's|/[^/]*$||' | sort -u
