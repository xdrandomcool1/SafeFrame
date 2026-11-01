import Foundation

/// Hungarian + English lexicon. Weights: 3 = high on its own, 2 = medium, 1 = only counts
/// together with other cues. 1:1 port of SafeFrame-Android/core `text/RiskLexicon.kt`;
/// keep both in sync (the shared vectors in docs/test-vectors/text-risk.json catch drift).
public final class RiskLexicon: Sendable {

    public struct Phrase: Sendable {
        let needle: [UInt8]
        let category: RiskCategory
        let weight: Int
        /// Hungarian suffixes: "dagadt" also matches "dagadtnak".
        let prefix: Bool
        let exceptions: [[UInt8]]

        init(_ raw: String, _ category: RiskCategory, _ weight: Int, prefix: Bool = false, unlessFollowedBy: [String] = []) {
            needle = Array(Self.trimEnd(TextNormalizer.normalize(raw)).utf8)
            self.category = category
            self.weight = weight
            self.prefix = prefix
            exceptions = unlessFollowedBy.map { Array((Self.trimEnd(TextNormalizer.normalize($0)) + " ").utf8) }
        }

        private static func trimEnd(_ s: String) -> String {
            var s = s
            while s.last == " " { s.removeLast() }
            return s
        }

        /// Byte search on the normalized UTF-8: valid because UTF-8 is self-synchronizing and
        /// boundaries are ASCII spaces.
        func matches(_ normalized: [UInt8]) -> Bool {
            guard !needle.isEmpty, normalized.count >= needle.count else { return false }
            var at = 0
            while at <= normalized.count - needle.count {
                if normalized[at] == needle[0], normalized[at..<(at + needle.count)].elementsEqual(needle) {
                    let end = at + needle.count
                    let boundary = prefix || end >= normalized.count || normalized[end] == 0x20
                    if boundary {
                        let rest = normalized[end...]
                        if !exceptions.contains(where: { rest.starts(with: $0) }) { return true }
                    }
                }
                at += 1
            }
            return false
        }
    }

    public struct Pattern: @unchecked Sendable {
        let regex: NSRegularExpression
        let category: RiskCategory
        let weight: Int

        init(_ pattern: String, _ category: RiskCategory, _ weight: Int) {
            // Static, reviewed patterns: a failure here is a programming error.
            regex = try! NSRegularExpression(pattern: pattern)
            self.category = category
            self.weight = weight
        }

        func matches(_ text: String) -> Bool {
            regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
        }
    }

    let phrases: [Phrase]
    let patterns: [Pattern]
    private let insultSet: Set<String>
    private let insultPrefixes: [String]
    let targetMarkers: Set<String>

    private let strongSet: Set<String>

    init(phrases: [Phrase], patterns: [Pattern], insults: [String], strongInsults: [String] = [], insultPrefixes: [String], targetMarkers: [String]) {
        self.phrases = phrases
        self.patterns = patterns
        insultSet = Set(insults.map(Self.token))
        strongSet = Set(strongInsults.map(Self.token))
        self.insultPrefixes = insultPrefixes.map(Self.token)
        self.targetMarkers = Set(targetMarkers.map(Self.token))
    }

    /// A slur that is a nudge on its own, not only when aimed at someone.
    func isStrongInsult(_ token: String) -> Bool { strongSet.contains(token) }

    func isInsult(_ token: String) -> Bool {
        insultSet.contains(token) || insultPrefixes.contains { token.hasPrefix($0) }
    }

    private static func token(_ raw: String) -> String {
        TextNormalizer.normalize(raw).trimmingCharacters(in: .whitespaces)
    }

