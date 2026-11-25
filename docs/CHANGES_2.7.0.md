# SafeFrame 2.7.0 (versionCode 56) + relé 1.7.0

Ág: `feature/2.7.0` (a `feature/2.6.0`-ra épül). Telefonon még nincs kipróbálva.

**Sorrend kiadáskor:** előbb a relé 1.7.0 (`deploy-relay.sh`), utána az app. A 2.7.0 a detekciós naplóban új okot küld (`why: "shape"`), amit a 1.6.0-s relé elutasítana. Minden más üzenet visszafelé kompatibilis: a régebbi app az új mezőket figyelmen kívül hagyja, az új app a hiányzókat alapértékkel tölti.

Az osztályonkénti küszöbök (0,30 / 0,32 / 0,35 / 0,38 / 0,50 / 0,55) **nem változtak**. Új szabály viszont az alakszabály (11.) és a sűrű képernyő (14.): ezeket a detekciós naplóval érdemes ellenőrizni.

Jelölés: 👁 a felhasználó látja, ⚙ a háttérben működik.

## AI képernyővédelem (motor)

1. ⚙ **Testrész szerinti NMS:** egy doboz csak az azonos testrészű dobozokat nyomja el. Eddig egy erős „has” doboz elnyelhette az átfedő, gyengébb csupasz nemi szerv dobozt (`DetectionMath.greedyNms(group)`).
2. ⚙ A „portré” (arc melletti) téves riasztás szűrő soha nem nyomja el a csupasz nemi szervet / ánuszt.
3. ⚙ **Modell-ujjlenyomat:** a két ONNX fájl SHA-256-ja build-időben a `BuildConfig`-ba kerül; eltérő (sérült, rossz) fájlt a detektor nem tölt be, a másikat próbálja.
4. ⚙ **Önjavítás:** 5 egymás utáni sikertelen futás után a session eldobódik és a háttérben újratöltődik (addig a régi takarás marad).
5. ⚙ A bemelegítés mediánja (ms) mérve és tárolva.
6. ⚙ Rögzítve, miért az a modell fut (INT8 / FP32 gyorsabb / FP32 tartalék).
7. ⚙ **Android hőállapot** a hővédelemben: `THERMAL_STATUS_SEVERE` vagy rosszabb → azonnal 1 csempe.
8. ⚙ Hiszterézis: 2 csempe csak `MODERATE` alatt jön vissza.
9. ⚙ Energiatakarékos módban nincs 8 FPS-es mozgásgyorsítás (az 5 FPS alap marad).
10. ⚙ Alacsony akkunál (≤ 20 %, nem tölt) sincs mozgásgyorsítás.
11. ⚙ **Alakszabály:** a nagyon hosszú, vékony doboz (hosszabb oldal > 6× a rövidebb) szövegsor vagy banner, nem takar; a csupasz nemi szerv ≥ 0,80 kivétel (`MaskRules.SKIP_SHAPE`).
12. ⚙ **Görgetéstűrő megerősítés:** a gyenge találatot az előző képkocka akkor is megerősíti, ha ugyanaz a doboz görgetés miatt elmozdult (hasonló méret, max. egy dobozmagasság).
13. ⚙ Appváltáskor a változásfigyelő és az időbeli megerősítés nulláról indul: az előző app doboza nem erősíthet meg semmit az újban.
14. 👁 **Sűrű képernyő:** ha a takarások a képernyő több mint felét fednék (3+ takarás vagy explicit tartalom), egy nyugodt teljes takarás jelenik meg a foltok helyett.
15. 👁 Csupasz nemi szerv / ánusz köré szélesebb ráhagyás (25 %, max. a képernyő 10 %-a), hogy mozgás közben se villanjon ki a széle.
16. ⚙ **Egyszínű képkocka** (sötétedő képernyő, betöltő oldal) esetén a modell nem fut: akkukímélés, ugyanaz az eredmény.
17. ⚙ Napi „eltakarva” számláló a gyerek telefonján (legfeljebb 30 mp-enként egy), csak szám.
18. ⚙ A `PerfMetrics` sor kiírja az Android hőállapotát és az energiatakarékos módot.
19. ⚙ A detekciós napló új oka: `shape`.
20. ⚙ Távoli beállítás ETag-gel: változatlan `config.json`-ra a relé 304-et küld, óránként csak pár bájt.

## Billentyűzet: szövegfelismerés

