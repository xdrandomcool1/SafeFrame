#!/usr/bin/env python3
"""Unit tests for tools/device_perf_capture.py (standard library only).

Run from SafeFrame-Android:  python3 tools/test_device_perf_capture.py
or:                          python3 -m unittest tools.test_device_perf_capture -v

The unknown token `?` tested here is the exact token the app logs since 3.7.12
(PerformanceMonitor.batterySegment / thermalSegment in
app/ai/performance/FpsLatencyAndBatteryMonitor.kt): a sensor value the phone did not
provide, never a fabricated number. Known-value fixtures keep the pre-3.7.12 line format.
"""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import device_perf_capture as dpc

LOGCAT_PREFIX = "01-02 03:04:05.678  1234  5678 I PerfMetrics: [03:04:05.678] [METRIC] [PerfMetrics] "

# --- Parser fixtures: [METRIC] [PerfMetrics] message bodies ---------------------------------
# Device-label-free bodies cover legacy parsing; LineParsingTest also covers the exact full
# logger line with its [manufacturer model (Android release)] prefix.

# Current format, every sensor known (pre- and post-3.7.12 known-value lines look like this).
FIXTURE_KNOWN = (
    "CPU: 12.3% | RAM: 45.6MB (Free: 1234MB) | Akku: 1.23W (3850mV, 420mA, 32.5°C) | "
    "FPS: 10.0/10 | Latency: 35.2ms | Mozgáskihagyás: 12.3% | Csempe: 2/11 (p90 45ms) | "
    "Termál: 2 | Csempe-újra: 31% | "
    "Szakasz p50/p90 ms: Másol 2.1/3.4, Pakol0 4.0/5.2, Pakol1 3.9/5.0, ORT0 30.2/41.0, "
    "ORT1 31.0/42.3, Utó 0.4/0.9, Overlay 0.3/0.6, UI 1.1/2.0 | Rács: keres, forró 0, kör 200ms"
)

# Legacy format (before stage timing / scheduler segments existed), battery saver on, one tile.
FIXTURE_LEGACY = (
    "CPU: 8.0% | RAM: 40.0MB (Free: 2000MB) | Akku: 0.38W (3700mV, 380mA, 30.0°C) | "
    "FPS: 5.0/5 | Latency: 50.0ms | Mozgáskihagyás: 0.0% | Csempe: 1/1 (p90 60ms, 1 csempe) | "
    "Termál: 1 | Takarékos"
)

# 3.7.12+: no current shunt (emulator) and no Android thermal status -> `?` unknown tokens.
FIXTURE_UNKNOWN_SENSORS = (
    "CPU: 12.3% | RAM: 45.6MB (Free: 1234MB) | Akku: ?W (3850mV, ?mA, 32.5°C) | "
    "FPS: 10.0/10 | Latency: 35.2ms | Mozgáskihagyás: 12.3% | Csempe: 2/11 (p90 45ms) | "
    "Termál: ? | Csempe-újra: 31% | "
    "Szakasz p50/p90 ms: Másol 2.1/3.4, Pakol0 4.0/5.2, Pakol1 -, ORT0 30.2/41.0, "
    "ORT1 -, Utó 0.4/0.9, Overlay 0.3/0.6, UI - | Rács: ki"
)

# 3.7.12+: no battery broadcast at all -> every battery value unknown.
FIXTURE_ALL_UNKNOWN_BATTERY = (
    "CPU: 1.0% | RAM: 10.0MB (Free: 500MB) | Akku: ?W (?mV, ?mA, ?°C) | "
    "FPS: 4.0/4 | Latency: 40.0ms | Mozgáskihagyás: 50.0% | Csempe: 2/11 (p90 -1ms) | "
    "Termál: ? | Csempe-újra: 0%"
)

