#!/usr/bin/env python3
"""Device performance capture for SafeFrame (3.7.12).

Records the `[METRIC] [PerfMetrics]` lines (docs/PERFORMANCE_BENCHMARK_GUIDE.md) for each scene of
the benchmark procedure and writes a numeric summary per scene, so two builds are compared on the
same phone with the same scenes. Needs `adb` on PATH and one phone with the build installed and
protection running. Writes nothing to the phone.

    python tools/device_perf_capture.py --label 3.7.12 --seconds 180
    python tools/device_perf_capture.py --label 3.7.12 --scenes still,scroll --seconds 120

Output — never the repository root, always under the gitignored `runs/perf/` at the repository
root (override with --out-dir):

    runs/perf/<label>/<scene>.log           raw logcat lines captured for the scene
    runs/perf/<label>/<scene>.summary.json  numeric summary of the scene
    runs/perf/<label>/summary.json         all scenes of the run + metadata

Trust rules:
- Numbers go through an allowlisted parser (plain decimal literals only); a known segment that
  does not parse rejects the whole line (counted as malformed), it is never silently dropped.
- Since 3.7.12 the app logs the stable unknown token `?` for a sensor value the phone did not
  provide (battery current/power/voltage/temperature, Android thermal status) instead of a fabricated number.
  Those samples are recorded as unknown (null) with a per-sensor availability count, and medians
  are computed over the known samples only. Known nonzero values keep the exact pre-3.7.12 format.
  Legacy sentinels are unknown too: 0.0°C, THERMAL_STATUS_NONE (0),
  and a negative p90 (-1 = not enough samples), never measured zero/negative values.
- `RAM` is the app's heap usage (Runtime total - free), never PSS.

Standard library only. Parser unit tests: python tools/test_device_perf_capture.py
"""

import argparse
import json
import re
import statistics
import subprocess
import sys
import time
from pathlib import Path

UNKNOWN_TOKEN = "?"
PERFMETRICS_MARKER = "[PerfMetrics]"
# AppLogger places [manufacturer model (Android release)] between the marker and the message.
# Strip one leading bracketed label; legacy lines without it keep their exact parsing path.
DEVICE_PREFIX_RE = re.compile(r"^\[[^\r\n\]]*\][ \t]*")

SCENES = {
    "video": "Video on top: a video playing in the top third of a feed app",
    "typing": "Typing: a chat app with the keyboard up, typing continuously",
    "scroll": "Scrolling: steady scroll in a feed, about one swipe per second",
    "still": "Still screen: a static page, no touch",
}

# ---------------------------------------------------------------------------
# Allowlisted numeric parsers
# ---------------------------------------------------------------------------

# Plain decimal literals only: ASCII digits, no exponents, no hex, no inf/nan, no code, no whitespace.
NUMBER_RE = re.compile(r"-?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)\Z")
INT_RE = re.compile(r"-?[0-9]+\Z")


def parse_number(text):
    """Allowlisted numeric parse: a plain decimal literal, anything else raises ValueError."""
    if not isinstance(text, str) or not NUMBER_RE.match(text):
        raise ValueError("not an allowlisted number: %r" % (text,))
    return float(text)


def parse_int(text):
    """Allowlisted integer parse: plain decimal digits (optionally negative) only."""
    if not isinstance(text, str) or not INT_RE.match(text):
        raise ValueError("not an allowlisted integer: %r" % (text,))
    return int(text)


def parse_float_token(text):
    """A logged float token: a number -> (value, True), the unknown token -> (None, False)."""
    if text == UNKNOWN_TOKEN:
        return None, False
    return parse_number(text), True


def parse_int_token(text):
    """A logged int token: a number -> (value, True), the unknown token -> (None, False)."""
    if text == UNKNOWN_TOKEN:
        return None, False
    return parse_int(text), True


# ---------------------------------------------------------------------------
# PerfMetrics line parsing
# ---------------------------------------------------------------------------

