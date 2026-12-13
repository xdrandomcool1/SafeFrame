# Android frames: exact values (Figma MCP `get_design_context`, 2026-11-01)

Units are dp/sp. "w65" = white at 65 % opacity. Every glass surface: 1 dp hairline (vertical
gradient white 40 % → 4 % → 18 % in the rendered SVG). Icons: `../icons/*.svg`, 2 px stroke at
their rendered size (converted by `SafeFrame-Android/tools/convert_svg_to_android_vector.py`).

## 10:15 Parent Ma (412 × 915)

- Background `#0A0B16`; blobs (center, r): `#3B5BFF` 85 % (80, 100) 220 · `#9B5CFF` 75 % (410, 130) 170 · `#14C8A8` 50 % (360, 780) 220.
- Content: top 56, px 16, column gap 14.
- Header: eyebrow 14 Medium w65; gap 2; title "Ma" 40 Bold, tracking −0.6. Avatar 48, r16, Sunset→Violet, "B" 20 Bold.
- Hero card: p20, gap 18, r32, w12. Ring 120 (track w12, arc Mint→Blue, stroke 10.8). Time 28 Bold tracking −0.42; "ma" 13 Medium w65.
  Right column gap 6: name 24 Bold; "Még 36 perc van mára" 15 Regular w75; chip px14 py9 r12 w35 outline, gap 6, hourglass 16 Mint, text 14 Medium.
- Request card: p16, gap 12, r28, Violet 45 % → Sunset 30 %. Tile 40 r14 w22, clock 20. Title 18 Bold; sub 14 Regular w75; gap 2.
  Buttons row gap 10: h48 r24; "Most nem" outline w40, 16 Medium; "Mehet" white, text `#1B1640` 16 Medium, check 20, gap 8.
- Quick tiles: gap 10; px8 py16 gap 8 r28 w12; icon box 44 r16 (Mint / Sunset / `#B9A0FF` at 25 %), icon 22; label 14 Medium.
- "Jelzések" 22 Bold.
- Signals: px16 py4 r28 w10; row py12 gap 14; tile 40 r14 at 22 %; icon 20; title 16 Medium; sub 14 Regular w65; dot 10.
- Toolbar: p8 gap 4 r36, `#1C1E2E` 82 %, shadow 0 8 24 black 35 %, bottom at 891. Selected: px18 py14 r28 Blue→Violet, icon 22 + gap 8 + label 15 Medium. Others: p14, icon 22.

## 10:116 Child Ma

- Blobs: `#14C8A8` 70 % (90, 110) 210 · `#4A7DFF` 85 % (400, 160) 180 · `#9B5CFF` 55 % (192, 820) 220.
- Content top 56, px16, gap 18. Title 40 Bold tracking −0.6.
- Time card: p24 gap 16 r40 w10. Ring 230. Number 72 Bold tracking −1.08; "perc maradt" 13 Medium w65.
  Stats: gap 10; px16 py12 r22 w10; label 13 Medium w60; value 20 Bold; gap 2.
- Button: h64 r32 Blue→Violet; clock 20 + gap 8 + 16 Medium.
- Help: px16 py4 r28 w10; row py12 gap 14; tile Mint 22 %, phone 20; title 16 Medium; sub 14 Regular w65; chevron 20.

## 10:172 Request sheet

- Scrim black 45 %. Sheet top 337: `#1A1C2C` 88 %, hairline, top radius 36, pt14 px24 pb36, gap 20.
- Grabber 32 × 4 r2 w40 (left aligned). Title 24 Bold.
- Stepper: 64 r22 w14, icon 26; number 88 Bold tracking −1.32, −6 bottom; "perc" 16 Medium w65.
- Slider h44: fill 16 r8 Mint→Blue, 6 gap, thumb 4 × 44 r2 white, 6 gap, rest 16 r8 w14.
- Chips gap 8: px14 py9 r12, outline w35 or Blue→Violet; check 16, gap 6; text 14 Medium.
- "Mire kell? (nem kötelező)" 15 Medium w70. Reason icons 16: book `#8FB0FF`, chat Mint, music Sunset.
- Send: h60 r30 Blue→Violet; send 20 + gap 8 + 16 Medium.
