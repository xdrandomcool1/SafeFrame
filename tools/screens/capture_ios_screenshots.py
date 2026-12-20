#!/usr/bin/env python3
"""Screenshots of SafeFrame Szülő (iOS) in demo mode on a simulator, for comparing with the
Android parent screens (capture_android_screenshots.py). Usage: capture_ios_screenshots.py <App.app> <out dir>.

The app (4.0+) reads its launch arguments from UserDefaults: -sfDemo YES starts the demo, -sfTab
picks the tab (today, location, settings; the 4.0 IA has three tabs — protection, ai and limits
open as pages under Beállítások), -sfPage pushes a page (signals, daySummary, sosIncidents,
protection, limits, watchedApps, allowedApps, childPhone, notifications, connection, pairing,
changePin; on the welcome screen `pairing` opens the pairing flow), -sfSheet request opens the time request sheet
when the demo child asks (20 s), -sfSos YES makes the demo child send an SOS with its position at
once, -sfLock YES shows the lock screen, -sfScrollBottom YES scrolls every visible list or scroll
view to its end after 2.5 s and again after 4 s (ScreenshotScroll, UIKit, so Lists move too).
Demo data only. Run check_ios_screen_routes.py after changing routes or this script: it validates
every -sfTab/-sfPage name here against the app's Route/AppTab declarations.
"""
import json
import subprocess
import sys
import time
from pathlib import Path

APP, OUT = sys.argv[1], Path(sys.argv[2])
OUT.mkdir(parents=True, exist_ok=True)
BUNDLE = "com.childsafety.parent"


def run(*args, check=True):
    return subprocess.run(args, check=check, capture_output=True, text=True)


devices = json.loads(run("xcrun", "simctl", "list", "devices", "available", "-j").stdout)["devices"]
phones = [d for runtime, ds in devices.items() if "iOS" in runtime for d in ds if d["name"].startswith("iPhone")]
# The owner's phone is a 6.3" Pro with a Dynamic Island: prefer the newest plain "Pro".
pros = [d for d in phones if d["name"].endswith(" Pro")]
pick = (sorted(pros, key=lambda d: d["name"])[-1] if pros else None) or next((d for d in phones if "Pro" in d["name"]), phones[0])
udid = pick["udid"]
print("simulator:", pick["name"], udid)
run("xcrun", "simctl", "boot", udid, check=False)
run("xcrun", "simctl", "bootstatus", udid, "-b")
run("xcrun", "simctl", "status_bar", udid, "override", "--time", "9:41", "--batteryLevel", "100", "--cellularBars", "4", check=False)
run("xcrun", "simctl", "install", udid, APP)

# A freshly booted simulator shows system banners in its first minute ("Ready for Apple
# Intelligence" covered screenshot 11 in the first run). Let them come and go before the first shot.
run("xcrun", "simctl", "launch", udid, BUNDLE, "-sfDemo", "NO", "-demo_active", "NO")
time.sleep(75)


def shot(name, wait, *args, demo=True):
    run("xcrun", "simctl", "terminate", udid, BUNDLE, check=False)
    flags = ("-sfDemo", "YES") if demo else ("-sfDemo", "NO", "-demo_active", "NO")
    run("xcrun", "simctl", "launch", udid, BUNDLE, *flags, *args)
    time.sleep(wait)
    run("xcrun", "simctl", "io", udid, "screenshot", str(OUT / f"{name}.png"))
    print("saved", name)


shot("00-udvozlo", 6, demo=False)
shot("01-udvozlo-vege", 6, "-sfScrollBottom", "YES", demo=False)
shot("02-parositas", 6, "-sfPage", "pairing", demo=False)
shot("10-ma", 7, "-sfTab", "today")
shot("11-ma-keres", 25, "-sfTab", "today")
shot("12-ma-keres-lap", 25, "-sfTab", "today", "-sfSheet", "request")
shot("13-ma-vege", 7, "-sfTab", "today", "-sfScrollBottom", "YES")
shot("14-jelzesek", 55, "-sfPage", "signals")
shot("15-mai-osszefoglalo", 55, "-sfPage", "daySummary")
shot("16-ma-sos", 8, "-sfTab", "today", "-sfSos", "YES")
shot("17-sos-esemenyek", 6, "-sfPage", "sosIncidents")
shot("20-terkep", 9, "-sfTab", "location")
shot("21-terkep-vege", 9, "-sfTab", "location", "-sfScrollBottom", "YES")
shot("30-vedelem", 6, "-sfTab", "protection")
shot("31-vedelem-vege", 6, "-sfTab", "protection", "-sfScrollBottom", "YES")
shot("32-kivalasztott-appok", 8, "-sfPage", "watchedApps")
shot("40-korlatok", 6, "-sfTab", "limits")
shot("41-korlatok-vege", 6, "-sfTab", "limits", "-sfScrollBottom", "YES")
shot("42-mindig-engedelyezett", 8, "-sfPage", "allowedApps")
shot("50-beallitasok", 6, "-sfTab", "settings")
shot("51-beallitasok-vege", 6, "-sfTab", "settings", "-sfScrollBottom", "YES")
shot("52-gyerek-telefonja", 6, "-sfPage", "childPhone")
shot("53-gyerek-telefonja-vege", 6, "-sfPage", "childPhone", "-sfScrollBottom", "YES")
shot("54-kapcsolat", 6, "-sfPage", "connection")
shot("55-ertesitesek", 6, "-sfPage", "notifications")
shot("56-parositas-allapot", 6, "-sfPage", "pairing")
shot("57-pin-modositas", 6, "-sfPage", "changePin")
shot("60-zarolas", 6, "-sfLock", "YES")
# Accessibility: a large Dynamic Type size, and Reduce Motion is not needed for stills.
shot("70-ma-nagy-betu", 7, "-sfTab", "today", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL")
shot("71-korlatok-nagy-betu", 7, "-sfTab", "limits", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL")
AX = ("-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL")
shot("72-ma-nagy-betu-vege", 8, "-sfTab", "today", "-sfScrollBottom", "YES", *AX)
shot("73-vedelem-nagy-betu", 7, "-sfTab", "protection", *AX)
shot("74-beallitasok-nagy-betu", 7, "-sfTab", "settings", *AX)
shot("75-gyerek-telefonja-nagy-betu", 7, "-sfPage", "childPhone", *AX)
shot("76-udvozlo-nagy-betu", 6, *AX, demo=False)
shot("77-terkep-nagy-betu", 9, "-sfTab", "location", *AX)
shot("78-korlatok-nagy-betu-vege", 8, "-sfTab", "limits", "-sfScrollBottom", "YES", *AX)
shot("79-mai-osszefoglalo-nagy-betu", 55, "-sfPage", "daySummary", *AX)
print("done")
