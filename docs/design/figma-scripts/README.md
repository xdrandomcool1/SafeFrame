# Pending Figma scripts

The Figma MCP Starter-plan call limit was reached on 2026-10-31 while building the
Android counterparts of the iPhone screens. What is still missing in Figma
(file `13qMxHWUseUf1L3CsTNOgC`, page "🤖 Android – Material Glass", page id `2:5`):

1. **Row 2 (y = 1040):** child "request sent" state, parent approve sheet (adjustable
   minutes), Limits, SafeFrame keyboard nudge (IME), pairing QR. The script for this row was
   written but not executed; the next Claude session should rebuild it from the iOS row
   helpers in this conversation (same aurora / glass helpers, Roboto, 412×915 frames).
2. **Row 3:** Android equivalents of the iOS-only pieces:
   - Live Activity → **Live Updates** (Android 16 progress-centric ongoing notification on the
     lock screen) and the **status-bar chip** (Dynamic Island equivalent);
   - Control Center → **Quick Settings tiles** ("Szünet most", "Alvásidő", "+15");
   - StandBy → **hub mode / docked** clock with the time ring;
   - Lock-screen widgets → **lock-screen notification + At a Glance** line.
3. **Wear OS (Pixel Watch, round 384 px):** parent request notification with actions, parent
   "Ma", child time-left ring, child minute picker (rotating crown/bezel), **Tiles** and
   **complications** (Apple Watch equivalents).

Run them with the `use_figma` tool once the limit resets, or after upgrading the Figma plan.
