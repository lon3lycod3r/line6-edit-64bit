#!/bin/bash
# Runs the patched app against a simulated Flextone II (no hardware needed).
#   scripts/run-with-fake-amp.sh   (after ./build-mac.sh)
set -e
HERE="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$HERE/build/fake"
rm -rf "$OUT"; mkdir -p "$OUT"
if javac --release 8 -version >/dev/null 2>&1; then REL="--release 8"; else REL="-source 1.8 -target 1.8"; fi
javac -nowarn $REL -d "$OUT" "$HERE/test/fake-flextone/src/fake/FakeProvider.java"
cp -r "$HERE/test/fake-flextone/src/META-INF" "$OUT/"
exec java -Dl6shim.trace=true -cp "$HERE/build/Line6Edit.jar:$OUT" line6editapp.L6Line6EditApp
