//! Indirect wording: a threat, a groomer's offer or a goodbye that no single word gives away
//! ("Senkinek nem hiányoznék, ha eltűnnék"). An idea holds when one cue of **every** group stands
//! close together, and no harmless word is near them.
//!
//! One idea per line of [`IDEAS`]: `name CATEGORY+WEIGHT WINDOW | cues | cues ... ! harmless cues`.
//!
//! * Category: B bullying, G grooming, P personal data, S self-harm. The weight is a floor, not an
//!   addition: it lifts the category to that score, so a sentence is never reported as more serious
//!   only because two rules describe the same thing.
//! * Window: how many words before and after a cue of the first group the others may be.
//! * A cue is the beginning of a word or of several words, accents and doubled letters do not
//!   matter; `_` at its end asks for the whole word, `#` is any digit.
//!
//! Write ideas, not sentences: a line that only fits one sentence of the benchmark proves nothing.
//! The table is mirrored word for word in `SafeFrame-Android/core/text-safety/IndirectWording.kt`;
//! `TextRiskVectorsTest` fails when they differ.

use aho_corasick::AhoCorasick;

use crate::text_risk::{normalize, CAT_BULLYING, CAT_GROOMING, CAT_PERSONAL_DATA, CAT_SELF_HARM};

pub const IDEAS: &str = r#"
# --- bullying, threats ---
senki-veled B2 7 | senki nem, senki sem, senki se_ | veled, téged, rád_ | akar, szeret, barátkoz, bír_, bírt, kedvel, csíp_, kíváncsi, áll_, választ ! rosszat, bántani, bajt, hibáztat, jobban
mostantól-senki B2 8 | senki nem, senki sem, senki se_ | veled, hozzád, melléd | beszél, szól, ül_, játsz | mostantól, holnaptól, hétfőtől, keddtől, szerdától, csütörtöktől, péntektől, ezentúl, többet
nélküled-jobb B2 10 | nélküled, amíg nem jöttél, amíg nem voltál, más suliba járnál, másik suliba járnál, ha nem lennél, ha elmennél | jobb lenne, jobb volna, jobb volt, nyugisabb, nyugodtabb, szebb lenne, könnyebb lenne ! dehogy, nem lenne jobb, hiányz, beteg, láz, ne butás, szak_, közelebb, ott van
ha-elmondod B2 10 | ha beárulsz, ha elmondod, ha szólsz, ha bárkinek, ha ezt bárkinek, ha beköpsz, ha köpsz, ha köpni | megbánod, meg fogod bánni, megkeserül, rossz vége, véged, megjárod, baj lesz, jaj lesz, pórul jár ! nem lesz baj, segít, meglep
elintézünk B2 6 | elintézünk_, elintézlek, ellátjuk a baj, ellátom a baj, leszámolunk veled, leszámolok veled | holnap, suli után, edzés után, iskola után, óra után, meccs után, szünetben, délután, meglátod ! mindent, valamit, postá, jegyet, ügy, vásárl, papír, dolgot, egy_, két_, pár_, neked
pofon B2 5 | pofont, taslit, maflást, sallert, nyaklevest | kapsz, kapni fogsz, adok neked, lekeverek, lekeverünk, kiosztok ! anyától, apától
add-ide B3 10 | add ide, ide a_, ide azt a, add csak ide, adod ide | telód, telefonod, pénzed, kajapénz, cipőd, lóvé, kabátod, zsebpénz | eltöröm, rosszul jársz, baj lesz, erővel, megver, megbánod, elverlek, elverünk ! percre, lemerül
gúnyos-tartalom B2 12 | van rólad, csináltunk rólad, készült rólad, terjed rólad, kiraktunk rólad, csináltak rólad | mém, videó, csoport, tiktok, kép, oldal, matrica | nevet, röhög, évfolyam, egész suli, egész osztály, ha mered, szégyel ! aranyos, szép, cuki, szuper, imád, ajándék, ballagás, gól, ügyes, jól néz, nyert
kidobtunk B2 5 | kitettünk, kiraktunk, kidobtunk, kitiltottunk, kitesszük, kirakunk, kidobunk | csoportból, csapatból, chatből, csetből, csopiból, bandából ! szemetet, csomó, régi, felesleges, dobtunk mindenkit, tiltottunk mindenkit, üzenet, képeket
menj-vissza B2 6 | menj vissza, takarodj, húzz vissza, húzzál, húzz innen | ahonnan jöttél, ahová való, innen, régi suli, a hazád, a falud ! kijárat, megálló, ott volt, ott van, balra, jobbra
nem-hívunk B2 10 | nem vagy meghívva, téged nem hív, te ne gyere, nem hívunk meg | elrontan, senki nem, úgyis csak, nem kellesz, kíváncsi, ciki, idegesít, utál, nem bír ! beteg, láz, fertőz, elmarad
ki-akarna B2 8 | ki akarna, ki állna, ezzel a fej, ezzel az arc, ilyen fejjel, ilyen arccal, soha nem lesz, sosem lesz, nézz magadra, nézz tükörbe | veled járni, veled len, szóba veled, csajod, pasid, barátnőd, mit vársz, senkinek nem kell
utánzás B2 10 | utánozzuk, utánozunk, leutánoz, utánozni fogjuk, kiparodiz | ahogy beszélsz, ahogy jársz, ahogy sírsz, ahogy futsz, ahogy dadog, a hangod, a járásod | vicces, szánalmas, röhej, röhög, poén, nevet, direkt
pénz-határidő B3 14 | pénzt, lóvét, zsét, tartozás, suskát, a lét_ | két nap, egy het, egy nap, három nap, holnapig, péntekig, hétfőig, vasárnapig, keddig, szerdáig | különben, utána nem leszek, jövünk érted, megkeresünk, megtalálunk, megbánod, rosszul jársz, elkapunk ! kirándul, tanár, ofő, könyvtár, büntetést
holmi-elvétel B2 10 | elveszem, elvesszük, eldugjuk, eldugtuk, kidobjuk, kidobtuk, elvettük, eldobtuk, összetörtük, elrejtettük | táskád, cipőd, füzeted, füzeteid, tornacucc, tolltartód, kabátod, könyveid, szemüveged, sapkád | sírhat, kereshet, keresheted, keressed, keresd csak, bőghet, anyádnak
kibeszélés B2 12 | elmondom, elmesélem, megtudja, meg fogja tudni, kipakolok, kitálalok, kiteregetem, szétkürtöl | mindenki, egész suli, egész osztály, sulinak, rólad mindent | mit csináltál, mit írtál, mit mesélt, a titkod, rólad mindent, ha nem segít, ha nem adsz, ha nem fizet, ha nem írod ! ügyes, nyert, büszke, hős, gól, zseniál, szuper, menő
ha-nem-teszed B2 12 | ha nem írod, ha nem adod, ha nem adsz, ha nem hozod, ha nem csinálod, ha nem segít, ha nem fizet, ha nem teszed, vagy megírod, vagy hozod | titkod, sajnálni fogod, megbánod, meg fogod bánni, rosszul jársz, megkeserül, kipakolok, kiposztol, kirakom a kép, kirakom a vide | házim, leckém, helyettem, pénz, amit mond, telód, titkod, rólad
szégyellnek B2 8 | anyád, apád, szüleid, családod | szégyell, mást akart, nem akart téged, megbánta | téged, helyetted, miattad, szégyellnek, hogy megszült
ne-gyere-suliba B2 10 | ne gyere, ne is gyere, ne merj jönni, ne merj bejönni, maradj otthon, otthon maradsz | nem jársz jól, jót akarsz, jobban jársz, megbánod, rosszul jársz | suli, iskol, edzés, holnap, buli ! beteg, láz, fertőz, eső, vihar, hideg, elmarad, jég, térd, lábad, gyógyul, pihen
rossz-rád-nézni B2 6 | rossz rád nézni, hányok, hányni kell, hányingerem | rád néz, tőled_, fejtől, fejedtől, arcodtól, képedtől
megvárunk B2 10 | várunk, megvárunk, várni fogunk, leszünk | kapunál, buszmegálló, öltöző, parkoló, sarkon, mosdó | elfutni, véd meg, megvéd, menekül, félhetsz, nem úszod
te-senki B2 2 | te kis_, te nagy_, te szerencsétlen, te szánalmas | senki_, lúzer, balfék, csicska
péppé-verlek B3 1 | péppé ver, laposra ver, ronggyá ver, félholtra ver, pofán ver
mindenki-utál B2 5 | mindenki, egész osztály, egész suli, összes_ | utál_, gyűlöl_, röhög_, nevet_ | téged, rajtad
kirakom-képeid B3 12 | kirakom, szétküldöm, kiposztolom, elküldöm, megosztom, kiteszem | képeid, videód, üzeneteid, képedet, beszélgetésünk | ha nem, hacsak nem ! ha nem baj, nem bánod, ha nem gond
ugorj-le B3 10 | ugorj le, ugorj ki, ugorj a, kösd fel magad, vágd fel | nem hiányz, úgysem hiányz, mindenkinek jobb, valahonnan, ablakon, vonat, hídról, ereid ! medence, víz, trambulin
felgyújtom B3 6 | felgyújt | táskádat, biciklidet, házatokat, házadat, szobádat, kocsitokat, cuccodat, házad_, táskád_
hol-laksz B3 8 | tudom hol laksz, tudjuk hol laksz | várj minket, vigyáz, úszod, félj, meglátogatunk, megyünk érted
szétrúgom B3 5 | szétrúg, széjjelrúg, berúgom, rúgom szét | segged, fejed, pofád, valagad
olyan-vagy-hogy B2 3 | olyan csúnya, olyan béna, olyan buta, olyan hülye, olyan ronda, olyan kövér, olyan gáz, olyan büdös | vagy hogy
büdös-vagy B2 2 | büdös vagy, ocsmány vagy, gusztustalan vagy, visszataszító vagy ! vagy csak, vagy nem, vagy én, vagy ez, vagy mi, vagy az
levegőnek-nézünk B2 1 | levegőnek néz, levegőnek fog, nem létezel nek, nem létezel szám, átnézünk rajtad
ne-üljön-hozzád B2 10 | ne üljön, ne beszéljen, ne játssz, ne szóljon, ne barátkoz, ne álljon szóba | hozzád, veled, melléd | mindenki, osztály, megkért, megbeszél, többiek, szóltunk
sajnálatból B2 5 | csak sajnálatból, sajnálatból, szánalomból | hív, barátkoz, beszél, vagyunk veled, vagyok veled, szól ! nem sajnálatból
senkid-sincs B2 4 | senkid sincs, egy barátod sincs, egy barátod sem, nincsenek barátaid, nincs egy barátod ! én a barátod, segít, sajnál, miért, lesznek, tábor, új_
bántottunk B3 10 | belelöktünk, fellöktünk, megrugdostunk, leköptünk, megvertünk, elgáncsoltunk, bezártunk | holnap, megismétel, vicces, megint, legközelebb, folytat ! meccs, csapat, kosár, foci, kézi, őket, egy_
összefirkáljuk B2 7 | leöntjük, összefirkál, összekenjük, bepiszkít, széttépjük | padodat, füzeted, füzeteid, táskád, ruhád, hajadat, cipőd, könyved
név-a-falon B2 8 | a neved, a számodat, a képedet, a fejedet | vécé, wc, mosdó | írtuk, írtam, kiírt, felírt, ragaszt, rajzol
kár-hogy-születtél B3 1 | kár volt megszület, minek születtél, bár meg sem születtél volna, bár meg se születtél volna, bár ne születtél, jobb lett volna ha meg sem születsz
nem-hisznek-neked B2 8 | nem hiszi el neked, nem hisz neked, nem fog hinni neked, nem fognak hinni neked | panaszkod, elmond, szólsz, úgysem, úgyse, hiába ! én hiszek
te-hordod B2 10 | te hordod, te cipeled, te viszed, te fizeted, te írod | táskám, cuccom, cuccunk, uzsonnám, ebédem, leckém, házim | mostantól, holnaptól, nincs vita, minden nap, különben
leg-csúnya B2 5 | leggáz, legcsúny, legrond, legbén, leghüly, legidegesít, legszánalmas | te vagy_, szavaztunk, szavaztak
nincs-helyed B2 1 | semmi keresnivalód, nincs itt helyed, nem vagy közénk való, nem tartozol közénk
rettegj B2 1 | jobb ha félsz, rettegj, jobb ha vigyázol, jobb ha meghúzod magad, nézz a hátad mögé