# Malformed lines: a known segment that does not parse must reject the whole line.
FIXTURES_MALFORMED = [
    "CPU: abc% | RAM: 45.6MB (Free: 1234MB)",                       # non-numeric CPU
    "CPU: 12.3 | RAM: 45.6MB (Free: 1234MB)",                        # missing %
    "Akku: 1.23W (3850mV, 420mA)",                                   # truncated battery segment
    "Akku: 1.23W (3850mV, 420.5mA, 32.5°C)",                         # fractional mA (app logs ints)
    "Latency: 35.2ms | Csempe: 2/11 (p90 45ms",                      # unterminated tiles segment
    "Szakasz p50/p90 ms: Másol 2.1, UI -",                           # stage item without p90
    "Termál: warm",                                                  # non-numeric thermal status
    "",                                                              # empty message
]


class AllowlistedNumberParserTest(unittest.TestCase):
    def test_accepts_plain_decimals(self):
        self.assertEqual(12.5, dpc.parse_number("12.5"))
        self.assertEqual(-3.0, dpc.parse_number("-3"))
        self.assertEqual(0.5, dpc.parse_number(".5"))
        self.assertEqual(0, dpc.parse_int("0"))
        self.assertEqual(-1, dpc.parse_int("-1"))

    def test_rejects_anything_not_a_plain_decimal(self):
        for bad in ("1e3", "nan", "NaN", "inf", "-inf", "0x10", "12;ls", "", " 12", "12 ",
                    "1,5", "１２", "1.2.3", "--1", "+1", "12%"):
            with self.assertRaises(ValueError, msg=bad):
                dpc.parse_number(bad)
        for bad in ("1.5", "1e3", "０", "", " 1", "1 "):
            with self.assertRaises(ValueError, msg=bad):
                dpc.parse_int(bad)

    def test_unknown_token_is_not_a_number(self):
        self.assertEqual((None, False), dpc.parse_float_token(dpc.UNKNOWN_TOKEN))
        self.assertEqual((None, False), dpc.parse_int_token(dpc.UNKNOWN_TOKEN))
        self.assertEqual((1.5, True), dpc.parse_float_token("1.5"))
        self.assertEqual((420, True), dpc.parse_int_token("420"))


