#!/usr/bin/env python3
"""Device performance capture for SafeFrame (3.6.0).

Records the `[METRIC] [PerfMetrics]` lines (docs/PERFORMANCE_BENCHMARK_GUIDE.md) for each scene of
the benchmark procedure and prints the median p50/p90 per stage, so two builds (for example 3.5.9
and 3.6.0) are compared on the same phone with the same scenes. Needs `adb` on PATH and one phone
with the build installed and protection running. Writes nothing to the phone.

    python tools/device_perf_capture.py --label 3.6.0 --seconds 180
    python tools/device_perf_capture.py --label 3.6.0 --scenes still,scroll --seconds 120

The raw log of each scene is kept next to the summary (perf_<label>_<scene>.txt).
"""

import argparse
import re
import statistics
import subprocess
import sys
import time

SCENES = {
    "video": "Video on top: a video playing in the top third of a feed app",
    "typing": "Typing: a chat app with the keyboard up, typing continuously",
    "scroll": "Scrolling: steady scroll in a feed, about one swipe per second",
    "still": "Still screen: a static page, no touch",
}
STAGE_RE = re.compile(r"([A-Za-zÁÉÍÓÖŐÚÜŰáéíóöőúüű]+\d?) (\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)")
LATENCY_RE = re.compile(r"Latency[^0-9]*(\d+(?:\.\d+)?)")


def adb(*args, **kw):
    return subprocess.run(["adb", *args], check=True, **kw)


def parse(lines):
    """Stage -> (list of p50, list of p90) over the captured PerfMetrics lines."""
    stages = {}
    latency = []
    for line in lines:
        if "PerfMetrics" not in line:
            continue
        m = LATENCY_RE.search(line)
        if m:
            latency.append(float(m.group(1)))
        if "Szakasz" not in line:
            continue
        part = line.split("Szakasz", 1)[1]
        for name, p50, p90 in STAGE_RE.findall(part):
            s = stages.setdefault(name, ([], []))
            s[0].append(float(p50))
            s[1].append(float(p90))
    return stages, latency


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--label", required=True, help="build label, e.g. 3.6.0")
    ap.add_argument("--seconds", type=int, default=180, help="capture time per scene (default 180)")
    ap.add_argument("--scenes", default="video,typing,scroll,still")
    args = ap.parse_args()

    try:
        devices = adb("devices", capture_output=True, text=True).stdout.strip().splitlines()[1:]
    except (OSError, subprocess.CalledProcessError):
        sys.exit("adb not found or not working")
    if not any(d.strip().endswith("device") for d in devices):
        sys.exit("no adb device connected")

    rows = []
    for scene in args.scenes.split(","):
        scene = scene.strip()
        input(f"\n[{scene}] {SCENES.get(scene, scene)}\nStart the scene on the phone, then press Enter... ")
        adb("logcat", "-c")
        out = f"perf_{args.label}_{scene}.txt"
        with open(out, "w", encoding="utf-8") as f:
            proc = subprocess.Popen(["adb", "logcat", "-s", "PerfMetrics:I"], stdout=f, stderr=subprocess.DEVNULL)
            time.sleep(args.seconds)
            proc.terminate()
        with open(out, encoding="utf-8", errors="replace") as f:
            lines = f.readlines()
        # The last 2 minutes (12 lines at one line per 10 s), as in the written procedure.
        perf = [l for l in lines if "PerfMetrics" in l][-12:]
        stages, latency = parse(perf)
        rows.append((scene, stages, latency))

    print(f"\n=== {args.label}: median of p50 / p90 per stage (ms) ===")
    for scene, stages, latency in rows:
        cells = [f"{n} {statistics.median(v[0]):.1f}/{statistics.median(v[1]):.1f}" for n, v in stages.items() if v[0]]
        lat = f"Latency {statistics.median(latency):.1f}" if latency else "Latency -"
        print(f"{scene:<7} | {lat} | " + ", ".join(cells))


if __name__ == "__main__":
    main()