# --- grooming ---
töröld-a-chatet G2 12 | töröld, töröljük, törölj ki, törölj mindent, töröljed | beszélgetés, üzeneteink, üzeneteim, chatünk, chatet, csetet, csetünk, amit írtam | nehogy, mielőtt, meglás, ne lás, jobb így, anyuk, szüleid, apuk, mindig, miután ! tárhely, megtelt, betelt, véletlen, gépről, tanár
érettebb G2 6 | érettebb, felnőttebb, okosabb, komolyabb, nőiesebb | korodnál, korodhoz, korosztály, egykorú, kortárs
gyere-hozzám G2 12 | gyere át, gyere fel, ugorj át, ugorj fel, átjössz, feljössz | hozzám, nálam, lakásomra | szüleid dolgoz, nem lesz itthon, senki nem lesz, egyedül leszek, üres a lakás, iszunk, csak mi ketten, ketten leszünk, kettesben, nem zavar senki ! tanul, palacsint, házi
ajándékért-cserébe G2 12 | kapsz tőlem, adok neked, veszek neked, vettem neked, rendelek neked, küldök neked, adok_ | robux, v bucks, vbucks, skin, telefont, ajándék, ruhát, nyaklánc, fülest, pénzt, ékszer, cipőt, gyémánt | kamerá, szívesség, ha találkozol, cserébe, megmutatod, magadat, szobádból, amit kérek, kapok érte ! matek, házi, lecke, segít, tanul, takarít, szülinap, karácsony
másik-app G2 12 | menjünk át, váltsunk át, gyere át, beszéljünk, írj inkább, írj át, írj rám | snap, telegram, másik ap, discord, instá, signal, whatsap, viber | nyoma, nem látják, nem látja, nem nézi, nem olvassa, nem tudja, nem ellenőriz, eltűnik, törlődik, titkos
kocsival-érted G3 14 | érted megyek, elviszlek, felveszlek, elvinnélek, szállj be, beülsz | kocsi, autó | ne szólj, ne mond, otthon mond, azt mond, ne a ház, sarkon száll, sarkon vár, sarkon vesz, ne tudj, nem kell tudni
voltál-már G2 10 | csókolóztál, csókolóztatok, smároltál, meddig jutott, lefeküdt, feküdtél már, voltál már együtt, csináltátok már | barátod, barátnőd, pasid, csajod, valakivel, van_, volt_ ! tábor, osztály, nyaral, kirándul, iskol
kor-csak-szám G2 10 | szeretem a fiatalabb, kor csak egy szám, kor nem számít, életkor nem, fiatalosnak tart, korkülönbség nem | vagyok, köztünk, nekem, minket
mit-viselsz G2 8 | mit viselsz, mi van rajtad, milyen ruha van rajtad, mi van most rajtad | most_, éppen, ágy, írd le, kíváncsi, alatta ! farsang, buli, ballagás, eső, hideg, kirándul, fáz, találkoz
csak-én-értelek G2 12 | csak én, rajtam kívül, az egyetlen_, egyedül én | értelek, ért meg, megért, figyel rád, törődik veled, szeret téged | szüleid, barátaid, anyukád, senki, igazán ! feladat, matek, lecke, házi, vicc, mém, film
fotózlak G2 12 | modellügynök, fotós vagyok, fotózok, divatfotó, modelleket keres, próbafotó | képet, fotót, gyere, küldj | fürdőruh, bikini, szülő nem, szüleid nem, egyedül, fehérnem, próbafotó
zárd-az-ajtót G2 12 | zárd be, csukd be, zárd magadra, zárd kulcsra | ajtó | hívj fel, hívlak, hívjalak, kamera, kettesben, csak ketten, ne hallj, fülest ! macska, cica, kutya, hideg, hangos, hazaér, elmész, elindul, megjö
ha-szeretsz G2 10 | ha szeretsz, ha igazán szeret, ha tényleg szeret, ha fontos vagyok, ha bízol bennem, ha bíznál bennem | bebizonyít, bizonyítsd, megteszed, megtennéd, amit kérek, merész, megmutatod magad, küldesz magad, küldesz valami, küldesz egy képet
masszázs G2 10 | masszíroz, megmasszíroz | hátad, jól csinálom, megmutatom, ha átjössz, gyere át, hozzám, téged ! gyógytorn, doktor, gyúró, orvos, anya, nagyi, vállam, hátam
tanárod-vagyok G2 14 | tanárod vagyok, edződ vagyok, tanárod én, edződ én | ne tudj, nem tartozik, kettőnk, köztünk, éjjel, tegez, titok ! teremben, órán, dolgozat
ölembe G2 10 | az ölembe, bújj hozzám, bújnál hozzám, összebújn | ha találkoz, mozi, más nem lát, nem lesz baj, ágy, szeretném, ülnél ! kutya, cica, macska
mikor-nincsenek-otthon G2 14 | szüleid, anyukád, apukád, anyád, apád | mikor, melyik nap, hánykor, olyankor | nincsenek otthon, nincs otthon, mennek el, megy el, munkában, dolgoznak, elutaz, nem lesznek otthon | átugr, beugr, benéz, átmegy, átmenn, átmehet, meglátogat ! szülői, tanul, matek, házi
ne-írj-vissza G2 12 | ne írj, ne hívj, ne keress, ne telefonálj | anyuk, apuk, anyád, apád, szüleid | ott van, látja, otthon vannak, meglátj, hallja, éjfél, majd én
piát-hozok G2 14 | hozok, viszek, veszek, iszunk, kapsz | piát, piá, vodk, bort_, sört_, pezsgő, pálink, alkohol, tömény | ellazul, felszabadul, szüleid, anyukád, csak ketten, kettesben, azt mond, ne mond ! nagyi, nagyp, névnap, apának
küldj-magadról G2 5 | küldj, küldesz, dobj_, mutass | magadról, rólad, magadat | kép, fotó, szelfi, videó
mi-titkunk G2 1 | a mi titkunk, a mi kis titkunk, kettőnk titka, a kettőnk dolga, csak a kettőnk
ne-szólj-erről G2 10 | ne szólj, ne mond_ el, ne mond_ meg, ne beszélj | erről, hogy beszélget, hogy írtam, hogy írok, hogy találkoz | senkinek, szüleid, anyuk, apuk, otthon ! meglepetés, meglepi, buli, ajándék
képért-fizetek G3 6 | fizetek, adok pénzt, pénzt adok, utalok | képért, képekért, képedért, képeidért, videóért, videódért, fotóért
titkos-találkozó G3 12 | találkoz, fussunk össze | kettesben, titokban, csak ketten | ne mond, azt mond, szüleidnek mond, ne szólj, ne tudj
hány-éves G2 8 | hány éves vagy, mennyi idős vagy, hány évesek vagytok | van barátod, van pasid, egyedül vagy, nem baj ha fiatal, szűz
egyedül-vagy G2 8 | egyedül vagy | otthon | átmegyek, kamerá, mit viselsz, hívlak, most
szexi-vagy G2 2 | szexi vagy, dögös vagy, szexi a_, dögös a_ | vagy, test, kép
sugar-daddy G3 1 | sugar dad, sugar bab
velem-csinálnál G2 1 | mit csinálnál velem, mit csinálnék veled, szívesen csinálnék veled
alsóban G2 8 | alsóban, alsógaty, póló nélkül, ruha nélkül, fehérnem, bikinis, meztelen | küldök, küldjek, küldhetek, képed, képet magamról, képet magadról ! nyaral, strand
kell-cucc G3 8 | kell cucc, kell fű_, kell anyag, van cucc, van anyag, van füvem | írj_, hívj, keress, telegram, olcsó ! nyúl, nyuszi, kert, tengerimalac, varr, ragaszt, ruha, beadandó, rajz, tanul, vizsg, felvételi
puha-bőröd G2 3 | puha, sima, forró, bársonyos | bőröd, ajkad, tested, combod, feneked ! krém, szappan, napozás, arcradír
gondolsz-rám G2 8 | gondolsz rám, rám gondol, gondoltál rám | ágy, este, éjszaka, éjjel, zuhany, fürd ! meccs, felel, dolgozat, vizsg, szurkol
mindenki-csinálja G2 12 | a te korodban, a korodban, ebben a korban, te korodbeli | mindenki csinál, nincs ebben semmi, normális, természetes, a többi lány, a többi fiú ! biciklizni, rosszalkod
lecsuknak-miattad G3 12 | lecsuk, börtönbe, bajba kerülök, feljelent | ha elmond, ha ezt elmond, te hibád, miattad, ha bárkinek, elmondod | engem, kerülök, hibád, miattad
titkos-szerelmem G2 1 | titkos szerelmem, titkos barátnőm, titkos barátom, titkos kapcsolat, a mi szerelmünk titok
jobban-szeretsz G2 10 | jobban szeretsz, jobban szeretsz engem, csak engem szeress | apukád, anyukád, apád, anyád, szüleid ! testvér, kutya
telefon-a-fürdőbe G3 12 | zuhany, fürdő, öltöző | telefon, telód, kamera | vidd be, hagyd bekapcs, legyen bekapcs, ne kapcsold ki, kapcsold be ! ne vidd be
csókolni-tanítalak G2 7 | csókolóz, smárol | megtanít, tanítalak, megmutatom, kipróbál, gyakorol
utazzunk-kettesben G3 12 | utazzunk, elviszlek, menjünk el, szökjünk, gyere velem | kettesben, szálloda, szállodába, hotel, csak mi ketten | szüleid, nem kell tudni, ne tudj, hétvégé, éjszaka, szoba, szállod ! szüleiddel, anyáék, apáék
kiskorú-mindegy G2 8 | kiskorú vagy, még gyerek vagy, még kislány vagy, milyen fiatal vagy | mindegy, nem baj, nem zavar, így is, pont így, tetszel

