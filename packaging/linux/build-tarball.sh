#!/bin/bash
# Pookify Project (C) 2026
# Licensed under GPL-3.0
#
# Builds a universal portable .tar.gz archive for every Linux distribution
# (Arch, Fedora, openSUSE, Ubuntu, Debian, Void, Gentoo, NixOS, etc.)
# bundling the self-contained runtime + Debian 12 libvlc audio stack + XDG installer.
#
#   ./gradlew :app:createDistributable
#   packaging/linux/build-tarball.sh [app folder] [output tar.gz]
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
APP=${1:-$ROOT/app/build/compose/binaries/main/app/Pookify}
VERSION=${POOKIFY_VERSION:-0.0.11}
OUT=${2:-$ROOT/app/build/compose/binaries/main/tar/Pookify-${VERSION}-linux-x86_64.tar.gz}
WORK=$ROOT/app/build/tarball
CACHE=${XDG_CACHE_HOME:-$HOME/.cache}/pookify-build

if [ ! -x "$APP/bin/Pookify" ]; then
    echo "No application at $APP — run ./gradlew :app:createDistributable first" >&2
    exit 1
fi
mkdir -p "$CACHE"

key=$(sha256sum "$HERE/collect-audio.sh" | cut -c1-16)
AUDIO=$CACHE/audio-$key
if [ ! -f "$AUDIO/libvlc.so.5" ]; then
    mkdir -p "$AUDIO"
    if docker info >/dev/null 2>&1; then
        docker run --rm -v "$HERE:/scripts:ro" -v "$AUDIO:/out" debian:12 \
            bash /scripts/collect-audio.sh /out "$(id -u):$(id -g)"
    elif command -v podman >/dev/null; then
        podman run --rm -v "$HERE:/scripts:ro,Z" -v "$AUDIO:/out:Z" docker.io/library/debian:12 \
            bash /scripts/collect-audio.sh /out
    else
        echo "Needs docker or podman to gather the audio library" >&2
        exit 1
    fi
fi

STAGE=$WORK/Pookify
rm -rf "$WORK"
mkdir -p "$STAGE/lib"
cp -a "$APP/." "$STAGE/"
cp -a "$AUDIO" "$STAGE/lib/audio"
cp "$ROOT/packaging/pookify.png" "$STAGE/pookify.png"

cat > "$STAGE/pookify" <<'EOF'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
export BLAZIFY_AUDIO_DIR="$HERE/lib/audio"
exec "$HERE/bin/Pookify" "$@"
EOF
chmod +x "$STAGE/pookify"

cat > "$STAGE/install.sh" <<'EOF'
#!/bin/sh
set -eu
HERE="$(dirname "$(readlink -f "$0")")"
BIN_DIR="${XDG_BIN_HOME:-$HOME/.local/bin}"
APP_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
ICON_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor/512x512/apps"

mkdir -p "$BIN_DIR" "$APP_DIR" "$ICON_DIR"
ln -sf "$HERE/pookify" "$BIN_DIR/pookify"
cp -f "$HERE/pookify.png" "$ICON_DIR/pookify.png"

cat > "$APP_DIR/pookify.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Pookify
Comment=Pookify music player
Exec=$HERE/pookify %U
Icon=$ICON_DIR/pookify.png
Categories=Audio;AudioVideo;Player;
MimeType=x-scheme-handler/pookify;
Terminal=false
StartupWMClass=com-blazify-desktop-MainKt
DESKTOP

echo "Installed Pookify desktop entry -> $APP_DIR/pookify.desktop"
echo "Run with: $HERE/pookify (or pookify if ~/.local/bin is in PATH)"
EOF
chmod +x "$STAGE/install.sh"

mkdir -p "$(dirname "$OUT")"
tar -C "$WORK" -czf "$OUT" Pookify
echo "$OUT ($(du -h "$OUT" | cut -f1))"

ZIP_OUT="$ROOT/app/build/compose/binaries/main/zip/Pookify-${VERSION}-linux-x86_64.zip"
if command -v zip >/dev/null 2>&1; then
    mkdir -p "$(dirname "$ZIP_OUT")"
    (cd "$WORK" && zip -qry "$ZIP_OUT" Pookify)
    echo "$ZIP_OUT ($(du -h "$ZIP_OUT" | cut -f1))"
fi
