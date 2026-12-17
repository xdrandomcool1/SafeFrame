#!/usr/bin/env bash
# Emulator smoke + device checks for the SafeFrame Android app (run by android-emulator.yml from
# SafeFrame-Android/). Never fails early: every step is recorded, the result is summed up at the end.
set -u
OUT="${OUT:-$RUNNER_TEMP/emulator-out}"
mkdir -p "$OUT"
PKG=com.childsafety.engine
fail=0

adb wait-for-device
adb shell getprop ro.build.version.release | sed 's/^/Android /' | tee "$OUT/device.txt"
adb shell getprop ro.product.cpu.abi | tee -a "$OUT/device.txt"
adb shell wm size | tee -a "$OUT/device.txt"

APK=$(ls app/build/outputs/apk/debug/*.apk | head -1)
echo "Installing $APK"
adb install -r -g "$APK" || { echo "INSTALL FAILED"; fail=1; }
adb logcat -c
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow

# 1. Cold start: the app must come up and stay up.
adb shell am start -W -n "$PKG/.MainActivity" | tee "$OUT/start.txt"
sleep 10
adb exec-out screencap -p > "$OUT/01-launch.png"
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/01-ui.xml" >/dev/null
if adb shell pidof "$PKG" >/dev/null; then echo "APP RUNNING after cold start"; else echo "APP NOT RUNNING after cold start"; fail=1; fi

# 2. Device tests: overlay plates really reach the screen; ONNX Runtime timings on this emulator.
./gradlew --no-daemon -Dorg.gradle.java.home="$JAVA_HOME" -x :app:buildRustHost \
  :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.childsafety.engine.OverlayPlateRenderTest,com.childsafety.engine.OrtEpBenchTest \
  2>&1 | tail -40 | tee "$OUT/connected.txt"
grep -q "BUILD SUCCESSFUL" "$OUT/connected.txt" || fail=1

adb logcat -d > "$OUT/logcat-full.txt"
grep -E "FATAL|AndroidRuntime|libc  |DEBUG   :|OverlayPlateRenderTest|OrtEpBench|\[METRIC\]|SafeFrame" "$OUT/logcat-full.txt" > "$OUT/logcat-relevant.txt" || true
if grep -qE "FATAL EXCEPTION|Fatal signal" "$OUT/logcat-full.txt"; then echo "CRASH IN LOGCAT"; fail=1; fi

{
  echo "### Emulator run"
  echo '```'; cat "$OUT/device.txt"; echo '```'
  echo "Result: $([ $fail -eq 0 ] && echo PASS || echo FAIL)"
  echo '```'; grep -E "OverlayPlateRenderTest|OrtEpBench|FATAL|Fatal signal" "$OUT/logcat-relevant.txt" | tail -40; echo '```'
} >> "$GITHUB_STEP_SUMMARY"
exit $fail