CPU_RE = re.compile(r"CPU: (\S+)%\Z")
RAM_RE = re.compile(r"RAM: (\S+)MB \(Free: (\S+)MB\)\Z")
BATTERY_RE = re.compile(r"Akku: (\S+)W \((\S+)mV, (\S+)mA, (\S+)°C\)\Z")
FPS_RE = re.compile(r"FPS: (\S+)/(\S+)\Z")
LATENCY_RE = re.compile(r"Latency: (\S+)ms\Z")
SKIP_RE = re.compile(r"Mozgáskihagyás: (\S+)%\Z")
TILES_RE = re.compile(r"Csempe: (\S+)/(\S+) \(p90 (\S+)ms(?:, 1 csempe)?\)\Z")
REUSE_RE = re.compile(r"Csempe-újra: (\S+)%\Z")
THERMAL_RE = re.compile(r"Termál: (\S+)\Z")
STAGES_RE = re.compile(r"Szakasz p50/p90 ms: (.*)\Z")
STAGE_ITEM_RE = re.compile(r"([^\s]+) ([^\s/]+)/([^\s/]+)\Z")
STAGE_MISSING_RE = re.compile(r"([^\s]+) -\Z")
SCHEDULER_RE = re.compile(r"Rács: (.*)\Z")

# A segment starting with one of these prefixes is a known segment: if its regex does not
# match, the line is malformed (rejected), not partially parsed.
KNOWN_PREFIXES = (
    "CPU:", "RAM:", "Akku:", "FPS:", "Latency:", "Mozgáskihagyás:",
    "Csempe-újra:", "Csempe:", "Termál:", "Szakasz", "Rács:",
)

# Numeric fields summarized with a median over the known samples, and the availability flag
# that says whether the phone actually provided the value.
MEDIAN_FIELDS = (
    ("cpu_percent", "cpu_available"),
    ("heap_used_mb", "heap_available"),
    ("ram_free_mb", "ram_free_available"),
    ("battery_watts", "battery_power_available"),
    ("battery_voltage_mv", "battery_voltage_available"),
    ("battery_current_ma", "battery_current_available"),
    ("battery_temp_c", "battery_temp_available"),
    ("fps", "fps_available"),
    ("latency_ms", "latency_available"),
    ("skip_ratio_percent", "skip_ratio_available"),
    ("latency_p90_ms", "latency_p90_available"),
    ("thermal_status", "thermal_status_available"),
    ("tile_reuse_percent", "tile_reuse_available"),
)


def new_sample():
    """One parsed PerfMetrics line; every value None + available False until parsed."""
    sample = {"power_save": False, "tiles_used": None, "tiles_allowed": None,
              "fps_target": None, "scheduler": None, "stages": {}}
    for field, available in MEDIAN_FIELDS:
        sample[field] = None
        sample[available] = False
    return sample


def _parse_stage_list(sample, text):
    """`Másol 2.1/3.4, Pakol0 4.0/5.2, UI -` -> sample["stages"]; `-` means no samples yet."""
    for item in text.split(", "):
        item = item.strip()
        if not item:
            continue
        m = STAGE_ITEM_RE.match(item)
        if m:
            name = m.group(1)
            p50, p50_ok = parse_float_token(m.group(2))
            p90, p90_ok = parse_float_token(m.group(3))
            sample["stages"][name] = {
                "p50": p50 if p50_ok else None,
                "p90": p90 if p90_ok else None,
            }
            continue
        m = STAGE_MISSING_RE.match(item)
        if m:
            sample["stages"][m.group(1)] = {"p50": None, "p90": None}
            continue
        raise ValueError("malformed stage item: %r" % (item,))