21. ⚙ **Hasonmás betűk:** cirill és görög betűk latinra fordítva („kіll” cirill і-vel, „ѕеnd nudеѕ”).
22. ⚙ **Betűnként szétírt szavak:** „k i l l  y o u r s e l f”, „s.e.n.d n.u.d.e.s” is felismerve.
23. ⚙ Új bántó kifejezések: kiközösítés, „megvárunk suli után”, „mindenki rajtad nevet”, angol megfelelők.
24. ⚙ Új közeledés-jelek: privát csatornára hívás, „otthon vannak a szüleid?”, „érettebb vagy a korodnál”, üzenetek törlése.
25. ⚙ Gyenge jelek (csak más jellel együtt szólnak): „mit viselsz”, „küldj egy szelfit”.
26. ⚙ Személyes adat: „a snapem”, „az instám”, bankkártya említése.
27. ⚙ Irányítószám + nagyváros minta („1111 Budapest”).
28. ⚙ Bankkártyaszám minta (16 számjegy).
29. ⚙ Új önbántás-kifejezések („nem akarok felébredni”, „mindenkinek jobb lenne nélkülem”, „utálom magam”).

## Család, szinkron (háttér)

30. ⚙ **Valódi 7 napos képernyőidő** a heartbeatben (eddig mindig üres lista ment).
31. ⚙ A hét napot a telefon 15 percenként olvassa újra (7 lekérdezés), a mai napot mindig frissen.
32. ⚙ Akku (5 %-os lépésben) és töltés a heartbeatben.
33. ⚙ App verzió a heartbeatben.
34. ⚙ A napi „eltakarva” szám a heartbeatben.
35. ⚙ A szülő telefonja tárolja a gyerek telefonjának állapotát (`ChildStatus`); az „utoljára jelentkezett” a küldés ideje, nem a beérkezésé.
36. 👁 Értesítés a szülőnek, ha a gyerek akkuja 10 % alá esik (naponta egyszer, töltésnél nem).
37. ⚙ 30 napnál régebbi jelzések és lezárt kérések automatikusan törlődnek.
38. 👁 **Lejáró kérés:** 2 óra válasz nélkül → lejárt, a gyerek újra kérhet.
39. ⚙ A szülőnél az új kérés lejártnak jelöli a régit, ami még várt.
40. ⚙ Lejárt kérésre adott késői „Mehet” még érvényes, de csak egyszer.
41. ⚙ A kérés megválaszolása idempotens a tárolóban is (dupla jóváhagyás nem ad dupla időt).
42. ⚙ Időzített szünet üzenetben (`minutes`); a régi app 12 órát tart.
43. ⚙ Jövőbeli időbélyegű gyorsművelet (előresiető szülői óra) „most”-tól számít.
44. ⚙ Jövőbeli (> 5 perc) vagy egy napnál régebbi helyzet nem jelenik meg.
45. ⚙ A gyerek neve tisztítva (vezérlőkarakter, dupla szóköz, max. 30), bejövő üzenetben is.
46. ⚙ Megállapodás: max. 20 szabály, egyenként max. 140 karakter, üres szabály nincs (bejövőben is).
47. ⚙ Korlátok üzenetformátuma: hétvégi mezők, a napi keret 0–12 órára szorítva.
48. 👁 A telefon (tárcsázó) app soha nincs tiltva és nem számít bele az időbe: a Kék Vonal és a 112 mindig hívható.

## Korlátok

49. 👁 **Külön hétvégi időkeret** (szombat, vasárnap).
50. 👁 **Hétvégi pihenőidő kapcsoló:** péntek és szombat este szabad lehet.
51. 👁 Gyors keret-gombok: 1 ó, 1½ ó, 2 ó, 3 ó (hétköznap és hétvége).
52. ⚙ A hétvégi keret mindenhol érvényes: értesítés, widget, óra, jóváhagyó lap.

## Gyerek telefonja

53. 👁 Napszakhoz illő köszönés („Jó reggelt, Bence”).
54. 👁 Visszaszámláló két órával a pihenőidő előtt („Pihenő 21:00-tól · 1 ó 20 p múlva”).
55. 👁 **Sorozat:** „4 napja a kereten belül”.
56. 👁 Lejárt kérés üzenete és „kérhetsz újra”.
57. 👁 Futó képernyővédelem sora a „Ma” oldalon a mai takarások számával.
58. 👁 „Mit lát?”: a szülő képernyővédelmi beállításai (be/ki, appok, gyakoriság).
59. 👁 „Mit lát?”: a szülő által látott lista kiegészítve (akku, verzió, heti idő, takarások száma).
60. 👁 Új indokok a kéréshez: „Olvasok”, „Családi program”.
61. 👁 Értesítés, ha 5 perc maradt mára.
62. 👁 Értesítés 10 perccel a pihenőidő előtt.
63. 👁 A tiltó képernyő mutatja, mikor ér véget („Holnap 0:00-kor”, „Ma 7:00-kor”).
64. 👁 Kék Vonal gomb a tiltó képernyőn.
65. 👁 A kérés állapota TalkBacknek élő régióként szól.

## Szülő telefonja

