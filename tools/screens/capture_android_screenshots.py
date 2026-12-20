#!/usr/bin/env python3
"""Capture the 4.0.2 Android parent UX in demo mode on an adb device/emulator.

The debug APK is required for `--ez sf_demo true`. The script walks the three-tab IA
(Ma · Térkép · Beállítások), the Settings → Szabályok pages, and the legacy/SOS2 deep links.
PNGs go to the directory given as the first argument. Demo data only; no real family is contacted.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.childsafety.engine"
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "screens")
OUT.mkdir(parents=True, exist_ok=True)


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True)


def shot(name):
    png = adb("exec-out", "screencap", "-p").stdout
    (OUT / f"{name}.png").write_bytes(png)
    print("saved", name, len(png))


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
    xml = adb("shell", "cat", "/sdcard/ui.xml").stdout.decode("utf-8", "replace")
    xml = xml[xml.find("<?xml"):] if "<?xml" in xml else xml
    try:
        return list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return []


def tap(label, contains=False):
    for n in nodes():
        for attr in ("content-desc", "text"):
            value = n.get(attr) or ""
            if value == label or (contains and label.lower() in value.lower()):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                time.sleep(2.5)
                return True
    print("not found:", label)
    return False


def tap_scrolling(label, contains=False, attempts=3):
    for _ in range(attempts):
        if tap(label, contains):
            return True
        scroll()
    return False


def scroll(times=1):
    for _ in range(times):
        adb("shell", "input", "swipe", "540", "1700", "540", "600", "400")
        time.sleep(1.5)


def back():
    adb("shell", "input", "keyevent", "4")
    time.sleep(2)


def launch(destination=None):
    adb("shell", "am", "force-stop", PKG)
    args = ["shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--ez", "sf_demo", "true"]
    if destination:
        args += ["--es", "sf_dest", destination]
    adb(*args)
    time.sleep(9)


adb("shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS", check=False)
launch()

# Ma: attention items, one day hero, recent signals and compact actions.
shot("01-ma")
scroll(); shot("02-ma-2")
scroll(); shot("03-ma-3")
scroll(2); shot("04-ma-4")

if tap_scrolling("Bence 25 percet kér", contains=True) or tap("25 perc", contains=True):
    shot("05-keres-lap")
    back()
if tap_scrolling("SOS esemény", contains=True):
    shot("06-sos2-incident-card")
    back()

# Exactly the new top-level destinations; Korlátok is now inside Beállítások → Szabályok.
if tap("Térkép"):
    shot("10-terkep")
    scroll(); shot("11-terkep-2")
    if tap_scrolling("Helyek"):
        shot("12-terkep-helyek")

if tap("Beállítások"):
    shot("20-beallitasok")
    scroll(); shot("21-beallitasok-2")
    scroll(2); shot("22-beallitasok-3")

# Settings → Szabályok and the single child-phone entrance.
for label, name in [
    ("Korlátok", "30-korlatok"),
    ("AI képernyővédelem", "31-ai-vedelem"),
    ("Mindig engedélyezett", "32-mindig-engedelyezett"),
    ("A gyerek telefonja", "33-gyerek-telefonja"),
]:
    if tap_scrolling(label, contains=True):
        shot(name)
        scroll(); shot(name + "-2")
        back()

if tap_scrolling("Haladó"):
    shot("34-halado")

# Deep-link contracts: SOS2 list/detail and the map tab, all with demo data.
launch("sos_incident")
shot("40-sos2-lista-deeplink")
if tap_scrolling("Megnyitás", contains=True) or tap_scrolling("SOS esemény", contains=True):
    shot("41-sos2-reszletek-deeplink")

launch("location")
shot("42-terkep-deeplink")

print("done")