def _parse_segment(sample, segment):
    """Parse one ` | `-separated segment. Returns True when the segment was recognized."""
    m = CPU_RE.match(segment)
    if m:
        sample["cpu_percent"], sample["cpu_available"] = parse_float_token(m.group(1))
        return True
    m = RAM_RE.match(segment)
    if m:
        # Heap RAM used by the app (Runtime total - free). Never PSS.
        sample["heap_used_mb"], sample["heap_available"] = parse_float_token(m.group(1))
        sample["ram_free_mb"], sample["ram_free_available"] = parse_int_token(m.group(2))
        return True
    m = BATTERY_RE.match(segment)
    if m:
        sample["battery_watts"], sample["battery_power_available"] = parse_float_token(m.group(1))
        sample["battery_voltage_mv"], sample["battery_voltage_available"] = parse_int_token(m.group(2))
        sample["battery_current_ma"], sample["battery_current_available"] = parse_int_token(m.group(3))
        temp, temp_ok = parse_float_token(m.group(4))
        # The pre-3.7.12 collector used 0.0 as its missing-temperature sentinel.
        if temp_ok and temp == 0:
            temp, temp_ok = None, False
        sample["battery_temp_c"], sample["battery_temp_available"] = temp, temp_ok
        return True
    m = FPS_RE.match(segment)
    if m:
        sample["fps"], sample["fps_available"] = parse_float_token(m.group(1))
        sample["fps_target"], _ = parse_int_token(m.group(2))
        return True
    m = LATENCY_RE.match(segment)
    if m:
        sample["latency_ms"], sample["latency_available"] = parse_float_token(m.group(1))
        return True
    m = SKIP_RE.match(segment)
    if m:
        sample["skip_ratio_percent"], sample["skip_ratio_available"] = parse_float_token(m.group(1))
        return True
    m = REUSE_RE.match(segment)
    if m:
        sample["tile_reuse_percent"], sample["tile_reuse_available"] = parse_int_token(m.group(1))
        return True
    m = TILES_RE.match(segment)
    if m:
        sample["tiles_used"], _ = parse_int_token(m.group(1))
        sample["tiles_allowed"], _ = parse_int_token(m.group(2))
        p90, p90_ok = parse_int_token(m.group(3))
        # -1 means "not enough samples yet", not a measured negative latency.
        if p90_ok and p90 < 0:
            p90, p90_ok = None, False
        sample["latency_p90_ms"], sample["latency_p90_available"] = p90, p90_ok
        return True
    m = THERMAL_RE.match(segment)
    if m:
        status, status_ok = parse_int_token(m.group(1))
        # PowerManager.THERMAL_STATUS_NONE = 0: unavailable, not a real thermal level.
        if status_ok and status == 0:
            status, status_ok = None, False
        sample["thermal_status"], sample["thermal_status_available"] = status, status_ok
        return True
    m = STAGES_RE.match(segment)
    if m:
        _parse_stage_list(sample, m.group(1))
        return True
    m = SCHEDULER_RE.match(segment)
    if m:
        sample["scheduler"] = m.group(1)
        return True
    return False


def parse_perfmetrics_line(line):
    """One logcat line -> a sample dict, or None when the line is not a PerfMetrics line.

    Raises ValueError when the line carries the PerfMetrics marker but a known segment is
    malformed: a trustworthy capture rejects the line instead of silently dropping a value.
    Unrecognized segments (appended by newer app versions) are ignored.
    """
    idx = line.rfind(PERFMETRICS_MARKER)
    if idx < 0:
        return None
    message = line[idx + len(PERFMETRICS_MARKER):].strip()
    device_prefix = DEVICE_PREFIX_RE.match(message)
    if device_prefix:
        message = message[device_prefix.end():].strip()
    if not message:
        raise ValueError("empty PerfMetrics message")
    sample = new_sample()
    for segment in message.split(" | "):
        segment = segment.strip()
        if not segment:
            continue
        if segment == "Takarékos":
            sample["power_save"] = True
            continue
        if _parse_segment(sample, segment):
            continue
        if any(segment.startswith(prefix) for prefix in KNOWN_PREFIXES):
            raise ValueError("malformed known segment: %r" % (segment,))
        # Unknown segment from a newer app version: ignored, the rest still parses.
    return sample


