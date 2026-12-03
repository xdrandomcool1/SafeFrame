#!/usr/bin/env python3
"""Screenshots of SafeFrame Szülő (iOS) in demo mode on a simulator, for comparing with the
Android parent screens (android_screens.py). Usage: ios_screens.py <App.app> <out dir>.

The app reads its launch arguments from UserDefaults: -sfDemo YES starts the demo, -sfTab picks
the tab, -sfPage ai opens the AI protection page, -sfPage child the child's phone page, -sfScrollBottom YES shows the end of a page.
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
pick = next((d for d in phones if "Pro Max" in d["name"]), None) or next((d for d in phones if "Pro" in d["name"]), phones[0])
udid = pick["udid"]
print("simulator:", pick["name"], udid)
run("xcrun", "simctl", "boot", udid, check=False)
run("xcrun", "simctl", "bootstatus", udid, "-b")
run("xcrun", "simctl", "status_bar", udid, "override", "--time", "9:41", "--batteryLevel", "100", "--cellularBars", "4", check=False)
run("xcrun", "simctl", "install", udid, APP)


def shot(name, wait, *args):
    run("xcrun", "simctl", "terminate", udid, BUNDLE, check=False)
    run("xcrun", "simctl", "launch", udid, BUNDLE, "-sfDemo", "YES", *args)
    time.sleep(wait)
    run("xcrun", "simctl", "io", udid, "screenshot", str(OUT / f"{name}.png"))
    print("saved", name)


shot("01-ma", 6, "-sfTab", "today")
shot("02-ma-keres", 26, "-sfTab", "today")
shot("03-ma-vege", 8, "-sfTab", "today", "-sfScrollBottom", "YES")
shot("10-hol_van", 8, "-sfTab", "location")
shot("11-hol_van-vege", 8, "-sfTab", "location", "-sfScrollBottom", "YES")
shot("12-korlatok", 6, "-sfTab", "limits")
shot("13-korlatok-vege", 6, "-sfTab", "limits", "-sfScrollBottom", "YES")
shot("14-megallapodas", 6, "-sfTab", "agreement")
shot("15-beallitasok", 6, "-sfTab", "settings")
shot("16-beallitasok-vege", 6, "-sfTab", "settings", "-sfScrollBottom", "YES")
shot("20-ai-vedelem", 6, "-sfTab", "limits", "-sfPage", "ai")
shot("21-ai-vedelem-vege", 6, "-sfTab", "limits", "-sfPage", "ai", "-sfScrollBottom", "YES")
shot("22-gyerek-telefonja", 6, "-sfTab", "settings", "-sfPage", "child")
print("done")
