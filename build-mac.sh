#!/bin/bash
# Builds "Line 6 Edit (64-bit).app" from Line 6's own Line 6 Edit 3.06 installer.
#
#   ./build-mac.sh ["/path/to/Line 6 Edit 3.06.0.dmg"]
#
# Needs a JDK (8 or newer) and curl. The result goes to ./dist/.
# Also runs on Linux (uses 7z instead of hdiutil/pkgutil) for testing.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
DMG="${1:-$HOME/Downloads/Line 6 Edit 3.06.0.dmg}"
BUILD="$HERE/build"
DIST="$HERE/dist"
APP="$DIST/Line 6 Edit (64-bit).app"
ASM_VERSION=9.7

[ -f "$DMG" ] || { echo "Installer not found: $DMG"; echo "Download Line 6 Edit 3.06 for Mac from line6.com and pass the .dmg path."; exit 1; }
command -v javac >/dev/null || { echo "javac not found. Install a JDK, e.g. Temurin from https://adoptium.net"; exit 1; }

rm -rf "$BUILD" "$APP"
mkdir -p "$BUILD"/{lib,extract,classes/patcher,classes/shim} "$DIST"

# --- 1. ASM bytecode library (for the patcher only) ---------------------
if [ -n "${ASM_JARS:-}" ]; then
    ASM="$ASM_JARS"
else
    for a in asm asm-tree; do
        curl -fsSL -o "$BUILD/lib/$a.jar" \
            "https://repo1.maven.org/maven2/org/ow2/asm/$a/$ASM_VERSION/$a-$ASM_VERSION.jar"
    done
    ASM="$BUILD/lib/asm.jar:$BUILD/lib/asm-tree.jar"
fi

# --- 2. Pull the original app out of the installer ------------------------
echo "Extracting installer..."
if command -v hdiutil >/dev/null; then
    MNT="$BUILD/mnt"; mkdir -p "$MNT"
    hdiutil attach -nobrowse -readonly -quiet -mountpoint "$MNT" "$DMG"
    trap 'hdiutil detach -quiet "$MNT" 2>/dev/null || true' EXIT
    PKG="$(find "$MNT" -maxdepth 2 -name '*.pkg' | head -1)"
    pkgutil --expand-full "$PKG" "$BUILD/extract/pkg"
    hdiutil detach -quiet "$MNT"; trap - EXIT
else
    command -v 7z >/dev/null || { echo "Need hdiutil (macOS) or 7z"; exit 1; }
    7z x -y -o"$BUILD/extract/dmg" "$DMG" >/dev/null
    PKG="$(find "$BUILD/extract/dmg" -name '*.pkg' | head -1)"
    7z x -y -o"$BUILD/extract/pkg" "$PKG" >/dev/null
    PAYLOAD="$(find "$BUILD/extract/pkg" -name 'Payload*' | head -1)"
    mkdir -p "$BUILD/extract/root"
    7z x -y -o"$BUILD/extract/root" "$PAYLOAD" >/dev/null
fi
ORIG="$(find "$BUILD/extract" -name Line6Edit.jar -path '*Resources/Java*' | head -1)"
[ -n "$ORIG" ] || { echo "Line6Edit.jar not found in installer"; exit 1; }
ORIG_RES="$(dirname "$(dirname "$ORIG")")"
echo "Found $ORIG"

# --- 3. Compile patcher + shim, patch the jar -----------------------------
if javac --release 8 -version >/dev/null 2>&1; then REL="--release 8"; else REL="-source 1.8 -target 1.8"; fi
javac -nowarn -cp "$ASM" -d "$BUILD/classes/patcher" "$HERE/patcher/src/Patcher.java"
java -cp "$ASM:$BUILD/classes/patcher" Patcher "$ORIG" "$BUILD/Line6Edit.jar"
javac -nowarn $REL -d "$BUILD/classes/shim" $(find "$HERE/shim/src" -name '*.java')
(cd "$BUILD/classes/shim" && jar uf "$BUILD/Line6Edit.jar" $(find . -name '*.class'))

# --- 4. Assemble the app bundle -------------------------------------------
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/Java"
cp "$BUILD/Line6Edit.jar" "$APP/Contents/Resources/Java/"
cp "$ORIG_RES/Java/line6logo.png" "$APP/Contents/Resources/Java/" 2>/dev/null || true
cp "$ORIG_RES"/*.icns "$APP/Contents/Resources/" 2>/dev/null || true
cp "$HERE/scripts/Info.plist" "$APP/Contents/Info.plist"
cp "$HERE/scripts/launch" "$APP/Contents/MacOS/launch"
chmod 755 "$APP/Contents/MacOS/launch"

echo
echo "Done: $APP"
echo "Plug in your USB-MIDI interface, then open the app."