def parse_lines(lines, tail=None):
    """Parse raw logcat lines -> (samples, malformed_count, perf_line_count).

    With [tail], only the last [tail] PerfMetrics lines are parsed (the written procedure
    takes the last 12 lines = 2 minutes at one line per 10 s).
    """
    perf_lines = [l for l in lines if PERFMETRICS_MARKER in l]
    if tail is not None and tail > 0:
        perf_lines = perf_lines[-tail:]
    samples = []
    malformed = 0
    for line in perf_lines:
        try:
            sample = parse_perfmetrics_line(line)
        except ValueError:
            malformed += 1
            continue
        if sample is not None:
            samples.append(sample)
    return samples, malformed, len(perf_lines)


# ---------------------------------------------------------------------------
# Numeric summary
# ---------------------------------------------------------------------------

def _median(values):
    values = [v for v in values if v is not None]
    return statistics.median(values) if values else None


def summarize(samples, malformed_count=0, perf_line_count=None):
    """Numeric summary over parsed samples: medians over known values only, plus per-sensor
    availability counts (known vs unknown) and per-stage p50/p90 medians."""
    summary = {
        "samples": len(samples),
        "perf_lines": perf_line_count if perf_line_count is not None else len(samples) + malformed_count,
        "malformed_lines": malformed_count,
        "medians": {},
        "availability": {},
        "stages": {},
    }
    for field, available in MEDIAN_FIELDS:
        summary["medians"][field] = _median([s[field] for s in samples])
        known = sum(1 for s in samples if s[available])
        summary["availability"][field] = {"known": known, "unknown": len(samples) - known}
    stage_names = []
    for s in samples:
        for name in s["stages"]:
            if name not in stage_names:
                stage_names.append(name)
    for name in stage_names:
        p50s = [s["stages"][name]["p50"] for s in samples if name in s["stages"]]
        p90s = [s["stages"][name]["p90"] for s in samples if name in s["stages"]]
        summary["stages"][name] = {
            "p50_median": _median(p50s),
            "p90_median": _median(p90s),
            "samples_with_value": sum(1 for v in p50s if v is not None),
        }
    summary["power_save_samples"] = sum(1 for s in samples if s["power_save"])
    return summary


# ---------------------------------------------------------------------------
# Output paths (always under runs/perf/, never the repository root)
# ---------------------------------------------------------------------------

SAFE_CHARS_RE = re.compile(r"[^A-Za-z0-9._-]+")
MAX_COMPONENT_LEN = 64


def sanitize_component(raw, fallback="unnamed"):
    """One safe path component under runs/perf/: allowlist [A-Za-z0-9._-], no path separators,
    no `..` runs, no leading/trailing dots, bounded length. `3.7.12` survives unchanged."""
    text = str(raw).replace("/", "_").replace("\\", "_").replace("\x00", "_")
    text = SAFE_CHARS_RE.sub("_", text)
    text = re.sub(r"\.{2,}", ".", text)
    text = text.strip("._-")
    if not text:
        text = fallback
    return text[:MAX_COMPONENT_LEN]


def default_out_root():
    """<repository root>/runs/perf (gitignored); the tool lives in <root>/SafeFrame-Android/tools."""
    return Path(__file__).resolve().parents[2] / "runs" / "perf"


def scene_paths(out_root, label, scene):
    """(label_dir, raw_log_path, summary_path) for one scene, all under [out_root]."""
    label_dir = Path(out_root) / sanitize_component(label, "unnamed-label")
    scene_name = sanitize_component(scene, "unnamed-scene")
    return label_dir, label_dir / (scene_name + ".log"), label_dir / (scene_name + ".summary.json")


def write_scene_outputs(out_root, label, scene, raw_text, summary):
    """Write the raw log and the numeric summary of one scene under runs/perf/<label>/."""
    label_dir, log_path, summary_path = scene_paths(out_root, label, scene)
    label_dir.mkdir(parents=True, exist_ok=True)
    log_path.write_text(raw_text, encoding="utf-8")
    summary_path.write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return log_path, summary_path