66. 👁 **Heti oszlopdiagram** napi átlaggal, napi keret-jelöléssel, a keret feletti nap pirossal.
67. 👁 A hét legtöbbet használt napja.
68. 👁 A gyerek akkuja a „Ma” kártyán (töltés / alacsony ikon).
69. 👁 Figyelmeztetés, ha a gyerek telefonja 2 órája nem jelentkezett.
70. 👁 Figyelmeztetés a „Ma” oldalon, ha a képernyővédelem nem fut.
71. 👁 „Ma N alkalommal takart” sor.
72. 👁 Figyelmeztetés, ha a gyerek telefonján nincs használati hozzáférés.
73. 👁 Jelzés, ha a gyerek telefonján régebbi SafeFrame fut.
74. 👁 **Jelzés-előzmények** (30 nap) külön oldalon.
75. 👁 Szűrés témára az előzményekben.
76. 👁 Előzmények törlése megerősítéssel.
77. 👁 „ÚJ” címke a még nem látott jelzéseken.
78. 👁 Pötty a „Ma” fülön, amíg van nem látott jelzés (TalkBack is mondja).
79. 👁 **Szünet hosszának választása:** 30 perc, 1 óra, 2 óra, reggelig, kikapcsolásig.
80. 👁 Megállapodás: szabályötletek új szabályhoz.
81. 👁 Megállapodás: karakterszámláló.
82. 👁 A „Szabály hozzáadása” eltűnik 20 szabálynál.

## Beállítások és diagnosztika

83. 👁 **Csendes éjszaka:** 22–7 között csak a magas kockázatú jelzés szól.
84. 👁 Csak magas kockázatú jelzésről értesítés.
85. 👁 Rezgés be/ki az appban.
86. 👁 Ellenőrzés: a relé verziója.
87. 👁 Ellenőrzés: a gyerek telefonján futó verzió (régebbi-e).
88. 👁 Hibajelentés másolása (verziók, állapotok, idők; tartalom, név és azonosító nélkül).
89. 👁 Teljesítmény: bemelegítés és a modellválasztás oka.
90. 👁 Teljesítmény: csempék és p90.
91. 👁 Teljesítmény: a telefon hőállapota, energiatakarékos mód.
92. 👁 Teljesítmény: ma eltakarva.

## Dizájn

93. 👁 Borostyán időgyűrű a keret utolsó 10 %-ában (piros csak felette).
94. 👁 Ugyanez a haladásjelző sávon.
95. 👁 Kisebb oldalcím keskeny (< 360 dp) telefonon.
96. 👁 Halvány „SafeFrame” felirat a nagyobb fekete takarásokon (a takarás fekete marad).

## Relé 1.7.0

97. ⚙ `/health`: verzió 1.7.0 és üzemidő.
98. ⚙ Új `GET /ready`: az adatbázis is válaszol-e (503, ha nem).
99. ⚙ Biztonsági fejlécek minden válaszon (`nosniff`, `no-referrer`, `DENY`, alapból `no-store`).
100. ⚙ `x-request-id` minden kérésen, visszaküldve.
101. ⚙ Válaszidő-hisztogram (`safeframe_http_request_duration_seconds`).
102. ⚙ Párosítás-számláló lépésenként és eredményenként.
103. ⚙ Takarítás-számláló; a purge csak akkor naplóz, ha volt mit törölni.
104. ⚙ Szigorúbb limit a párosításra (20/perc/eszköz).
105. ⚙ ETag és 304 a `/app/android/config` és `/app/android/latest` válaszokon.
106. ⚙ `_comment` mező a `config.json`-ban az üzemeltetőnek (a telefon nem kapja meg).
107. ⚙ Üzenetlekérés: `more` jelzi, ha van még oldal.
108. ⚙ Egy napnál jövőbeli időbélyegű boríték elutasítva.
109. ⚙ Ismeretlen útvonalra JSON `not_found`.
110. ⚙ Detekciós összesítő CSV-ben (`?format=csv`).
111. ⚙ `shape` ok elfogadva és számolva.
112. ⚙ `RATE_LIMIT_PER_MINUTE` környezeti változó.
113. ⚙ Leállás 10 mp-es határidővel; második jelre azonnal kilép.

## Tesztek

- Android: 139 unit teszt zöld (új: `Release270Test`, `LimitPolicyWeekendTest`, bővített `FamilyActionsLocationTest`), a megosztott `docs/test-vectors/text-risk.json` 15 új kockázatos és 5 új ártalmatlan mondattal.
- Relé: 55 teszt zöld (új: `test/relay170.test.ts`).
- Telefonon ellenőrizni: hővédelem és akku (`adb logcat -s PerfMetrics`, új `Termál:` mező), alakszabály és sűrű képernyő a detekciós naplóval, heti diagram egy teljes hét után.
