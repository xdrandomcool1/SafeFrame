#!/usr/bin/env bash
# Builds SafeFrame Szülő with xtool (SwiftPM + the Darwin SDK on Linux/WSL), as an alternative to
# the XcodeGen + Xcode build the CI uses (project.yml, codemagic.yaml, .github/workflows).
#
# Run inside WSL (the repository is the source of truth; nothing is built inside it):
#   bash /mnt/d/OTIO/SafeFrame/SafeFrame-iOS-Parent/xtool/build.sh [release|debug]
#
# It copies App/, SafeFrameParentKit/, the fonts, the images and the icon into $SF_BUILD_DIR
# (default /root/SafeFrameParent-build), adds Package.swift, xtool.yml and Info.plist from this
# folder, and runs `xtool dev build --ipa`.
# Widgets: xtool builds app extensions from xtool.yml `extensions` (xtool's Appex guide). The
# extension SafeFrameParentWidgets gets Widgets/Extension + Widgets/Shared (the app gets
# Widgets/Shared too), Config/Widgets-Info.plist with the $(…) settings filled in here, and the App
# Group entitlements (Config/*.entitlements). Not tried on the build Mac (no xtool there); if your
# xtool is too old for `extensions`, set SF_NO_WIDGETS=1 to build the app alone as before (the app
# then simply has no widgets). The IPA is UNSIGNED: this script never signs, never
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

mkdir -p "$OUT/Sources/SafeFrameParent" "$OUT/Resources/Fonts" "$OUT/Resources/Images" "$OUT/Config"
rsync -a --delete "$SRC/App/" "$OUT/Sources/SafeFrameParent/"
rsync -a --delete "$SRC/Widgets/Shared/" "$OUT/Sources/SafeFrameParent/WidgetsShared/"
rsync -a --delete --exclude .build --exclude .swiftpm "$SRC/SafeFrameParentKit/" "$OUT/SafeFrameParentKit/"
rsync -a --delete "$SRC/Resources/Fonts/" "$OUT/Resources/Fonts/"
rsync -a --delete "$SRC/Resources/Images/" "$OUT/Resources/Images/"
cp "$SRC/Resources/Assets.xcassets/AppIcon.appiconset/icon-1024.png" "$OUT/Resources/AppIcon.png"
cp "$HERE/Package.swift" "$HERE/xtool.yml" "$OUT/"
sed -e "s|@VERSION@|$VERSION|" -e "s|@BUILD@|$BUILD|" -e "s|@API@|$API|" -e "s|@GOOGLE@|$GOOGLE|" "$HERE/Info.plist.in" > "$OUT/Info.plist"
cp "$SRC/Config/SafeFrameParent.entitlements" "$SRC/Config/SafeFrameParentWidgets.entitlements" "$OUT/Config/"
if [ "${SF_NO_WIDGETS:-0}" = "1" ]; then
  # Without the extension (Package.swift reads SF_NO_WIDGETS too): the app keeps Widgets/Shared
  # (it writes the snapshot and runs Live Activities, harmless without an extension to read them).
  rm -rf "$OUT/Sources/SafeFrameParentWidgets"
  sed -i.bak -e '/^# The WidgetKit extension/,$d' "$OUT/xtool.yml" && rm -f "$OUT/xtool.yml.bak"
  export SF_NO_WIDGETS
else
  mkdir -p "$OUT/Sources/SafeFrameParentWidgets"
  rsync -a --delete "$SRC/Widgets/Extension/" "$OUT/Sources/SafeFrameParentWidgets/"
  rsync -a "$SRC/Widgets/Shared/" "$OUT/Sources/SafeFrameParentWidgets/Shared/"
  sed -e "s|\$(MARKETING_VERSION)|$VERSION|" -e "s|\$(CURRENT_PROJECT_VERSION)|$BUILD|" \
      -e "s|\$(EXECUTABLE_NAME)|SafeFrameParentWidgets|" -e "s|\$(PRODUCT_NAME)|SafeFrameParentWidgets|" \
      -e "s|\$(PRODUCT_BUNDLE_IDENTIFIER)|com.childsafety.parent.widgets|" \
      "$SRC/Config/Widgets-Info.plist" > "$OUT/Widgets-Info.plist"
fi

cd "$OUT"
echo "SafeFrame Szülő $VERSION ($BUILD), $CONFIG, relay: ${API:-<asked at first start>}"
xtool dev build -c "$CONFIG" --ipa

IPA="$OUT/xtool/SafeFrameParent.ipa"
[ -f "$IPA" ] || { echo "no IPA at $IPA" >&2; exit 1; }
if [ -n "${SF_IPA_OUT:-}" ]; then
  cp "$IPA" "$SF_IPA_OUT/SafeFrame-Parent-iOS-v$VERSION.ipa"
  echo "copied to $SF_IPA_OUT/SafeFrame-Parent-iOS-v$VERSION.ipa"
fi
