#!/usr/bin/env bash
# Takes harmless screenshots from a test phone or emulator for tools/eval/false_positive_eval.py --dir.
# Open a harmless screen (feed, menu, chat, shop) on the phone, press Enter here, repeat; Ctrl+C ends.
# The files go to tools/eval/screens/ (git-ignored). Never use a child's phone for this, and never
# commit or send the screenshots: they are only for local evaluation.
#
#   tools/eval/collect_screens.sh                 # the only connected device
#   tools/eval/collect_screens.sh -s emulator-5554
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p screens
ADB=${ADB:-adb}
n=$(ls screens | wc -l)
while true; do
    read -r -p "Screen $((n + 1)): open it on the phone, then Enter (Ctrl+C to stop) " _
    n=$((n + 1))
    f="screens/screen-$(date +%Y%m%d-%H%M%S)-$n.png"
    "$ADB" "$@" exec-out screencap -p > "$f"
    echo "  saved $f"
done
