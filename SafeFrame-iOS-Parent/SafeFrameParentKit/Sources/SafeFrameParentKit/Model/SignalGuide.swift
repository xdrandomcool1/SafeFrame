import Foundation

/// 3.0.0 (Android 3.0.0 `ui/parent/SignalGuide.kt` + `res/values/strings_v300.xml`, same Hungarian
/// text): what a signal means, two or three calm next steps and one sentence to start the
/// conversation. Built from the category alone: a signal never carries the message or the
/// picture, so no sentence here may pretend to know them.
public struct SignalGuide: Equatable, Sendable {
    public let what: String
    public let steps: [String]
    public let ask: String

    public static let stepsTitle = "Mit tehetsz"
    public static let askTitle = "Így kezdheted"
    public static let footer = "A SafeFrame csak a témát és az időpontot küldi el, az üzenetet és a képet soha."

    public static func of(_ category: SignalCategory) -> SignalGuide {
        switch category {
        case .bullying:
            SignalGuide(
                what: "Gépelés közben bántó vagy zaklató szöveg volt. Nem tudjuk, kinek szólt, és az üzenetet nem látjuk.",
                steps: [
                    "Egy nyugodt pillanatban kérdezd meg, mi történik mostanában a csoportban vagy a játékban.",
                    "Ne vedd el rögtön a telefont: a bizalom fontosabb, mint egy üzenet.",
                    "Ha őt bántják, mentsetek képernyőképet, és jelentsétek az appban vagy az iskolában."
                ],
                ask: "„Volt mostanában valami online, ami bántott, vagy amin összevesztetek?”"
            )
        case .grooming:
            SignalGuide(
                what: "Gépelés közben titkolózásra, képkérésre vagy találkozóra utaló szöveg volt.",
                steps: [
                    "Kérdezd meg, kivel beszélget mostanában, akit a valóságban nem ismer.",
                    "Mondd el neki, hogy ha valaki titkot vagy képet kér, az nem az ő hibája, és nem lesz baja, ha elmondja.",
                    "Ha egy felnőtt kér képet vagy találkozót, ne töröljetek semmit, és szólj a rendőrségnek vagy az NMHH Internet Hotline-nak."
                ],
                ask: "„Kér tőled valaki online olyat, amit titokban kellene tartanod?”"
            )
        case .personalData:
            SignalGuide(
                what: "Gépelés közben telefonszám, cím vagy más személyes adat megosztására utaló szöveg volt.",
                steps: [
                    "Beszéljétek meg, kinek adható meg a cím, a telefonszám vagy az iskola neve.",
                    "Nézzétek meg együtt, kik láthatják a profilját."
                ],
                ask: "„Kinek adnád meg a címünket, és kinek nem?”"
            )
        case .selfHarm:
            SignalGuide(
                what: "Gépelés közben önbántásra vagy nagy szomorúságra utaló szöveg volt. A gyerek a telefonján a Kék Vonal számát is látta.",
                steps: [
                    "Még ma keress egy nyugodt pillanatot, és kérdezd meg, hogy van. Hallgasd végig, nem kell rögtön mindent megoldani.",
                    "Kérdezz rá nyugodtan, egyenesen: a kérdés nem adja az ötletet.",
                    "Ha veszélyt érzel, hívd a 112-t. Tanácsért a Kék Vonal (116-111) szülőknek is ingyen hívható."
                ],
                ask: "„Mostanában nehéz időszakod van? Bármit elmondhatsz, nem leszek mérges.”"
            )
        case .explicitImage:
            SignalGuide(
                what: "A képernyőn felnőtt tartalmat takart le a SafeFrame. A képet nem tároltuk és nem küldtük el.",
                steps: [
                    "Kérdezd meg, véletlenül jött-e elő: hirdetés, videó vagy üzenet.",
                    "Ne büntesd érte: aki most szól, legközelebb is szólni fog.",
                    "Ha valaki küldte neki, nézzétek meg együtt, ki volt, és tiltsátok le."
                ],
                ask: "„Láttál ma valamit, ami furcsa vagy kellemetlen volt?”"
            )
        case .limitReached:
            SignalGuide(
                what: "Elfogyott a mai képernyőidő.",
                steps: [
                    "Ha még kell idő, a telefonján kérhet; a kérés itt jelenik meg.",
                    "Ha gyakran elfogy, beszéljétek meg, mire kellene több idő."
                ],
                ask: "„Mire ment el ma a legtöbb idő?”"
            )
        case .protectionOff:
            SignalGuide(
                what: "A gyerek telefonján a törlésvédelem kikapcsolt, nem a SafeFrame-ben.",
                steps: [
                    "Nézzétek meg együtt a telefont: a SafeFrame Szülő módjában újra bekapcsolható.",
                    "Kérdezd meg nyugodtan, mi történt; egy frissítés vagy egy véletlen koppintás is lehet."
                ],
                ask: "„Kikapcsoltál valamit a SafeFrame-ben? Nem baj, csak tudni szeretném.”"
            )
        case .screenProtectionOff:
            SignalGuide(
                what: "A képernyővédelem nem fut a gyerek telefonján, pedig használja. Androidon a rendszer zároláskor is leállíthatja, és feloldás után újra engedélyezni kell.",
                steps: [
                    "A gyerek telefonján megjelenő értesítésre koppintva újraindítható.",
                    "Ha gyakran leáll, kérdezd meg, mi történik, amikor megjelenik az engedélykérés."
                ],
                ask: "„Láttad az értesítést a képernyővédelemről? Segítsek bekapcsolni?”"
            )
        case .sos:
            SignalGuide(
                what: "A gyerek megnyomta az SOS gombot.",
                steps: [
                    "Hívd fel most.",
                    "Ha nem éred el, nézd meg a helyét, ha küldött.",
                    "Ha veszélyben van, hívd a 112-t."
                ],
                ask: "„Hol vagy, és mi történt?”"
            )
        }
    }
}