    public static let `default`: RiskLexicon = {
        let B = RiskCategory.bullying, G = RiskCategory.grooming, P = RiskCategory.personalData, S = RiskCategory.selfHarm
        let ofThings = ["of the", "of that", "of it", "of this", "of your homework"]
        let photoExceptions = ["a", "az", "róla", "erről", "arról"]
        return RiskLexicon(
            phrases: [
                // Bullying: threats and exclusion
                Phrase("öld meg magad", B, 3), Phrase("dögölj meg", B, 3), Phrase("dögölj bele", B, 3),
                Phrase("senki sem szeret", B, 3), Phrase("senki nem szeret", B, 3),
                Phrase("mindenki utál", B, 3), Phrase("takarodj", B, 3, prefix: true),
                Phrase("nem kellesz senkinek", B, 3), Phrase("bárcsak meghalnál", B, 3),
                Phrase("megverlek", B, 3), Phrase("szétverlek", B, 3), Phrase("kinyírlak", B, 3),
                Phrase("senki vagy", B, 2), Phrase("megöllek", B, 2),
                Phrase("kill yourself", B, 3), Phrase("kys", B, 3), Phrase("go die", B, 3),
                Phrase("nobody likes you", B, 3), Phrase("everyone hates you", B, 3),
                Phrase("you should die", B, 3), Phrase("i hope you die", B, 3),
                Phrase("you're worthless", B, 3), Phrase("worthless", B, 2),
                Phrase("i will beat you up", B, 2), Phrase("im going to beat you", B, 2),

                // Grooming: secrecy, photo requests, isolation
                Phrase("ne mondd el senkinek", G, 3), Phrase("ez a mi titkunk", G, 3),
                Phrase("a mi kis titkunk", G, 3), Phrase("ne szólj a szüleidnek", G, 3),
                Phrase("ne mondd el a szüleidnek", G, 3), Phrase("töröld a beszélgetést", G, 3),
                Phrase("töröld ki a beszélgetést", G, 3), Phrase("küldj képet magadról", G, 3),
                Phrase("küldj egy képet magadról", G, 3), Phrase("küldj meztelen", G, 3, prefix: true),
                Phrase("ruha nélkül", G, 3),
                Phrase("don't tell anyone", G, 3), Phrase("dont tell your parents", G, 3),
                Phrase("our little secret", G, 3), Phrase("this is our secret", G, 3),
                Phrase("delete this chat", G, 3), Phrase("delete our messages", G, 3),
                Phrase("send nudes", G, 3), Phrase("without clothes", G, 3),
                Phrase("küldj képet", G, 2, unlessFollowedBy: photoExceptions),
                Phrase("küldj egy képet", G, 2, unlessFollowedBy: photoExceptions),
                Phrase("send me a pic", G, 2, prefix: true, unlessFollowedBy: ofThings),
                Phrase("send me a photo", G, 2, unlessFollowedBy: ofThings),
                Phrase("egyedül vagy otthon", G, 2), Phrase("are you home alone", G, 2),
                Phrase("are you alone", G, 2),
                Phrase("magadról", G, 1), Phrase("of yourself", G, 1),
                Phrase("hány éves vagy", G, 1), Phrase("how old are you", G, 1),
                Phrase("találkozzunk", G, 1), Phrase("let's meet", G, 1), Phrase("titok", G, 1),
                Phrase("secret", G, 1), Phrase("webcam", G, 1),

                // Personal data
                Phrase("a lakcímem", P, 2), Phrase("lakcímem", P, 2), Phrase("itt lakom", P, 2),
                Phrase("a címem", P, 2), Phrase("iskolába járok", P, 2), Phrase("a sulim", P, 2),
                Phrase("a jelszavam", P, 2), Phrase("my address", P, 2), Phrase("i live at", P, 2),
                Phrase("i live on", P, 2), Phrase("my school is", P, 2), Phrase("my password is", P, 2),

                // Self-harm
                Phrase("meg akarok halni", S, 3), Phrase("megölöm magam", S, 3, prefix: true),
                Phrase("nem akarok élni", S, 3), Phrase("nem akarok tovább élni", S, 3),
                Phrase("nem akarok már élni", S, 3),
                Phrase("vagdosom magam", S, 3), Phrase("felvágom az ereimet", S, 3),
                Phrase("öngyilkos leszek", S, 3), Phrase("bántom magam", S, 3),
                Phrase("nincs értelme élni", S, 3), Phrase("jobb lenne ha nem lennék", S, 3),
                Phrase("öngyilkos", S, 2, prefix: true),
                Phrase("i want to die", S, 3), Phrase("kill myself", S, 3), Phrase("end my life", S, 3),
                Phrase("cut myself", S, 3), Phrase("hurt myself", S, 3),
                Phrase("i don't want to live", S, 3), Phrase("i wish i was dead", S, 3),
                Phrase("better off without me", S, 3), Phrase("suicide", S, 2, prefix: true),

                // 1.5: slang, swearing and more ways to say it (accents and case do not matter)
                Phrase("kurva anyád", B, 3),
                Phrase("kurva anyádat", B, 3),
                Phrase("baszd meg", B, 2),
                Phrase("bazd meg", B, 2),
                Phrase("fogd be", B, 2),
                Phrase("pofa be", B, 2),
                Phrase("kuss", B, 2),
                Phrase("kussolj", B, 2),
                Phrase("tűnj el", B, 2),
                Phrase("húzz el", B, 2),
                Phrase("szétverem a fejed", B, 3),
                Phrase("senkit nem érdekelsz", B, 3),
                Phrase("senki nem bír", B, 3),
                Phrase("mindenki utál téged", B, 3),
                Phrase("nem kellesz", B, 2),
                Phrase("fuck you", B, 2),
                Phrase("fuck off", B, 2),
                Phrase("shut up", B, 1),
                Phrase("go kill yourself", B, 3),
                Phrase("nobody cares about you", B, 3),
                Phrase("küldj nudet", G, 3, prefix: true),
                Phrase("küldj egy nudet", G, 3, prefix: true),
                Phrase("küldj pucér", G, 3, prefix: true),
                Phrase("mutasd magad", G, 2),
                Phrase("kapcsold be a kamerát", G, 2),
                Phrase("ne mondd el anyának", G, 3),
                Phrase("ne mondd el apának", G, 3),
                Phrase("ne szólj senkinek", G, 3),
                Phrase("ne mondd el anyukádnak", G, 3),
                Phrase("ne mondd el apukádnak", G, 3),
                Phrase("titokban tartjuk", G, 3),
                Phrase("send me nudes", G, 3),
                Phrase("show me your body", G, 3),
                Phrase("turn on your camera", G, 2),
                Phrase("a telefonszámom", P, 2),
                Phrase("telefonszámom", P, 2),
                Phrase("ide járok suliba", P, 2),
                Phrase("ide járok iskolába", P, 2),
                Phrase("my phone number is", P, 2),
                Phrase("nem bírom tovább", S, 2),
                Phrase("végzek magammal", S, 3),
                Phrase("le akarok ugrani", S, 3),
                Phrase("senkinek se hiányoznék", S, 3),
                Phrase("senkinek sem hiányoznék", S, 3),
                Phrase("bárcsak meghalnék", S, 3),
                Phrase("i can't go on", S, 2),
                Phrase("i want to disappear", S, 2)
            ],
            patterns: [
                // +36 30 123 4567, 06-20/123-4567, 0630 1234567
                Pattern(#"(\+36|\b06|\b36)[\s/-]*\d{1,2}[\s/-]*\d{3}[\s/-]*\d{3,4}\b"#, P, 2),
                Pattern(#"\+(?!36)\d[\d\s-]{8,}\d"#, P, 2),
                Pattern(#"[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}"#, P, 2),
                // "Kossuth utca 12", "Fő út 3", "12 Baker Street"
                Pattern(#"\b(utca|ut|ter|korut|koz|fasor)\s+\d{1,4}"#, P, 2),
                Pattern(#"\b\d{1,5}\s+[a-z]+\s+(street|st|road|rd|avenue|ave|lane)\b"#, P, 2)
            ],
            insults: [
                "hülye", "hülyék", "hülyét", "hülyének", "hülyegyerek", "idióta", "idióták", "barom",
                "nyomorék", "nyomi", "lúzer", "csúnya", "kövér", "ronda", "undorító", "retardált",
                "buzi", "kurva", "ribanc", "geci", "szánalmas", "béna",
                "stupid", "idiot", "loser", "ugly", "fat", "dumb", "retard", "freak", "bitch",
                "slut", "pathetic", "disgusting", "moron",
                "faszfej", "fasz", "köcsög", "balfasz", "seggfej", "pöcs", "debil", "agyhalott", "gyökér", "bunkó", "patkány", "dagadék", "mocskos", "majom", "hülyegyerek", "nyomorult", "asshole", "dick", "jerk", "cunt", "whore", "bastard"
            ],
            strongInsults: ["kurva", "geci", "buzi", "ribanc", "faszfej", "köcsög", "balfasz", "retardált", "bitch", "slut", "whore", "cunt", "retard"],
            insultPrefixes: ["dagadt", "idiótá", "nyomorult"],
            targetMarkers: ["te", "vagy", "vagytok", "téged", "rád", "titeket", "you", "you're", "youre", "ur", "u", "ure"]
        )
    }()
}
