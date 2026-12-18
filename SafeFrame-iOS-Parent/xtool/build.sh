#!/usr/bin/env bash
# Builds SafeFrame Szülő with xtool (SwiftPM + the Darwin SDK on Linux/WSL), as an alternative to
# the XcodeGen + Xcode build the CI uses (project.yml, codemagic.yaml, .github/workflows).
#
# Run inside WSL (the repository is the source of truth; nothing is built inside it):
#   bash /mnt/d/OTIO/SafeFrame/SafeFrame-iOS-Parent/xtool/build.sh [release|debug]
#
# It copies App/, SafeFrameParentKit/, the fonts, the images and the icon into $SF_BUILD_DIR
# (default /root/SafeFrameParent-build), adds Package.swift, xtool.yml and Info.plist from this
# folder, and runs `xtool dev build --ipa`. The IPA is UNSIGNED: this script never signs, never
# logs in to Apple and never installs. Sideloadly / AltStore / SideStore sign it later.
#
# Environment: SAFEFRAME_API_BASE_URL (the relay; default: the built-in https://safeframe-api.csg.technology),
# GOOGLE_IOS_CLIENT_ID (1.5.0, the iOS OAuth client for "Belépés Google-lel"; empty = no button),
# SF_BUILD_NUMBER (CFBundleVersion, default CURRENT_PROJECT_VERSION from project.yml), SF_BUILD_DIR, SF_IPA_OUT (copy the IPA there).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$(cd "$HERE/.." && pwd)"
OUT="${SF_BUILD_DIR:-/root/SafeFrameParent-build}"
CONFIG="${1:-release}"
VERSION="$(sed -n 's/^ *MARKETING_VERSION: *"\([^"]*\)".*/\1/p' "$SRC/project.yml" | head -1)"
DEFAULT_BUILD="$(sed -n 's/^ *CURRENT_PROJECT_VERSION: *"\([^"]*\)".*/\1/p' "$SRC/project.yml" | head -1)"
BUILD="${SF_BUILD_NUMBER:-${DEFAULT_BUILD:-1}}"
API="${SAFEFRAME_API_BASE_URL:-https://safeframe-api.csg.technology}"
GOOGLE="${GOOGLE_IOS_CLIENT_ID:-}"
[ -n "$VERSION" ] || { echo "MARKETING_VERSION not found in project.yml" >&2; exit 1; }

mkdir -p "$OUT/Sources/SafeFrameParent" "$OUT/Resources/Fonts" "$OUT/Resources/Images"
rsync -a --delete "$SRC/App/" "$OUT/Sources/SafeFrameParent/"
rsync -a --delete --exclude .build --exclude .swiftpm "$SRC/SafeFrameParentKit/" "$OUT/SafeFrameParentKit/"
rsync -a --delete "$SRC/Resources/Fonts/" "$OUT/Resources/Fonts/"
rsync -a --delete "$SRC/Resources/Images/" "$OUT/Resources/Images/"
cp "$SRC/Resources/Assets.xcassets/AppIcon.appiconset/icon-1024.png" "$OUT/Resources/AppIcon.png"
cp "$HERE/Package.swift" "$HERE/xtool.yml" "$OUT/"
sed -e "s|@VERSION@|$VERSION|" -e "s|@BUILD@|$BUILD|" -e "s|@API@|$API|" -e "s|@GOOGLE@|$GOOGLE|" "$HERE/Info.plist.in" > "$OUT/Info.plist"

cd "$OUT"
echo "SafeFrame Szülő $VERSION ($BUILD), $CONFIG, relay: ${API:-<asked at first start>}"
xtool dev build -c "$CONFIG" --ipa

IPA="$OUT/xtool/SafeFrameParent.ipa"
[ -f "$IPA" ] || { echo "no IPA at $IPA" >&2; exit 1; }
if [ -n "${SF_IPA_OUT:-}" ]; then
  cp "$IPA" "$SF_IPA_OUT/SafeFrame-Parent-iOS-v$VERSION.ipa"
  echo "copied to $SF_IPA_OUT/SafeFrame-Parent-iOS-v$VERSION.ipa"
fi
