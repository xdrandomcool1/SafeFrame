# SafeFrame design system: burner style (v2.0)

Code: `SafeFrame-Android/app/src/main/java/com/childsafety/engine/ui/theme/` (`Theme.kt`,
`Surfaces.kt`) and `ui/components/` (`Components.kt`, `ProtectionPreview.kt`). Dark only.

The look follows burner.njszg.com (BurnerMail): night navy with a blue light curtain and a warm
glow at the bottom, glass frames around cards, Instrument Serif for big words and numbers, mono
for labels, white pill buttons and one coral accent. Values are taken from its stylesheet.

## Colour

| Token | Value | Use |
| --- | --- | --- |
| Page | `#03050F` | Base under the curtain |
| Curtain | `#3B6CFF`, `#8DB4FF` streaks, fading out by 60 % of the height | Background, static |
| Glow | `#FF8A5C` radial from the bottom edge | Background |
| Frame | white 26 % → 10 % with a 1 dp white 40 % line, radius 28, 8 dp padding | Around every card |
| Card | `#0D1530` | Dark card inside a frame (burner `.inner.dark`) |
| Paper | `#FFF8F2` cream, ink `#21140C`, secondary `#6E4A35`, stamp `#B0380C` | Light cards: signals, the time request, the protection status |
| Raised | white 10 %, line white 18 % | Wells, inputs, secondary buttons |
| Ink / Ink2 / Muted | `#EEF0F5` / `#C5CCE0` / `#8A93A8` | Text on navy |
| Accent | `#FF8A5C` (text on it `#2A1006`) | Selection, switches, the used-time arc, section dots |
| Button | white, text `#0B0D14` | Primary pill buttons, the selected tab |
| Positive / Attention / Negative | `#7BE0B0` / `#FFB86B` / `#FF7B7B` | Status |
| Plate | `#000000` | The protection plate (signature) |

## Type

Instrument Serif (regular and italic) for page titles (44), card titles (28) and big figures;
JetBrains Mono for section labels ("• Jelzések"), subtitles, meta and codes; the phone's own sans
for row titles and buttons. Serif and mono are OFL, bundled in `res/font`, licences in
`assets/licenses`.

## Components

`Page` (serif title, mono eyebrow and subtitle), `SectionHeader` (mono label with a dot),
`SurfaceCard` / `InsetGroup` (frame + navy or paper card), `GroupRow`, `ToggleRow` (coral
switch), `PrimaryButton` (white pill), `CapsuleButton` (white or glass pill), `GlassChip`,
`InfoChip`, `TimeRing` (48-tick dial, coral arc), `QuickTile`, `StatTile` (serif figure, mono
label), `Avatar` (serif initial), `TabBar` (floating pill nav, the selected tab a white pill),
`PlateMark`, `ProtectionPreview`.

## Feedback motion

"No animated decoration" still holds: nothing moves on its own, loops or idles. The only motion is
short, one-shot feedback to a tap or a state change (`ui/components/Motion.kt`): the `QuickTile`
glyph morphs (pause ↔ play, moon ↔ sun), `CopyButton` turns into a check and "copied" for 1.5 s,
both on one spring (`morphTransform`, stiffness 600, damping ratio 0.57, ~0.3 s), and a wrong PIN
shakes the `PinPad` dots and message once (300 ms, ending at rest). With the system "Remove
animations" setting (`rememberReduceMotion`) the swaps are a 150 ms fade and the PIN does not shake.

## Performance

The curtain is drawn once per size (`drawWithCache`), never animated, so the app's own screens do
not wake the screen protection's change detector (GEMINI.md §3).
