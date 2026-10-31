import Foundation

/// Makes matching accent-, case-, leetspeak- and stretch-insensitive:
/// "HÜÜÜLYE vagy!!" → " hulye vagy ", "k1ll yourself" → " kil yourself ".
/// 1:1 port of SafeFrame-Android/core `text/TextNormalizer.kt`; both run docs/test-vectors/text-risk.json.
public enum TextNormalizer {

    public static func foldAccents(_ text: String) -> String {
        var scalars = String.UnicodeScalarView()
        for s in text.decomposedStringWithCanonicalMapping.unicodeScalars where s.properties.generalCategory != .nonspacingMark {
            scalars.append(s)
        }
        return String(scalars)
    }

    /// Lowercase + accent fold only; digits and punctuation kept for phone/address patterns.
    public static func foldForPatterns(_ text: String) -> String { foldAccents(text.lowercased()) }

    public static func normalize(_ text: String) -> String {
        let folded = Array(foldAccents(text.lowercased()).unicodeScalars)
        var out = String.UnicodeScalarView()
        out.append(" ")
        var last: Unicode.Scalar = " "
        for (i, c) in folded.enumerated() {
            let mapped: Unicode.Scalar?
            if isAsciiLower(c) {
                mapped = c
            } else if c == "'" || c == "\u{2019}" {
                mapped = nil // "don't" → "dont", "you're" → "youre"
            } else if isLeet(c) && touchesLetter(folded, i) {
                mapped = leet(c)
            } else if isLetterOrDigit(c) {
                mapped = c
            } else {
                mapped = " "
            }
            guard let m = mapped else { continue }
            // squeeze letter runs and whitespace runs
            if !(m == last && (m == " " || isLetter(m))) {
                out.append(m)
                last = m
            }
        }
        if last != " " { out.append(" ") }
        return String(out)
    }

    static func isAsciiLower(_ c: Unicode.Scalar) -> Bool { c.value >= 0x61 && c.value <= 0x7A }

    private static func isLeet(_ c: Unicode.Scalar) -> Bool { "013457@$".unicodeScalars.contains(c) }

    private static func leet(_ c: Unicode.Scalar) -> Unicode.Scalar {
        switch c {
        case "0": "o"
        case "1": "i"
        case "3": "e"
        case "4": "a"
        case "5": "s"
        case "7": "t"
        case "@": "a"
        case "$": "s"
        default: c
        }
    }

    private static func touchesLetter(_ s: [Unicode.Scalar], _ i: Int) -> Bool {
        (i > 0 && isAsciiLower(s[i - 1])) || (i + 1 < s.count && isAsciiLower(s[i + 1]))
    }

    /// Java's Character.isLetter: any Unicode letter category.
    static func isLetter(_ c: Unicode.Scalar) -> Bool {
        switch c.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: true
        default: false
        }
    }

    /// Java's Character.isLetterOrDigit: letters plus decimal digits (Nd).
    static func isLetterOrDigit(_ c: Unicode.Scalar) -> Bool {
        isLetter(c) || c.properties.generalCategory == .decimalNumber
    }
}
