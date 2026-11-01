# iOS frames: exact values (Figma MCP `get_design_context`, 2026-11-01)

Units are pt. "w65" = white at 65 % opacity. Figma renders Inter; the app ships SF Pro with the
same sizes and weights (tracking: Inter −0.5 % ≈ SF default, large titles −2.5 %).

Shared:
- Background `#070914`. Frame 393 × 852.
- Glass surface: `.glassEffect` on iOS 26; fallback white 10–16 % + 1 pt stroke w55 + shadow
  0 10 30 black 25 %, backdrop blur 14.
- Content: top 59 (Ma) / 63 (others), px16, column gap 14 (parent) / 18 (child).
- Floating tab bar: h64, p6, r32, w16, stroke w55, shadow. Tabs equal width; selected tab
  background w18 r26; icon 22; label 10 SemiBold, selected `#9DBBFF`, others w75. Width 361
  (4 tabs, x 15) or 300 (3 tabs, centered).
- List group: px16 py6 r28 w11; row py10 gap 12; icon tile 36 r12 at 22 %, icon 18; title 16
  SemiBold; sub 13 Regular w62; value 16 Medium w60; chevron 18; separator 1 pt w10.
- Chip: px14 py10 capsule w12 + stroke w55; text 15 SemiBold w90 (white when selected);
  selected = Blue 90 % → Violet 90 %. Reason chips: icon 16 + gap 6.
- Primary button: h58–60 r29–30 Blue→Violet, stroke w55, shadow 0 8 24 `#6A6BFF` 45 %;
  icon 20 + gap 8 + 17 SemiBold.
- Sheet: x7 w377 (inset), top radius 44, bottom radius 48, px20 py12, gap 18, w14 + stroke w55;
  grabber 38 × 5 r3 w45 (centered); scrim black 35 %.

## 6:2 Parent Ma
- Blobs (center, r): (69, 89) 210 · (389, 109) 170 · (369, 729) 210 · (9, 809) 170 (blue / violet / teal / rose).
- Eyebrow "PÉNTEK, OKT. 31." 13 SemiBold w60 uppercase. Title "Ma" 34 Bold tracking −0.85.
- Avatar 44 circle, Sunset→Violet, stroke 1.5 w50, "B" 19 Bold.
- Hero: p20 gap 18 r36 w13. Ring 118 (track w12, arc Mint→Blue). "1:24" 26 Bold; "ma" 13 Medium w65.
  Column gap 6: "Bence" 22 Bold; "Még 36 perc van mára" 15 Medium w75; chips (capsule px10 py5 w14 + stroke,
  icon 13, 12 SemiBold w90): "Keret: 2 óra" (hourglass Mint), "Pihenő 21:00" (moon Lilac).
- Request: p16 gap 12 r30, Violet 45 % → Sunset 30 %. Icon circle 40 w22, clock 20. Title 17 Bold;
  sub "„Befejezem a játékot” · most" 13 Medium w75. Buttons h44 r22 gap 10: "Most nem" w18 + stroke,
  17 SemiBold; "Mehet" white, check 20, text `#1B1640` 17 SemiBold.
- Quick (GlassEffectContainer): gap 10; tile px8 py14 gap 8 r26 w13; icon circle 40 at 25 %, icon 20;
  label 13 SemiBold: "+15 perc", "Szünet most", "Alvásidő".
- Header row px4: "Jelzések" 20 Bold; "Összes" 15 SemiBold `#8FB0FF`.
- Signals list (3 rows, separators).

## 6:123 Child Ma
- Eyebrow "PÉNTEK · PIHENŐIDŐ 21:00-KOR"; title "Szia, Bence!" 34 Bold.
- Time card p24 gap 18 r40 w11. Ring 220. "36" 64 Bold tracking −1.6; "perc maradt" 13 Medium w65.
  Stats gap 10: px14 py12 r22 w10; label 12 Medium w60; value 18 Bold.
- Button h60 r30: clock + "Több időt kérek".
- Help list: "Kék Vonal · 116-111" / "Ha baj van · ingyenes, névtelen" (phone Mint); "Szülői mód" /
  "PIN-kóddal nyitható" (lock Lilac).
- Tab bar 3 tabs: Ma, Megállapodás, Mit lát?

## 7:2 Request sheet (child)
- Sheet top 169. Header: "Mennyi időt kérsz?" 22 Bold + close circle 36 w14 (x 15).
- Stepper: circles 60 w16 + stroke, icon 25; "25" 88 Bold tracking −2.2 (−6 below); "perc" 17 SemiBold w65.
- Slider h30: track 8 r4 w14; fill Mint→Blue; thumb circle 30 white with shadow 0 4 … .
  Scale labels "5 · 30 · 60 · 90 · 120 perc" 12 Medium w50, spread.
- Chips 10, 15, 25 (selected), 30, 45, 60. "Mire kell? (nem kötelező)" 15 SemiBold w70, gap 10.
  Reasons: book `#8FB0FF`, game (selected), chat Mint, music Sunset.
- Send button h58: send + "Kérés küldése · 25 perc". Footnote 13 Regular w60 centered:
  "Anya és Apa értesítést kap a telefonján. Csak a perc és az ok megy át, semmi más."

## 7:170 Approve sheet (parent)
- Sheet top 361. Avatar 48 circle + "Bence kérése" 22 Bold / "20:14 · Befejezem a játékot" 14 Medium w65.
- Stepper circles 56, icon 23.5; "+25" 72 Bold tracking −1.8 (−4 below); "perc ma" 15 SemiBold w65.
- Chips 15, 25 (selected), 30, "Csak 10".
- Context row: px14 py12 r22 w10; hourglass 18 + gap 10 + 14 Medium w80 "Ma eddig 2 ó · keret 2 ó · pihenőidő 21:00".
- Primary h58 "Jóváhagyom · +25 perc" (check); secondary h50 r25 w14 + stroke "Most nem".

## 8:2 Limits
- Title "Korlátok" 34 Bold (top 63).
- Daily limit card p20 gap 14 r32 w12: "Napi időkeret" 15 SemiBold w70 / "2 óra" 40 Bold tracking −1;
  − / + circles 46 w16 + stroke, icon 19. Week bars gap 10: bar 30 wide r10 w20 (today Mint→Blue),
  heights 42 56 35 63 49 70 28 (max 70); day letters 11 SemiBold w60 (H K Sz Cs P Sz V).
- Downtime list: Pihenőidő (moon Lilac) + toggle 54 × 32 (Mint); Kezdete (clock `#8FB0FF`) 21:00;
  Vége (sun Sunset) 7:00.
- Apps list: Mindig engedélyezett (check Mint) "4 app"; Játékok (game Rose) "Tiltva"; Videó (play Sunset) "1 ó / nap".

Other frames (7:85 sent, 7:121 lock-screen notification, 8:125 keyboard nudge, 8:219 pairing,
8:478 Live Activity, 8:516 Dynamic Island, 9:x Watch, 12:x widgets) are implemented from the
PNG + SVG exports in this folder using the values above.
