# SafeFrame – Figma

Design file: https://www.figma.com/design/13qMxHWUseUf1L3CsTNOgC

Pages:
- **🎨 Design System** – Liquid Glass palette (Midnight, Aurora Blue, Violet, Mint, Sunset, Rose), glass materials, type scale, shapes.
- **📱 iOS – Liquid Glass** – parent Ma, child Ma, custom-minute request flow (request → sent → parent lock-screen notification → approve), Limits, keyboard nudge, pairing (design only), Live Activity, Dynamic Island, Apple Watch (notification, Ma, time left, Digital Crown picker, complications).
  Widgets (WidgetKit): home-screen composition; small/medium/large for parent and child with interactive App Intent buttons (Mehet, +15, Szünet, Alvásidő); iOS 26 tinted/clear mode; lock-screen accessories (circular, rectangular, inline); Control Center controls; StandBy.
- **🤖 Android – Material Glass** – parent Ma, child Ma, custom-minute bottom sheet, heads-up notification with actions, and Jetpack Glance widgets (2×2, 4×2, 4×1) on a home-screen composition.

Notes:
- Figma renders Inter as a stand-in; production uses SF Pro (iOS system font) and Google Sans / Roboto (Android).
- Cross-device parent notifications, pairing, Live Activities, widgets and the Watch app are designed but **not implemented**; the delivery channel (e.g. E2E-encrypted push) is still an open decision.
- This direction (2026-10-31) replaces the calm white/green look described in `docs/DESIGN_SYSTEM.md` drafts.
