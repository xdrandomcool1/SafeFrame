# SafeFrame design system: Liquid Glass (v1.0)

Source of truth: Figma file `13qMxHWUseUf1L3CsTNOgC`, exported to
[`design/figma-export/`](design/figma-export/) (PNG @2x + SVG for every frame). Android code:
`SafeFrame-Android/app/src/main/java/com/childsafety/engine/ui/theme/` (`Theme.kt`, `Glass.kt`)
and `ui/components/Components.kt`. Dark aurora is the brand: there is no light theme and no
dynamic colour.

## Colour

| Token | Value | Use |
| --- | --- | --- |
| Midnight | `#070914` (design board) / `#0A0B16` (Android frames, used in code) | Background |
| Aurora Blue | `#4A7DFF` | Primary accent, gradient start |
| Violet | `#9B5CFF` | Secondary, gradient end |
| Mint | `#2EE6B8` | OK / time, ring start, `+15` |
| Sunset | `#FF8A5C` | Attention, "Figyelmet érdemel", pause |
| Rose | `#FF4D6D` | Serious, "Magas kockázat" |
| Lilac | `#B9A0FF` | Bedtime |
| Glass | white 10–14 % (cards 12 %, lists 10 %, controls 14 %) | Surfaces |
| Toolbar | `#1C1E2E` at 82 % | Floating tab bar |
| Sheet | `#1B1D2E` | Bottom sheets |
| Secondary text | white 66 % | |

Gradients: **Primary** Blue→Violet (primary buttons, selected chips, selected tab);
**Time** Mint→Blue (rings, slider fill); **Avatar** Sunset→Violet; **Request card**
Violet 45 % → Sunset 30 %. **Hairline**: every glass surface has a 1 dp vertical gradient stroke,
white 40 % → 4 % (middle) → 18 %.

Aurora background: three blurred circles per screen (parent: blue / violet / teal; child: teal /
blue / violet), coordinates and blur radii taken from the SVGs (`Aurora` in `Glass.kt`).

## Shape

Sheet 44 (top corners) · hero card 32 (child hero 40) · list group and tiles 28 · stat tile 22 ·
step buttons 22 · icon tiles 14–16 · chips 12 · buttons, toolbar, tab pill: capsule.
Compose has no continuous corners; plain rounded corners at these radii are used.

## Type

Figma uses Inter as a stand-in; Android ships the system font (Roboto / Google Sans) with the
Figma sizes. iOS uses SF Pro with Dynamic Type.

| Role | Size / weight |
| --- | --- |
| Hero numeral | 64–88 Bold (child ring 72, minute picker 88) |
| Large title | 34 Bold (Android frames: 36; child greeting 40) |
| Title 2 | 22 Bold (child name in the hero card 26) |
| Headline / buttons | 17–18 SemiBold / Medium |
| Body | 17 Regular |
| Subheadline | 15–16 Regular |
| Footnote | 13 Regular |

Touch targets ≥ 48 dp (44 pt on iOS).

## Components (Android)

`Page` (large title, optional date eyebrow and avatar), `GlassCard`, `InsetGroup`, `GroupRow`,
`ToggleRow`, `IconTile`, `TimeRing`, `QuickTile`, `StatTile`, `InfoChip`, `GlassChip`,
`PrimaryButton` (gradient capsule), `CapsuleButton` (outline / white), `FloatingTabBar`,
`GlassSheet`, `MinuteStepper`, `MinuteSlider`, `MinuteChips`, `Avatar`.

## Accessibility

- Status is never colour alone: dot + words ("Magas kockázat").
- Rings and the slider expose TalkBack text and range info (`setProgress` works).
- Previews at font scale 1.3 and RTL exist for the main screens (`ui/Previews.kt`).
- Android has no system "Reduce transparency"; glass alphas are low and text always sits on a
  scrim-strength surface. iOS uses the system Reduce Transparency / Increase Contrast fallbacks
  (92 % surface, 2 pt stroke).

## Performance

No backdrop blur and no per-frame `RenderEffect`: the aurora is a static radial-gradient
approximation of Figma's Gaussian layer blur (`Φ` sampled at −2σ…+2σ), drawn once per size.
Cards are translucent over an already-blurred background, so a backdrop blur would change
nothing visible. The floating toolbar is 82 % opaque in Figma, so it does not need one either.

## Deviations from Figma (Android) and why

| Where | Deviation | Reason |
| --- | --- | --- |
| All screens | Rounded instead of continuous (squircle) corners | Not available in Compose. |
| All screens | No backdrop blur behind glass | See Performance; visually equivalent here. |
| Parent Ma | Downtime chip only on screens ≥ 420 dp wide | The 412 dp Android frame drops it; iOS shows it. |
| Parent Ma | Date reads from the device ("Szombat, okt. 31.") | Figma shows a fixed sample date. |
| Child Ma | Quiet "Szülői mód" link under the help row | The frame has no way into the PIN-protected parent view. |
| Child Ma | Request status row (sent / approved / declined) | Android row-2 frames are not drawn yet; mirrors iOS 7:85. |
| Request sheet | Homework chip uses a book icon | Figma's glyph is a placeholder speech bubble. |
| Approve sheet | Built from iOS 7:170 | No Android frame yet (see `design/figma-scripts/README.md`). |
| Limits, Agreement, Settings, onboarding, PIN | Restyled with the shared components | No Android frames yet; iOS 8:2 is the reference for Limits. |

Side-by-side comparisons: [`screenshots/compare/`](screenshots/compare/).
