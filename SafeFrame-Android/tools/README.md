# Android Helper Tools (`SafeFrame-Android/tools/`)

Small developer utilities used only when building or manually testing the Android app:

| File | What it does |
| :--- | :--- |
| `fake_tiktok_scroll_test.html` | A fake TikTok-style vertical video feed web page you can open in a phone browser to test SafeFrame's screen capture and black mask plates while scrolling, without opening real TikTok. |
| `convert_svg_to_android_vector.py` | Converts `.svg` icon files into Android XML vector drawables (`res/drawable/`). |
| `device_perf_capture.py` | Captures the `[METRIC] [PerfMetrics]` lines per benchmark scene over adb and writes the raw log plus a numeric JSON summary per scene under the gitignored `runs/perf/<label>/` at the repository root (never the repo root itself). Parses CPU, heap RAM (never PSS), battery voltage/current/power/temperature, Android thermal status and per-stage p50/p90; a sensor the phone did not provide is logged by the app as `?` and counted as unknown, never as 0. Standard library only. Usage: `python3 tools/device_perf_capture.py --label 3.7.12 --seconds 180` (see docs/PERFORMANCE_BENCHMARK_GUIDE.md). |
| `test_device_perf_capture.py` | Unit tests for the capture tool's parser (known-value lines, `?`-unknown sensors, malformed lines, path sanitization, summary medians/availability). Run: `python3 tools/test_device_perf_capture.py`. |
