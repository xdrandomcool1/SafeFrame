#!/usr/bin/env python3
"""Static route-mapping check for SafeFrame Szülő (iOS), 4.0.0.

Validates the app's navigation declarations in
SafeFrame-iOS-Parent/App/Screens/MainTabNavigationScreen.swift (and the SOS map rules in
App/ParentAppState.swift) against the 4.0.0 IA contract, and every -sfTab / -sfPage launch name
used by capture_ios_screenshots.py against them. Also guards the 4.0.0 review fixes: every deep
link kind clears the SOS focus, the add-place alert saves the captured point, no directionsURL
shadowing, and no stale 'hol-van' screenshot names. Pure text analysis — no simulator, no build.

Run from the repository root:  python3 tools/screens/check_ios_screen_routes.py
Exits non-zero with one line per failure; prints OK lines for what holds.

Why not Swift unit tests: the app target has no test bundle in project.yml, and the xcodegen
build on the owner's Mac rejects a `unit-test` target type, so wiring one would break the
documented `xcodegen generate` workflow. This check covers the same mapping tables (tabs, launch
names, Route→tab, launch paths, screenshot routes) directly against the shipped declarations.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
NAV = ROOT / "SafeFrame-iOS-Parent/App/Screens/MainTabNavigationScreen.swift"
STATE = ROOT / "SafeFrame-iOS-Parent/App/ParentAppState.swift"
WIDGETBRIDGE = ROOT / "SafeFrame-iOS-Parent/App/Services/WidgetBridge.swift"
LOCATION = ROOT / "SafeFrame-iOS-Parent/App/Screens/LocationScreen.swift"
TODAY = ROOT / "SafeFrame-iOS-Parent/App/Screens/TodayScreen.swift"
SHOTS = ROOT / "tools/screens/capture_ios_screenshots.py"

failures = []


def check(ok, message):
    print(("OK   " if ok else "FAIL ") + message)
    if not ok:
        failures.append(message)


def block(source, marker):
    """The brace-balanced block that starts at the first line containing marker."""
    i = source.find(marker)
    if i < 0:
        raise SystemExit(f"parsing failed: marker not found: {marker!r}")
    depth, j = 0, source.find("{", i)
    start = j
    while j < len(source):
        if source[j] == "{":
            depth += 1
        elif source[j] == "}":
            depth -= 1
            if depth == 0:
                return source[start:j + 1]
        j += 1
    raise SystemExit(f"parsing failed: unbalanced braces after {marker!r}")


nav = NAV.read_text()
state = STATE.read_text()
shots = SHOTS.read_text()
widgetbridge = WIDGETBRIDGE.read_text()
location = LOCATION.read_text()
today = TODAY.read_text()

# --- AppTab -------------------------------------------------------------------------
app_tab = block(nav, "enum AppTab")
cases = re.search(r"case\s+([a-zA-Z,\s]+?)\n", app_tab).group(1)
tabs = [t.strip() for t in cases.split(",")]
check(tabs == ["today", "location", "settings"],
      f"AppTab is exactly today, location, settings (found {tabs})")

tab_launch = dict(re.findall(r'case\s+"([^"]+)":\s*self\s*=\s*\.([a-z]+)', block(app_tab, "init?(launchName")))
check(tab_launch.get("today") == "today" and tab_launch.get("location") == "location"
      and tab_launch.get("settings") == "settings",
      f"tab launch names today/location/settings map to their tabs (found {tab_launch})")
for old in ("protection", "ai", "limits"):
    check(old not in tab_launch, f"old tab name {old!r} is no longer a tab")

# --- Route --------------------------------------------------------------------------
route = block(nav, "enum Route")
route_cases = [c.strip() for c in re.search(r"case\s+([a-zA-Z,\s]+?)\n", route).group(1).split(",")]
check(len(route_cases) >= 12, f"Route cases parsed ({len(route_cases)}): {route_cases}")

route_init = block(route, "init?(launchName")
aliases = dict(re.findall(r'launchName\s*==\s*"([^"]+)"\s*\{\s*self\s*=\s*\.([a-zA-Z]+)', route_init))
check(aliases.get("ai") == "protection", f"launch alias ai → protection (found {aliases})")


def resolve_route(name):
    """Mirror of Route.init?(launchName:)."""
    if name in aliases:
        return aliases[name]
    return name if name in route_cases else None


tab_map_src = block(route, "var tab: AppTab")
tab_map = {}
for lhs, rhs in re.findall(r"case\s+([^:]+?):\s*\.([a-z]+)", tab_map_src):
    for case in lhs.split(","):
        tab_map[case.strip().lstrip(".")] = rhs
TODAY_ROUTES = ("signals", "daySummary", "sosIncidents")  # attention pages live on Ma
check(all(tab_map.get(r) == "today" for r in TODAY_ROUTES),
      "signals, daySummary and sosIncidents (SOS 2.0) open on the Ma tab")
wrong = [r for r in route_cases if r not in TODAY_ROUTES and tab_map.get(r) != "settings"]
check(not wrong, f"every other route opens under Beállítások (wrong: {wrong})")
check(all(r in tab_map for r in route_cases), "every Route case has a tab mapping")

path_src = block(route, "var launchPath")
path_map = {}
for lhs, rhs in re.findall(r"case\s+([^:]+?):\s*\[([^\]]+)\]", path_src):
    for case in lhs.split(","):
        path_map[case.strip().lstrip(".")] = [p.strip().lstrip(".") for p in rhs.split(",")]


def launch_path(r):
    """Mirror of Route.launchPath."""
    return path_map.get(r, [r])


check(launch_path("watchedApps") == ["protection", "watchedApps"],
      f"watchedApps opens through protection (found {launch_path('watchedApps')})")
check(launch_path("allowedApps") == ["limits", "allowedApps"],
      f"allowedApps opens through limits (found {launch_path('allowedApps')})")
bad_paths = [r for r in route_cases
             if launch_path(r)[-1] != r or any(tab_map.get(p) != tab_map.get(r) for p in launch_path(r))]
check(not bad_paths, f"every launch path ends at the route and stays on its tab (bad: {bad_paths})")

# Legacy launch names keep working as pages under Beállítások.
for name, expected in (("protection", "protection"), ("ai", "protection"), ("limits", "limits")):
    check(resolve_route(name) == expected and tab_map.get(resolve_route(name)) == "settings",
          f"legacy launch name {name!r} opens Route.{expected} under settings")
check(resolve_route("agreement") is None, "the nonexistent 'agreement' route stays invalid")
for r in route_cases:
    check(resolve_route(r) == r, f"Route.{r} round-trips through its launch name")

# --- SOS map rules (ParentAppState.swift) -------------------------------------------
check("enum SosMapRules" in state, "SosMapRules exists")
check(re.search(r"static let windowMs:\s*Int64\s*=\s*3_600_000", state) is not None,
      "SOS window is one hour")
check(re.search(r"static let staleMs:\s*Int64\s*=\s*15 \* 60_000", state) is not None,
      "stale threshold is 15 minutes")
map_loc = block(state, "static func mapLocation")
check("l.isValid" in map_loc and "signal.location" in map_loc,
      "the SOS map uses the signal's own valid fix only")
check(state.count("sosFocus = nil") >= 3,
      "sosFocus is cleared on child switch, removal and navigation reset")
check("func focusSos" in state and "tab = .location" in block(state, "func focusSos"),
      "focusSos opens the Térkép tab")

# --- SOS 2.0 routes preserved in the new IA (Opus baseline + 4.0.2 integration) ----------
check("sosIncidents" in route_cases, "Route.sosIncidents exists (SOS 2.0 incident list)")
check(resolve_route("sosIncidents") == "sosIncidents" and tab_map.get("sosIncidents") == "today",
      "the sosIncidents launch name opens the incident list on the Ma tab")
dest = block(route, "var destination")
check("case .sosIncidents: SosIncidentsScreen()" in dest,
      "Route.sosIncidents keeps its SosIncidentsScreen destination (SOS2 UI preserved)")
check("openSosIncidentId" in nav and "todayPath = [.sosIncidents]" in nav,
      "SOS2 notification routing preserved: openSosIncidentId opens Today → sosIncidents")
check("var openSosIncidentId" in state and "func openSosIncident" in state,
      "AppModel keeps openSosIncidentId / openSosIncident (SOS2 deep-link entry)")
check("SosAttentionCard" in today and "SosIncidentsCard" not in today and "SosCard(" not in today,
      "TodayScreen shows ONE merged SOS attention card (no duplicate SOS cards)")
check("SosMapPreview" in today and "SosIncidentSummaryLine" in today,
      "the merged SOS card keeps both the signal map preview and the SOS2 incident lines")

# --- Screenshot script launch names --------------------------------------------------
tab_names = re.findall(r'"-sfTab",\s*"([^"]+)"', shots)
page_names = re.findall(r'"-sfPage",\s*"([^"]+)"', shots)
check(tab_names and page_names, f"screenshot script uses launch names (tabs {tab_names}, pages {page_names})")
for name in tab_names:
    ok = name in tab_launch or resolve_route(name) is not None
    check(ok, f"-sfTab {name!r} resolves to a tab or a page")
for name in page_names:
    check(resolve_route(name) is not None, f"-sfPage {name!r} resolves to a Route")
check("agreement" not in shots, "the stale 'agreement' screenshot route is gone from the script")

# --- Review fixes (4.0.0 follow-up) ---------------------------------------------------
# 1. Every widget/Live Activity deep link clears the SOS focus — all three kinds, not only
#    today/location. The clear lives in the shared show() helper (or in the directions branch).
dl = block(widgetbridge, "func openDeepLink")
case_pos = {c: dl.find(f"case {c}") for c in (".today", ".location", ".directions")}
check(all(p >= 0 for p in case_pos.values()), "all three deep link cases exist in openDeepLink")
order = sorted(case_pos.items(), key=lambda kv: kv[1])
segs = {}
for i, (c, p) in enumerate(order):
    end = order[i + 1][1] if i + 1 < len(order) else len(dl)
    segs[c] = dl[p:end]
for c, seg in segs.items():
    check("show(" in seg, f"deep link {c} calls show(child)")
show_body = block(dl, "func show")
check("clearSosFocus()" in dl
      and ("clearSosFocus()" in segs[".directions"] or "clearSosFocus()" in show_body),
      "openDeepLink clears sosFocus for ALL THREE link kinds (not only today/location)")

# 2. The add-place alert saves the exact point captured when it opened, not a re-read of a
#    potentially newer model.state.location on confirmation.
check("addingAt" in location, "LocationScreen captures the shown point (addingAt)")
alert_actions = block(location, '.alert("Mi legyen a hely neve?"')
check("addingAt" in alert_actions, "the add-place alert confirms against the captured addingAt")
check("model.state.location" not in alert_actions,
      "the add-place alert never re-reads model.state.location on confirmation")
check("if !focused, let l = shown" in location,
      "place-adding stays disabled under an SOS focus")

# 3. No directionsURL instance/global shadowing: the WidgetBridge helper has its own name.
check("private func directionsURL()" not in widgetbridge,
      "no private directionsURL() shadowing the global directionsURL(_:)")
check("func newestDirectionsURL()" in widgetbridge and "newestDirectionsURL()" in dl,
      "WidgetBridge uses the clearly named newestDirectionsURL()")
check("func directionsURL(_ l: ChildLocation)" in today,
      "the global directionsURL(_:) (one exact position) still exists")

# 4. Screenshot output names follow the Térkép tab name.
shot_names = re.findall(r'shot\("([^"]+)"', shots)
check(shot_names and not any("hol-van" in n for n in shot_names),
      "no 'hol-van' screenshot output names remain (the tab is Térkép)")

if failures:
    print(f"\n{len(failures)} check(s) failed")
    sys.exit(1)
print("\nAll route-mapping checks passed")