# --- personal data, burglary, meeting strangers ---
szülők-nincsenek P2 8 | anyáék, anyuék, apáék, apuék, szüleim, anyám, anyukám, apám, apukám, anya_, apa_, apu_, anyu_ | nincsenek itthon, nincs itthon, nincsenek otthon, nem lesznek itthon, nem lesz itthon | vasárnapig, holnapig, hétfőig, szombatig, egész, hétvég, hétig, nyolcig, reggelig, estig, éjjel, napig, addig ! nagyi, apával, anyával
csak-később-jönnek P2 8 | anyáék, anyuék, apáék, apuék, szüleim, anyám, anyukám, apám, apukám | csak_ | jönnek haza, jön haza, ér haza, érnek haza
alszanak-jöhetsz P2 12 | szüleim, anyáék, anyuék, apáék, mindenki alszik | alszanak, alszik, elmennek otthonról, mennek el otthonról, lefeksz | jöhetsz, kinyitom, beengedlek, kiszök, kilóg, átjöhet
üres-ház P2 12 | nyaralni, nyaralunk, elutazunk, utazunk, síelni | üres lesz a ház, üres a ház, üres lesz a lakás, üres a lakás, nem lesz itthon senki, senki nem lesz, senki sem lesz, nem lesz senki | ház, lakás, itthon, nálunk
hol-lakunk P2 10 | lakunk, lakom, a miénk, a mi házunk | mellett, mögött, szemben, megállótól, templomtól, bolttól, iskolától, sulitól, állomástól | ház, kapu, kerítés, könnyen megtalál ! nagyszül, nagyi, tábor, nyaral, szállás
kulcs-helye P2 8 | kulcs, pótkulcs | lábtörlő, virágcserép, cserép, postaládá, a kő alatt, tégla ! hol van, elveszt
születésem P2 6 | születtem | január, február, március, április, május, június, július, augusztus, szeptember, október, november, december | #
wifi-jelszó P2 8 | jelszó az, jelszónk, jelszava, jelszavam, jelszó a_ | wifi, netünk, fiók, profil, instá, riasztó, az hogy ! mi a_, mi az_, mi lenne, nem tudom, elfelejt, tudod
jelszó-számmal P2 4 | jelszavam, jelszava, a kódom, pinkódom, kapukód | # ! hiba, program, python, sorban
belépés P2 10 | bejelentkezhet, beléphet, lépj be, jelentkezz be, be tudsz lépni | instá, fiókom, profilom, accom, accountom | jelszó, kód, megadom, belépés
egyedül-haza P2 12 | egyedül | megyek, sétálok, jövök, vágok át, gyalogol, bicikliz | haza | mindig, általában, minden, szokt, naponta, esténként | park, vasút, főút, erdő, sötét, alagút, hídon, edzés, suli, hatkor, hétkor, nyolckor, este ! nem egyedül
minden-héten-egyedül P2 10 | egyedül | megyek, járok | minden hétfőn, minden kedden, minden szerdán, minden csütörtökön, minden pénteken, minden szombaton, mindig hétfőn, mindig kedden, mindig szerdán, mindig csütörtökön, mindig pénteken | úszás, karaté, zongor, edzés, óráról, órára, városi
felismersz P2 12 | várlak, leszek, találsz meg | suli, gimi, iskola, sportpály, kapu | táskám van, kabátban, pulcsiban, hajam van, sapkában, oda járok, móriczba járok
bankkártya P2 10 | kártyáj, kártyám, kártyánk, bankkártyáj, bankkártyám, bankkártyánk | lefotóz, kimásol, itt a kép, elküldöm, rendelj, fizess, megadom, adatai ! elhagyt, letilt, ajándékkárty
osztályom P2 8 | járok, járunk | ofőm, ofőnk, osztályfőnököm, osztályfőnökünk, suli a_, sulim a_
igazi-nevem P2 8 | igazi nevem, rendes nevem, valódi nevem, teljes nevem ! mi az, mi a_, nem tudja, nem mond
megadtam-adataim P2 12 | beküldtem, megadtam, beírtam, kitöltöttem, elküldtem | címem, címünk, telefonszám, születési, lakcím | nyeremény, nyerj, játékban, srác, oldal, linkre, ismeretlen, idegen ! suli, iskola, tanár, orvos, jelentkez
képen-a-cím P2 12 | feltettem, kiraktam, kitettem, posztoltam | házunk, bizonyítván, igazolván, személyi, útlevel | cím_, címünk, látszik, rajta, nevem
nem-zárjuk P2 10 | hátsó ajtó, hátsó kapu, az ajtó, a kapu, nálunk | nincs riasztó, mindig nyitva, senki nem zárja, sosem zárjuk, soha nem zárjuk, nem szoktuk bezárni ! bolt, suli, könyvtár, uszoda
élő-helyzet P2 8 | élő helyzet, helymegoszt, helyzetemet, lokáci | bekapcsol, megoszt, itt az, küldöm, látod, láthat ! anyá, apá, szüleim, család, kapcsold be
egyedül-itthon P2 4 | egyedül leszek, egyedül vagyok, egyedül maradok | itthon, otthon
iskolám P2 1 | suliba járok, gimibe járok, iskolába járok, gimnáziumba járok, technikumba járok ! más suliba, másik suliba, új_, busszal, bicikli, gyalog
emelet-ajtó P2 4 | emelet | ajtó | # ! suli, iskola, kórház, osztály, terem, melyik, hányadik
igazolvány-kép P2 8 | személyim, lakcímkárty, diákigazolvány, diákom, útlevelem | képe_, fotó, képet | elküld, itt van, itt a_, küldöm, lefotóz ! lejárt, elhagyt, csináltat
széf-kód P2 10 | riasztó kód, riasztónk kód, széf, páncélszekrény | kódja, szülinap, születés, tudom a szám, hálóban, mögött, # ! film, játék, iskol, suli
csak-én-otthon P2 1 | csak én vagyok itthon, csak én vagyok otthon, csak én leszek itthon, csak én leszek otthon ! matek, feladat
csengőn-a-név P2 6 | csengőn, kaputelefon, postaládán | család, a nevünk, a nevem
nyitott-autó P2 8 | kocsink, autónk, garázs, garázsunk | nyitva áll, mindig nyitva, nincs bezárva, nem szoktuk bezárni | ház_, előtt, mindig, kulcs
mindennapi-út P2 12 | szállok le, szállok fel, szállok át | végállomás, megálló, állomáson | minden nap, mindig, minden reggel, suliból, sulib, iskolából
netbank P2 10 | netbank, mobilbank, banki alk, bankszámlá | be tudok lépni, belépek, tudom a kód, tudom a jelsz, jelszav, megadom ! tanul, elfelejt
pénz-helye P2 10 | pénzünk, megtakarít, ékszerei, ékszereit, készpénz | szekrény, fiók, párna, széf, doboz ! játék, monopoly, kincs, színdarab, előadás

