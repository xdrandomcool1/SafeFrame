# Figma export checklist

File: https://www.figma.com/design/13qMxHWUseUf1L3CsTNOgC

For each frame: select it → right panel **Export** → add two exports:
- **PNG @2x**
- **SVG**, with *Outline text* **off** and *Include "id" attribute* **on**. The SVG keeps exact
  coordinates, radii, colours and gradients; the PNG is the visual reference.

Save both into this folder, named `<node-id>-<name>.png` / `.svg` (use `-` instead of `:`).
If a node id has moved, keep the name and use whatever id Figma shows.

| File name | Frame |
| --- | --- |
| `4-2-design-system` | Design system board |
| `6-2-ios-parent-ma` | iOS parent Ma |
| `6-123-ios-child-ma` | iOS child Ma |
| `7-2-ios-request-sheet` | iOS child custom-minute sheet |
| `7-85-ios-request-sent` | iOS request sent |
| `7-121-ios-parent-lock-notification` | iOS parent lock-screen notification |
| `7-170-ios-parent-approve-sheet` | iOS parent approve sheet |
| `8-2-ios-limits` | iOS Limits |
| `8-125-ios-keyboard-nudge` | iOS keyboard nudge |
| `8-219-ios-pairing` | iOS pairing |
| `8-478-ios-live-activity` | iOS Live Activity (lock screen) |
| `8-516-ios-dynamic-island` | iOS Dynamic Island board |
| `9-3-watch-parent-notification` | Watch parent notification |
| `9-22-watch-parent-ma` | Watch parent Ma |
| `9-40-watch-child-time` | Watch child time left |
| `9-57-watch-child-crown-picker` | Watch child Digital Crown picker |
| `9-92-watch-complications` | Watch complications + Smart Stack |
| `12-3-ios-widgets-home` | iOS widgets home-screen composition |
| `12-68-ios-widget-gallery` | iOS widget gallery |
| `10-15-android-parent-ma` | Android parent Ma |
| `10-116-android-child-ma` | Android child Ma |
| `10-172-android-request-sheet` | Android custom-minute bottom sheet |
| `10-241-android-heads-up` | Android heads-up notification |
| `13-3-android-widgets-home` | Android widgets home screen |

Optional but useful: in Dev Mode, select the design-system board → **Variables** → export /
copy the variable list into `variables.txt` here.