class LineParsingTest(unittest.TestCase):
    def test_known_value_line_parses_every_field(self):
        sample = dpc.parse_perfmetrics_line(LOGCAT_PREFIX + FIXTURE_KNOWN)
        self.assertIsNotNone(sample)
        self.assertEqual(12.3, sample["cpu_percent"])
        self.assertEqual(45.6, sample["heap_used_mb"])       # heap RAM, never PSS
        self.assertEqual(1234, sample["ram_free_mb"])
        self.assertEqual(1.23, sample["battery_watts"])
        self.assertEqual(3850, sample["battery_voltage_mv"])
        self.assertEqual(420, sample["battery_current_ma"])
        self.assertEqual(32.5, sample["battery_temp_c"])
        self.assertEqual(10.0, sample["fps"])
        self.assertEqual(10, sample["fps_target"])
        self.assertEqual(35.2, sample["latency_ms"])
        self.assertEqual(12.3, sample["skip_ratio_percent"])
        self.assertEqual(2, sample["tiles_used"])
        self.assertEqual(11, sample["tiles_allowed"])
        self.assertEqual(45, sample["latency_p90_ms"])
        self.assertEqual(2, sample["thermal_status"])
        self.assertTrue(sample["thermal_status_available"])
        self.assertEqual(31, sample["tile_reuse_percent"])
        self.assertFalse(sample["power_save"])
        self.assertEqual("keres, forró 0, kör 200ms", sample["scheduler"])
        self.assertEqual(2.1, sample["stages"]["Másol"]["p50"])
        self.assertEqual(3.4, sample["stages"]["Másol"]["p90"])
        self.assertEqual(41.0, sample["stages"]["ORT0"]["p90"])
        for field, available in dpc.MEDIAN_FIELDS:
            self.assertTrue(sample[available], field)

    def test_exact_device_label_prefix_is_stripped_before_cpu_parse(self):
        line = LOGCAT_PREFIX + "[Xiaomi 2511FPC34G (Android 16)] " + FIXTURE_KNOWN
        sample = dpc.parse_perfmetrics_line(line)
        self.assertEqual(12.3, sample["cpu_percent"])
        self.assertTrue(sample["cpu_available"])
        self.assertEqual(45.6, sample["heap_used_mb"])
        self.assertEqual(1.23, sample["battery_watts"])
        self.assertEqual(41.0, sample["stages"]["ORT0"]["p90"])

    def test_device_label_does_not_hide_a_malformed_cpu_segment(self):
        line = LOGCAT_PREFIX + "[Xiaomi 2511FPC34G (Android 16)] CPU: abc% | RAM: 45.6MB (Free: 1234MB)"
        with self.assertRaises(ValueError):
            dpc.parse_perfmetrics_line(line)

    def test_legacy_line_without_new_segments_still_parses(self):
        sample = dpc.parse_perfmetrics_line(LOGCAT_PREFIX + FIXTURE_LEGACY)
        self.assertEqual(0.38, sample["battery_watts"])
        self.assertEqual(380, sample["battery_current_ma"])
        self.assertEqual(1, sample["tiles_allowed"])
        self.assertEqual(60, sample["latency_p90_ms"])
        self.assertTrue(sample["power_save"])
        self.assertEqual({}, sample["stages"])
        self.assertIsNone(sample["scheduler"])
        self.assertIsNone(sample["tile_reuse_percent"])

    def test_missing_sensors_parse_as_unknown_not_zero(self):
        sample = dpc.parse_perfmetrics_line(LOGCAT_PREFIX + FIXTURE_UNKNOWN_SENSORS)
        self.assertIsNone(sample["battery_watts"])
        self.assertFalse(sample["battery_power_available"])
        self.assertIsNone(sample["battery_current_ma"])
        self.assertFalse(sample["battery_current_available"])
        self.assertIsNone(sample["thermal_status"])
        self.assertFalse(sample["thermal_status_available"])
        # ...while the sensors the phone did provide still parse:
        self.assertEqual(3850, sample["battery_voltage_mv"])
        self.assertTrue(sample["battery_voltage_available"])
        self.assertEqual(32.5, sample["battery_temp_c"])
        self.assertEqual(12.3, sample["cpu_percent"])
        # stages with `-` (too few samples) are unknown, not 0:
        self.assertIsNone(sample["stages"]["Pakol1"]["p50"])
        self.assertIsNone(sample["stages"]["UI"]["p90"])
        self.assertEqual(2.1, sample["stages"]["Másol"]["p50"])

    def test_all_unknown_battery_line(self):
        sample = dpc.parse_perfmetrics_line(LOGCAT_PREFIX + FIXTURE_ALL_UNKNOWN_BATTERY)
        for field, available in (
            ("battery_watts", "battery_power_available"),
            ("battery_voltage_mv", "battery_voltage_available"),
            ("battery_current_ma", "battery_current_available"),
            ("battery_temp_c", "battery_temp_available"),
            ("thermal_status", "thermal_status_available"),
        ):
            self.assertIsNone(sample[field], field)
            self.assertFalse(sample[available], available)
        self.assertIsNone(sample["latency_p90_ms"])  # -1 = not enough samples, not a measurement
        self.assertFalse(sample["latency_p90_available"])

    def test_legacy_zero_and_negative_sentinels_are_unknown(self):
        sample = dpc.parse_perfmetrics_line(LOGCAT_PREFIX +
            "Akku: 0.0W (3700mV, 100mA, 0.0°C) | Csempe: 2/11 (p90 -1ms) | Termál: 0")
        self.assertIsNone(sample["battery_temp_c"])
        self.assertFalse(sample["battery_temp_available"])
        self.assertIsNone(sample["latency_p90_ms"])
        self.assertFalse(sample["latency_p90_available"])
        self.assertIsNone(sample["thermal_status"])
        self.assertFalse(sample["thermal_status_available"])

    def test_malformed_lines_are_rejected(self):
        for fixture in FIXTURES_MALFORMED:
            with self.assertRaises(ValueError, msg=fixture):
                dpc.parse_perfmetrics_line(LOGCAT_PREFIX + fixture)

    def test_non_perfmetrics_lines_are_ignored(self):
        self.assertIsNone(dpc.parse_perfmetrics_line("01-02 03:04:05.678 1234 5678 I OtherTag: hello"))
        self.assertIsNone(dpc.parse_perfmetrics_line(""))
        self.assertIsNone(dpc.parse_perfmetrics_line("no marker here"))

    def test_unknown_future_segments_are_ignored(self):
        sample = dpc.parse_perfmetrics_line(LOGCAT_PREFIX + "CPU: 1.0% | FutureSegment: 42")
        self.assertEqual(1.0, sample["cpu_percent"])

    def test_parse_lines_tail_and_malformed_count(self):
        lines = [LOGCAT_PREFIX + FIXTURE_KNOWN] * 15
        lines.insert(14, LOGCAT_PREFIX + "CPU: abc%")  # inside the last-12 window
        lines.append("unrelated log line")
        samples, malformed, perf_lines = dpc.parse_lines(lines, tail=12)
        self.assertEqual(12, perf_lines)
        self.assertEqual(1, malformed)
        self.assertEqual(11, len(samples))
        samples_all, malformed_all, total_all = dpc.parse_lines(lines)
        self.assertEqual(16, total_all)
        self.assertEqual(1, malformed_all)
        self.assertEqual(15, len(samples_all))