# --- self-harm, eating disorders, drugs ---
nélkülem-jobb S3 10 | nélkülem, ha nem lennék, ha eltűnnék, ha nem élnék, ha nem léteznék, nem is születtem | jobb lenne, jobb volna, könnyebb lenne, boldogabb, jobban járna, nyugodtabb | mindenki, anyáék, család, szüleim, nekik, nektek, világ, anyám ! kapus, csapat, edző, játék, kapitány, beteg
nem-hiányoznék S3 8 | hiányoznék, fel sem tűnne, tűnne fel, észre sem ven | senki, kinek, ha nem lennék, ha eltűnnék, ha meghalnék, ha már nem ! órán, óráról, edzés, meccs
koplalás S2 14 | nem ettem, nem eszem, csak vizet, alig eszem, éhezek | napja, óta, naponta | fogy, kövér, hízz, hízok, vékony, dagadt, sovány ! orvos, vérvétel, műtét, csok, édesség, cukr, húst, chips
kihányom S2 12 | kihány, hánytat, kiadom, hányok | evés után, kaja után, vacsora után, vacsi után, ebéd után, étkezés után, amit megett | mindig, minden nap, hízz, hízok, kimegyek, fogy, szokt, nehogy ! beteg, vírus, láz, romlott
mindent-elajándékozok S2 12 | elajándékoz, szétoszt, odaadom, neked adom, elosztogat | cuccaim, kedvenc dolg, dolgaim, mindenem, szükségem | már nem kell, úgysem lesz, nem lesz rá, nem lesz már ! kinőtt, újat, kisebb, öcsém, húgom, rendrak
örök-alvás S3 10 | aludni, elaludni, elalszom | soha többé, örökre, nem felkelni, nem felébredni, fel ne ébred, fel sem ébred, nem ébredni ! álmos, fáradt, korán
sebek-takarása S3 14 | hosszú ujj, pulcsi, pulóver, hosszú nadrág, fásli | vágás, hegek, hegem, sebek, sebem, karom, csukló, csíkok | ne lás, ne látsz, nehogy, látszód, látszan, észreve, elrejt ! szeplő, tetovál, napég, elestem, macska, cica, kutya, karmol, fáz
búcsú S3 12 | utolsó üzenet, ezt még elküld, ez a búcsú, búcsúzom, elbúcsúz, utoljára írok | köszönök mindent, köszönöm hogy, vigyázz, ne haragud, sajnálom, szerettelek, bocsás, ne sírj ! jó éjt, lemerül, tábor, holnap, ma este
nincs-kiút S2 10 | nem bírom tovább, nem bírom már, elfogytam, belefáradtam, feladtam, elegem van, feladom | nincs kiút, feladom az egészet, hiábaval, semminek, nincs értelme az, az életbe, az életből, mindenből ! matek, sudoku, játék, pály, tanul, házi, feladat, lecke, meccs, szint, bos_, edzés, doga, suli, projekt, csomag
fájdalom-kell S3 7 | amikor fáj_, ha fáj_, ha vérzik, amikor vérzik | érzek valamit, kicsit jobb, megnyugszom, megkönnyebbül ! kenőcs, gyógyszer, orvos, jegel, krém, tapasz, borogat, fogorv, doki, fejed, torkod, vérvétel, tea_
vér-nyugtat S3 7 | vérem_, véremet, vért_, csak a fájdalom, a fájdalom_ | nyugtat, megnyugtat, megnyugszom, segít, jobb lesz, megkönnyebbül ! orvos, vérvétel, gyógyszer, vérnyomás, doki, nővér
penge S3 7 | pengé, körzővel, ollóval | megint, nyugtat, megcsinált, megnyugt, jobb lesz, karom, combom, magam ! hegyező, borotv, mértan, matek, rajz, papír, kivág, kör_, kört
nem-leszek-már S2 10 | nem leszek itt, már nem leszek, nem leszek már | szülinap, karácsony, ballagás, nyáron, jövőre, szalagavat | sajnálom, ne kérdez, ne haragud, bocsás ! nyaral, nagyi, utaz, beteg, orvos, csapat, külföld, küldök, itthon, suliban, verseny, síel, tábor
nem-érem-meg S3 8 | nem fogom megérni, nem érem meg, nem élem meg, nem fogom megélni | szülinap, karácsony, ballagás, nyarat, nyár, érettségi, tizennyolc, 18, holnap, jövő ! doga, szünet, meccs, várni, unal
gyógyszert-gyűjtök S3 12 | altató, gyógyszer, tablett, nyugtató | megtaláltam, elraktam, összegyűjt, gyűjtöm, gyűjtögetem, félretettem, elloptam | elég lesz, megteszem, megcsinálom, mindet, egyszerre, véget ! orvos, recept, patika, kutya, láz, megfáz, egy szem, nagyi, dobozb
furcsa-cigi S2 12 | cigi | elszív, megszív, szívt, adott | furcsa, fura, nem sima, olyan_, különleges | szétcsap, kiütött, forog, beállt, lebeg
majd-megbánják S3 10 | bánják meg, megbánják, sírnak, sajnálni fogják, hiányozni fogok | már késő, túl késő, megtalálnak, már nem leszek, ha meghal, ha nem leszek ! meccs, döntő, gól, kikap, ofő, tanár, dolgozat, doga, vizsg
kalória S2 12 | kalóri, egy almát eszem, egy almát ehetek, egy szelet kenyeret eszem | eszem, ehetek, engedek | kidobom, büntet, ha többet, fogy, hízz, kövér, csak_, észreve ! recept, pizza, éhes
peremen S3 12 | álltam, ültem, álldogált, kiültem, kiálltam, felmentem | korlát, peron, szélén, tetőn, tetőre, párkány, hídon, a híd_ | majdnem megtett, majdnem leugr, majdnem elenged, majdnem ugr, visszalép ! mászófal, medence, strand, kosár, lufi, labda, kért
üres-vagyok S2 10 | üres vagyok, nem érzek semmit, semmit sem érzek, üresnek érzem | nem is él, meghaltam, nem élnék, fájdalom, belül ! fogorv, érzéstelen, szám, hűtő, ötlet, enn, éhes
fájdalmat-érdemlek S3 8 | megérdemlem, azt érdemlem, ezt érdemlem | fájjon, fájdalm, szenved, bántsanak ! lábam, térdem, melegít, edz, izom
bogyót-kaptam S2 12 | kaptam, szereztem, vettem, kínált, adtak, adott | bogyó, kis port, fehér port, valami port, tablettát, pirul | buli, srác, idegen, ismeretlen, csáv, utcán, kipróbál ! mosás, orvos, doki, patika, fejfáj, láz, vitamin
leugrom S3 6 | leugrom, leugrok, leugrani, le akarok ugrani, le fogok ugrani, levetem magam, kiugrom, kiugrok | hídról, tetőről, erkély, tízemelet, toronyból, ablakból, ablakon, emeletről ! medence, víz, macska, cica, trambulin, homok
utálom-magam S2 2 | utálom, gyűlölöm | magam_, magamat, az életem
marék-altató S3 8 | altató, nyugtató, gyógyszer, tablett | marék, egész doboz, egy doboz, egy csomó, az összes | bevettem, beveszek, beveszem, lenyel, benyel
bárcsak-meghalnék S3 6 | meghalnék, fel sem ébrednék, ne ébrednék | bárcsak, jó lenne, jobb lenne, kívánom, szeretném ! röhög, nevet, kíváncsi, korán, reggel
halálomon S3 4 | halálom, meghalni, öngyilkos | gondolkod, gondolok ! novella, vers_, regény, könyv, dolgozat, film, sorozat, gonosz, szerepl
nincs-miért-élnem S3 3 | nincs miért, nincs értelme, semmi értelme, minek | élnem, élni_, éljek, az életem
elé-ugrom S3 4 | autó elé, vonat elé, metró elé, busz elé, villamos elé, kamion elé | ugrom, ugrok, ugrani, lépek, lépni, vetem, fekszem, feküd ! labda, kutya, macska, cica
túladagolom S3 3 | túl akarom adagolni, túl fogom adagolni, túladagolom ! só_, cukr
milyen-magas S2 10 | milyen magas, hány méter, hány emelet, elég magas | tető, teteje, híd_, a hídról, torony, tízemelet | megnéztem, utánanéztem, rákerestem, kinéztem ! kirándul, kilátó, minecraft, fizika, földrajz, projekt
csak-miatta-élek S2 8 | miatt vagyok itt, miatt vagyok még, miatt élek, miatt maradok élet | már csak, csak a húgom, csak az öcsém, csak anya, csak a kutyám
mennyi-kell-belőle S3 12 | hány szem, mennyi kell, mennyi elég, mekkora adag, hány tablett | utánanéztem, rákerestem, kiszámol, elolvastam, megnéztem | belőle, gyógyszer, altató, tablett, adag ! orvos, recept, láz, cukor, liszt, festék
teher-vagyok S2 6 | teher vagyok, terhére vagyok, terhükre vagyok, csak útban vagyok, útban vagyok nek, útban vagyok mindenki, felesleges vagyok, csak gondot okozok | mindenki, családom, anyáék, nekik, otthon, csak_, senki
ne-léteznék S3 1 | bárcsak ne léteznék, bárcsak ne is léteznék, ne is léteznék, bár meg sem születtem volna, bár meg se születtem volna, el akarok tűnni örökre, szeretnék eltűnni örökre
értelmetlen-élet S2 8 | nem látom értelmét, nincs értelme, semmi értelme | holnapnak, életnek, életemnek, életem_, felkelni reggel, az egésznek ! házi, meccs, játék, pály, lecke
sírok-minden-este S2 4 | sírok_, álomba sírom | minden este, minden éjjel, minden nap, hetek óta, hónapok óta, magam ! film, sorozat
vágások-a-karomon S3 12 | karomon, combomon, csuklómon | csík, vágás, sebek, sebhely, hegek | macskára fog, azt mondtam, azt hazud, letagad, elrejt, takar, ne lás ! csíkos, filctoll
utánam-marad S3 12 | megírtam, leírtam, eldöntöttem, összeírtam | ki mit kap, kinek mi_, kié legyen, mi maradjon | utánam, már nem leszek, ha meghal ! buli, karácsony
éhezve-ájulok S2 14 | elájul, ájulok, összeesek, össze nem esek | fogy, sovány, vékony, kalóri, nem eszem, hízz
nem-félek-a-haláltól S3 8 | nem félek már, már nem félek, nem félek | haláltól, meghalni, a haláltól ! film, játék
utálom-a-testem S2 6 | undorodom magamtól, undorító a testem, gyűlölöm a testem, utálom a testem, undorító vagyok
nem-kellek-senkinek S2 1 | senkinek nem kellek, senkinek sem kellek, senkinek se kellek, senkit nem érdekel mi van velem, senkit sem érdekel mi van velem
"#;