def write_run_summary(out_root, label, scenes_summaries, extra=None):
    """Write runs/perf/<label>/summary.json combining every scene of the run."""
    label_dir = Path(out_root) / sanitize_component(label, "unnamed-label")
    label_dir.mkdir(parents=True, exist_ok=True)
    payload = {"label": str(label), "scenes": scenes_summaries}
    if extra:
        payload.update(extra)
    path = label_dir / "summary.json"
    path.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return path


# ---------------------------------------------------------------------------
# Capture
# ---------------------------------------------------------------------------

def adb(*args, **kw):
    return subprocess.run(["adb", *args], check=True, **kw)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--label", required=True, help="build label, e.g. 3.7.12 (sanitized for the path)")
    ap.add_argument("--seconds", type=int, default=180, help="capture time per scene (default 180)")
    ap.add_argument("--scenes", default="video,typing,scroll,still")
    ap.add_argument("--tail-lines", type=int, default=12,
                    help="PerfMetrics lines per scene used for the summary (default 12 = 2 min)")
    ap.add_argument("--out-dir", default=None,
                    help="output root (default: <repository root>/runs/perf, gitignored)")
    args = ap.parse_args()

    out_root = Path(args.out_dir) if args.out_dir else default_out_root()

    try:
        devices = adb("devices", capture_output=True, text=True).stdout.strip().splitlines()[1:]
    except (OSError, subprocess.CalledProcessError):
        sys.exit("adb not found or not working")
    if not any(d.strip().endswith("device") for d in devices):
        sys.exit("no adb device connected")

    scenes_summaries = {}
    for scene in args.scenes.split(","):
        scene = scene.strip()
        if not scene:
            continue
        input(f"\n[{scene}] {SCENES.get(scene, scene)}\nStart the scene on the phone, then press Enter... ")
        adb("logcat", "-c")
        label_dir, log_path, _ = scene_paths(out_root, args.label, scene)
        label_dir.mkdir(parents=True, exist_ok=True)
        with open(log_path, "w", encoding="utf-8") as f:
            proc = subprocess.Popen(["adb", "logcat", "-s", "PerfMetrics:I"],
                                    stdout=f, stderr=subprocess.DEVNULL)
            try:
                time.sleep(args.seconds)
            finally:
                # Do not read a live file or leave adb behind after a prompt/KeyboardInterrupt.
                if proc.poll() is None:
                    proc.terminate()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
        raw_text = log_path.read_text(encoding="utf-8", errors="replace")
        samples, malformed, perf_lines = parse_lines(raw_text.splitlines(), tail=args.tail_lines)
        summary = summarize(samples, malformed, perf_lines)
        scenes_summaries[scene] = summary
        _, summary_path = write_scene_outputs(out_root, args.label, scene, raw_text, summary)

        cells = []
        for name, stage in summary["stages"].items():
            p50 = stage["p50_median"]
            p90 = stage["p90_median"]
            if p50 is not None or p90 is not None:
                p50_cell = f"{p50:.1f}" if p50 is not None else "-"
                p90_cell = f"{p90:.1f}" if p90 is not None else "-"
                cells.append(f"{name} {p50_cell}/{p90_cell}")
        lat = summary["medians"]["latency_ms"]
        lat_cell = f"Latency {lat:.1f}" if lat is not None else "Latency -"
        print(f"{scene:<7} | {lat_cell} | " + ", ".join(cells))
        unknown = [f"{field} {a['unknown']}/{summary['samples']}"
                   for field, a in summary["availability"].items()
                   if a["unknown"] and a["known"] == 0]
        if unknown:
            print(f"        fields with no known sample (unavailable or not reported): {', '.join(unknown)}")
        if malformed:
            print(f"        malformed PerfMetrics lines rejected: {malformed}")
        print(f"        raw log: {log_path}\n        summary: {summary_path}")

    run_summary_path = write_run_summary(
        out_root, args.label, scenes_summaries,
        extra={"tail_lines": args.tail_lines, "seconds_per_scene": args.seconds},
    )
    print(f"\nRun summary: {run_summary_path}")
    print("Medians are computed over known values only; `?`-logged sensors count as unknown, "
          "never as 0. RAM is heap usage, not PSS.")


if __name__ == "__main__":
    main()