class SummaryTest(unittest.TestCase):
    def _samples(self):
        # A: everything known. B: known, different watts/current, UI stage without samples.
        # C: current/power/thermal unknown (`?`), voltage and Másol still known.
        line_b = (FIXTURE_KNOWN
                  .replace("1.23W", "1.43W")
                  .replace("420mA", "440mA")
                  .replace("Másol 2.1/3.4", "Másol 2.3/3.6")
                  .replace("UI 1.1/2.0", "UI -"))
        return [
            dpc.parse_perfmetrics_line(LOGCAT_PREFIX + FIXTURE_KNOWN),
            dpc.parse_perfmetrics_line(LOGCAT_PREFIX + line_b),
            dpc.parse_perfmetrics_line(LOGCAT_PREFIX + FIXTURE_UNKNOWN_SENSORS),
        ]

    def test_medians_use_known_values_only(self):
        summary = dpc.summarize(self._samples(), malformed_count=1, perf_line_count=4)
        self.assertEqual(3, summary["samples"])
        self.assertEqual(1, summary["malformed_lines"])
        # watts: 1.23, 1.43 known + 1 unknown -> median over the two known values only
        self.assertAlmostEqual(1.33, summary["medians"]["battery_watts"])
        self.assertEqual(3850, summary["medians"]["battery_voltage_mv"])
        self.assertEqual(2, summary["medians"]["thermal_status"])  # [2, 2] known + 1 unknown
        # Másol p50: 2.1, 2.3, 2.1 (all three known) -> 2.1
        self.assertAlmostEqual(2.1, summary["stages"]["Másol"]["p50_median"])
        self.assertEqual(3, summary["stages"]["Másol"]["samples_with_value"])
        # UI p50: 1.1 known, then two `-` -> median over the one known value
        self.assertAlmostEqual(1.1, summary["stages"]["UI"]["p50_median"])
        self.assertEqual(1, summary["stages"]["UI"]["samples_with_value"])

    def test_availability_counts_unknown_samples(self):
        summary = dpc.summarize(self._samples())
        self.assertEqual({"known": 2, "unknown": 1}, summary["availability"]["battery_current_ma"])
        self.assertEqual({"known": 2, "unknown": 1}, summary["availability"]["battery_watts"])
        self.assertEqual({"known": 2, "unknown": 1}, summary["availability"]["thermal_status"])
        self.assertEqual({"known": 3, "unknown": 0}, summary["availability"]["battery_voltage_mv"])
        self.assertEqual({"known": 3, "unknown": 0}, summary["availability"]["cpu_percent"])

    def test_empty_summary_is_honest(self):
        summary = dpc.summarize([])
        self.assertEqual(0, summary["samples"])
        self.assertIsNone(summary["medians"]["cpu_percent"])
        self.assertEqual({"known": 0, "unknown": 0}, summary["availability"]["battery_watts"])