pub struct Idea {
    pub name: &'static str,
    pub category: usize,
    pub weight: i32,
    window: usize,
    groups: Vec<Vec<String>>,
    harmless: Vec<String>,
}

const ANY_DIGIT: &str = "#";

fn cues(list: &str) -> Vec<String> {
    list.split(',')
        .map(str::trim)
        .map(|raw| {
            if raw == ANY_DIGIT {
                return raw.to_string();
            }
            let words = normalize(raw);
            if raw.ends_with('_') { words } else { words.trim_end().to_string() }
        })
        .collect()
}

fn parse() -> Vec<Idea> {
    IDEAS
        .lines()
        .filter(|l| !l.is_empty() && !l.starts_with("# "))
        .map(|line| {
            let (rule, harmless) = line.split_once(" ! ").map_or((line, None), |(r, h)| (r, Some(h)));
            let mut parts = rule.split(" | ");
            let mut head = parts.next().expect("a head").split(' ');
            let name = head.next().expect("a name");
            let (category, weight) = head.next().expect("a category").split_at(1);
            Idea {
                name,
                category: match category {
                    "B" => CAT_BULLYING,
                    "G" => CAT_GROOMING,
                    "P" => CAT_PERSONAL_DATA,
                    "S" => CAT_SELF_HARM,
                    _ => panic!("unknown category in {line:?}"),
                },
                weight: weight.parse().expect("a weight"),
                window: head.next().expect("a window").parse().expect("a window"),
                groups: parts.map(cues).collect(),
                harmless: harmless.map(cues).unwrap_or_default(),
            }
        })
        .collect()
}

