import Foundation

// On-device text risk detection for the SafeFrame keyboard. The text never leaves the
// classifier: callers get a category and a level, nothing else is stored. 1:1 port of
// SafeFrame-Android/core `text/TextRiskClassifier.kt`.

public enum RiskCategory: String, Codable, Sendable, CaseIterable {
    case bullying = "BULLYING", grooming = "GROOMING", personalData = "PERSONAL_DATA", selfHarm = "SELF_HARM"
}

public enum RiskLevel: Int, Codable, Sendable, Comparable {
    case none = 0, low, medium, high
    public static func < (a: RiskLevel, b: RiskLevel) -> Bool { a.rawValue < b.rawValue }
}

public struct RiskAssessment: Sendable, Equatable {
    public let level: RiskLevel
    public let category: RiskCategory?
    public let scores: [RiskCategory: Int]

    /// The child sees a nudge from MEDIUM up; LOW is never shown or recorded.
    public var shouldNudge: Bool { level >= .medium }

    public static let none = RiskAssessment(level: .none, category: nil, scores: [:])
}

public protocol TextRiskClassifier: Sendable {
    func classify(_ text: String) -> RiskAssessment
}

public struct LexiconTextRiskClassifier: TextRiskClassifier {
    public static let maxChars = 500
    private static let targetWindow = 3
    /// Tie-break: the more serious category wins.
    private static let priority: [RiskCategory] = [.personalData, .bullying, .grooming, .selfHarm]

    private let lexicon: RiskLexicon

    public init(lexicon: RiskLexicon = .default) { self.lexicon = lexicon }

    public func classify(_ text: String) -> RiskAssessment {
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .none }
        // Only the tail matters while typing; also bounds the work per keystroke. Kotlin counts
        // UTF-16 units, so the tail is taken in UTF-16 too.
        let utf16 = Array(text.utf16)
        let tail = utf16.count > Self.maxChars
            ? String(decoding: utf16[(utf16.count - Self.maxChars)...], as: UTF16.self) : text
        let normalized = TextNormalizer.normalize(tail)
        let normalizedBytes = Array(normalized.utf8)
        let tokens = normalized.split(separator: " ").map(String.init)
        let folded = TextNormalizer.foldForPatterns(tail)

        var scores: [RiskCategory: Int] = [:]
        func add(_ c: RiskCategory, _ w: Int) { scores[c, default: 0] += w }

        for term in lexicon.phrases where term.matches(normalizedBytes) { add(term.category, term.weight) }
        for pattern in lexicon.patterns where pattern.matches(folded) { add(pattern.category, pattern.weight) }
        // An insult alone is LOW; aimed at someone ("hülye vagy", "you're ugly") it is MEDIUM;
        // a strong slur ("kurva", "geci") is MEDIUM on its own.
        for (i, token) in tokens.enumerated() where lexicon.isInsult(token) || lexicon.isStrongInsult(token) {
            add(.bullying, lexicon.isStrongInsult(token) ? 2 : 1)
            let from = max(0, i - Self.targetWindow)
            let to = min(tokens.count - 1, i + Self.targetWindow)
            if (from...to).contains(where: { $0 != i && lexicon.targetMarkers.contains(tokens[$0]) }) {
                add(.bullying, 1)
            }
        }

        guard !scores.isEmpty else { return .none }
        let top = scores.max { a, b in
            a.value != b.value ? a.value < b.value
                : Self.priority.firstIndex(of: a.key)! < Self.priority.firstIndex(of: b.key)!
        }!
        return RiskAssessment(level: Self.level(for: top.value), category: top.key, scores: scores)
    }

    public static func level(for score: Int) -> RiskLevel {
        switch score {
        case 3...: .high
        case 2: .medium
        case 1: .low
        default: .none
        }
    }
}