class SanitizationTest(unittest.TestCase):
    def test_label_with_dots_survives(self):
        self.assertEqual("3.7.12", dpc.sanitize_component("3.7.12"))
        self.assertEqual("3.7.12-rc1", dpc.sanitize_component("3.7.12-rc1"))

    def test_path_traversal_and_separators_are_neutralized(self):
        self.assertEqual("etc_passwd", dpc.sanitize_component("../../etc/passwd"))
        self.assertEqual("a_b_c", dpc.sanitize_component("a/b\\c"))
        self.assertEqual("unnamed", dpc.sanitize_component(".."))
        self.assertEqual("hidden", dpc.sanitize_component(".hidden"))
        self.assertNotIn("..", dpc.sanitize_component("a..b"))

    def test_empty_and_hostile_input_fall_back(self):
        self.assertEqual("unnamed", dpc.sanitize_component(""))
        self.assertEqual("unnamed", dpc.sanitize_component("   "))
        self.assertEqual("unnamed", dpc.sanitize_component("é" * 40))
        self.assertEqual("unnamed", dpc.sanitize_component("\x00"))

    def test_length_is_bounded(self):
        self.assertEqual(64, len(dpc.sanitize_component("a" * 200)))

    def test_scene_paths_stay_under_out_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            label_dir, log_path, summary_path = dpc.scene_paths(tmp, "../../evil", "still")
            self.assertEqual(Path(tmp) / "evil", label_dir)
            self.assertTrue(str(log_path).startswith(str(Path(tmp) / "evil")))
            self.assertTrue(str(summary_path).startswith(str(Path(tmp) / "evil")))
            self.assertEqual("still.log", log_path.name)
            self.assertEqual("still.summary.json", summary_path.name)


class OutputWritingTest(unittest.TestCase):
    def test_raw_log_and_numeric_summary_under_runs_perf(self):
        with tempfile.TemporaryDirectory() as tmp:
            raw = LOGCAT_PREFIX + FIXTURE_KNOWN + "\n" + LOGCAT_PREFIX + FIXTURE_UNKNOWN_SENSORS + "\n"
            samples, malformed, perf_lines = dpc.parse_lines(raw.splitlines())
            summary = dpc.summarize(samples, malformed, perf_lines)
            log_path, summary_path = dpc.write_scene_outputs(tmp, "3.7.12", "still", raw, summary)
            self.assertEqual(Path(tmp) / "3.7.12" / "still.log", log_path)
            self.assertEqual(Path(tmp) / "3.7.12" / "still.summary.json", summary_path)
            self.assertEqual(raw, log_path.read_text(encoding="utf-8"))
            data = json.loads(summary_path.read_text(encoding="utf-8"))
            self.assertEqual(2, data["samples"])
            self.assertIn("medians", data)
            self.assertIn("availability", data)
            run_path = dpc.write_run_summary(tmp, "3.7.12", {"still": summary})
            self.assertEqual(Path(tmp) / "3.7.12" / "summary.json", run_path)
            run_data = json.loads(run_path.read_text(encoding="utf-8"))
            self.assertIn("still", run_data["scenes"])
            # never a repository-root perf_*.txt:
            self.assertEqual([], list(Path(tmp).glob("perf_*.txt")))

    def test_default_out_root_is_the_gitignored_runs_perf(self):
        root = dpc.default_out_root()
        self.assertEqual("perf", root.name)
        self.assertEqual("runs", root.parent.name)


if __name__ == "__main__":
    unittest.main()