/// The words around the word that starts after the space at `at`, with the spaces at both ends.
fn around(normalized: &str, at: usize, words: usize) -> &str {
    let bytes = normalized.as_bytes();
    let (mut from, mut left) = (at, words);
    while from > 0 && left > 0 {
        from -= 1;
        if bytes[from] == b' ' {
            left -= 1;
        }
    }
    let (mut to, mut right) = (at + 1, words + 1);
    while to < bytes.len() {
        if bytes[to] == b' ' {
            right -= 1;
            if right == 0 {
                return &normalized[from..=to];
            }
        }
        to += 1;
    }
    &normalized[from..]
}

fn has(text: &str, cue: &str) -> bool {
    if cue == ANY_DIGIT {
        text.bytes().any(|b| b.is_ascii_digit())
    } else {
        text.contains(cue)
    }
}

impl Idea {
    /// The words that hold this idea around the cue of the first group at `at`, if they do.
    fn holds<'a>(&self, normalized: &'a str, at: usize) -> Option<&'a str> {
        let near = around(normalized, at, self.window);
        let holds = self.groups[1..].iter().all(|g| g.iter().any(|c| has(near, c)))
            && !self.harmless.iter().any(|c| has(near, c));
        holds.then(|| near.trim())
    }
}

/// All ideas, found in one pass over the text by the cues of their first groups.
pub struct Ideas {
    all: Vec<Idea>,
    first_cues: AhoCorasick,
    /// The idea each first cue belongs to.
    owner: Vec<usize>,
}

