# SafeFrame design system: Evening at home (v2.0)

Code: `SafeFrame-Android/app/src/main/java/com/childsafety/engine/ui/theme/` (`Theme.kt`,
`Surfaces.kt`) and `ui/components/` (`Components.kt`, `ProtectionPreview.kt`). Dark only, no
dynamic colour. Replaces the 1.x "Liquid Glass" aurora look (blue→violet gradients, glass cards).

## Direction

- **Product:** parental control for Android where an on-device AI covers adult content on the
  child's phone and the parent sets time limits and apps, without ever seeing content.
- **Character:** calm, exact, a little warm.
- **World:** an evening at home, a lamp over the kitchen table. Warm graphite surfaces, one
  lamp-amber accent.
- **Moments:** the day ring on "Ma" (parent and child), and the small phone with a feed where one
  picture is covered (AI screen protection page, welcome screen).
- **Signature:** the black plate itself (`PlateMark`), only where covering is the subject: the
  protection row, "Felnőtt tartalom a képernyőn" signals, the full-screen block.

## Colour

| Token | Value | Use |
| --- | --- | --- |
| Deep | `#12110F` | Tab bar, phone frame in the preview |
| Page | `#161513` | Background |
| Card | `#1C1A18` | Cards, grouped lists |
| Sheet | `#211F1C` | Sheets, dialogs |
| Raised | `#262421` | Icon wells, inputs, selected states, secondary buttons |
| Hairline | Ink at 8 % | Borders and dividers |
| Ink / Ink2 / Muted | `#EFE9DE` / `#AAA398` / `#8A847A` | Primary, secondary, meta text |
| Lamp | `#E8A44A` (text on it `#161513`, 9:1) | Primary action, selection, the used-time arc |
| Positive / Negative | `#4CC38A` / `#E5484D` | OK, errors, over the limit |
| Plate | `#000000` | The protection plate (signature) |

No gradients, glows or coloured shadows. Icons take a text colour; colour on an icon only means
something (attention, error, OK).

## Type

Figtree (400 / 500, 600 rarely) for the interface, tabular figures on; JetBrains Mono for small
meta and codes (`Sf.figure`). Both OFL, bundled in `res/font`, licences in `assets/licenses`.
Sizes: 56 display numeral, 32 page title, 20 card title, 17 / 16 / 14 / 13 / 12 body to caption.
Sentence case, no trailing period on labels, no exclamation marks.

## Shape and spacing

4 dp grid. Page edge 20, rows 56 with 12 vertical padding, 24 between groups, 8 between a header
and its group. Radii: controls 12, cards and groups 16, icon wells 10, sheets 24.

## Components

`Page`, `SectionHeader`, `SurfaceCard`, `InsetGroup`, `GroupRow` (icon well or `leading` slot),
`ToggleRow`, `PrimaryButton` (lamp), `CapsuleButton` (raised or off-white), `GlassChip` (choice
chip), `InfoChip`, `TimeRing` (48-tick dial, lamp arc), `QuickTile`, `StatTile`, `Avatar`,
`ProgressBar`, `TabBar` (docked, every tab labelled), `PlateMark`, `ProtectionPreview`.

## Motion

Only motion that explains something: screen transitions fade, progress tweens. No looping or
bouncy motion.