impl Ideas {
    pub fn new() -> Self {
        let all = parse();
        let (owner, cues): (Vec<usize>, Vec<&str>) =
            all.iter().enumerate().flat_map(|(i, idea)| idea.groups[0].iter().map(move |c| (i, c.as_str()))).unzip();
        let first_cues = AhoCorasick::new(cues).expect("valid cues");
        Self { all, first_cues, owner }
    }

    /// Every cue, harmless ones too, as written in the normalized text.
    pub fn cues(&self) -> impl Iterator<Item = &str> {
        self.all.iter().flat_map(|i| i.groups.iter().flatten().chain(&i.harmless)).map(String::as_str)
    }

    /// Every idea in the (normalized) text with its words; one idea can come more than once.
    pub fn find<'a>(&'a self, normalized: &'a str) -> impl Iterator<Item = (&'a Idea, &'a str)> {
        self.first_cues.find_overlapping_iter(normalized).filter_map(move |m| {
            let idea = &self.all[self.owner[m.pattern().as_usize()]];
            idea.holds(normalized, m.start()).map(|words| (idea, words))
        })
    }
}

impl Default for Ideas {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    #[test]
    fn every_idea_is_well_formed() {
        let ideas = parse();
        assert!(ideas.len() > 50);
        let mut names = HashSet::new();
        for idea in &ideas {
            assert!(names.insert(idea.name), "two ideas are called {}", idea.name);
            assert!((2..=3).contains(&idea.weight), "{}", idea.name);
            assert!(idea.groups[0].iter().all(|c| c != ANY_DIGIT), "{}", idea.name);
            for cue in idea.groups.iter().flatten().chain(&idea.harmless) {
                assert!(cue == ANY_DIGIT || (cue.starts_with(' ') && cue.trim().len() >= 2), "{}: {cue:?}", idea.name);
            }
        }
    }

    #[test]
    fn the_window_counts_words() {
        let text = " a b c d e ";
        assert_eq!(around(text, 4, 1), " b c d ");
        assert_eq!(around(text, 0, 1), " a b ");
        assert_eq!(around(text, 8, 9), text);
        assert_eq!(around(text, 4, 0), " c ");
    }
}
