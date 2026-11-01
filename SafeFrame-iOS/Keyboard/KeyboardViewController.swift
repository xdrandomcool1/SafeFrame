import Combine
import SafeFrameKit
import SwiftUI
import UIKit

/// SafeFrame keyboard (Figma 8:125). Typing is never blocked: the classifier runs on a background
/// queue, debounced, and the child can always send. Links SafeFrameKit only — no networking code
/// exists in this target (KeyboardIsolationTests). "Full Access" is used solely to write a
/// category-only signal into the App Group container.
final class KeyboardViewController: UIInputViewController {
    private let model = KeyboardModel()
    private var host: UIHostingController<KeyboardView>?
    private var height: NSLayoutConstraint?
    private var bag = Set<AnyCancellable>()

    override func viewDidLoad() {
        super.viewDidLoad()
        model.insert = { [weak self] in self?.textDocumentProxy.insertText($0) }
        model.deleteBackward = { [weak self] in self?.textDocumentProxy.deleteBackward() }
        model.nextKeyboard = { [weak self] in self?.advanceToNextInputMode() }
        model.contextBefore = { [weak self] in self?.textDocumentProxy.documentContextBeforeInput ?? "" }
        model.contextAfter = { [weak self] in self?.textDocumentProxy.documentContextAfterInput ?? "" }
        model.autocapitalization = { [weak self] in self?.textDocumentProxy.autocapitalizationType ?? .sentences }
        model.haptics = hasFullAccess // feedback generators only work with Full Access
        model.needsGlobe = needsInputModeSwitchKey

        // The keyboard draws its own dark surface, so it reads the same over light and dark apps.
        view.backgroundColor = UIColor(red: 0.04, green: 0.05, blue: 0.10, alpha: 1)
        let host = UIHostingController(rootView: KeyboardView(model: model))
        host.view.backgroundColor = .clear
        host.safeAreaRegions = []
        addChild(host)
        view.addSubview(host.view)
        host.view.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])
        host.didMove(toParent: self)
        self.host = host

        // A keyboard extension gets no height from SwiftUI's intrinsic size: set it explicitly,
        // taller while the nudge card shows. Priority below required avoids rotation conflicts.
        let h = view.heightAnchor.constraint(equalToConstant: KeyboardView.keysHeight)
        h.priority = UILayoutPriority(999)
        h.isActive = true
        height = h
        model.$nudge
            .map { $0 == nil ? KeyboardView.keysHeight : KeyboardView.keysHeight + KeyboardView.nudgeHeight }
            .removeDuplicates()
            .sink { [weak self] value in self?.height?.constant = value }
            .store(in: &bag)
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        model.needsGlobe = needsInputModeSwitchKey
        model.textChanged()
    }

    override func textDidChange(_: UITextInput?) { model.textChanged() }
}

@MainActor
final class KeyboardModel: ObservableObject {
    enum Layer { case letters, digits, symbols }

    @Published var nudge: RiskCategory?
    @Published var shifted = true
    @Published var capsLock = false
    @Published var layer = Layer.letters
    var needsGlobe = true
    var haptics = false

    var insert: (String) -> Void = { _ in }
    var deleteBackward: () -> Void = {}
    var nextKeyboard: () -> Void = {}
    var contextBefore: () -> String = { "" }
    var contextAfter: () -> String = { "" }
    /// What was typed with these keys. Many apps (Messenger, WhatsApp, Instagram…) hand the
    /// keyboard little or none of the field's text, so the classifier also reads this.
    /// Memory only, never stored; cleared when the field empties (message sent).
    private var typed = ""
    var autocapitalization: () -> UITextAutocapitalizationType = { .sentences }

    private let classifier = LexiconTextRiskClassifier()
    private let queue = DispatchQueue(label: "safeframe.classifier", qos: .utility)
    private var pending: DispatchWorkItem?
    /// The child already answered for this text: don't ask again until it changes.
    private var acknowledgedHash: Int?
    private var acknowledgedTexts: Set<Int> = []
    private var lastShiftTap = Date.distantPast
    private var lastSpaceTap = Date.distantPast
    private let tap = UIImpactFeedbackGenerator(style: .light)
    private var nudgesOn: Bool { SharedStore.loadState().keyboardNudges }

    var upper: Bool { layer == .letters && (shifted || capsLock) }

    func type(_ s: String) {
        feedback()
        let text = upper ? s.uppercased() : s
        insert(text)
        remember(text)
        if shifted && !capsLock { shifted = false }
        textChanged()
    }

    func space() {
        feedback()
        // Double space → ". " like the system keyboard.
        let before = contextBefore()
        if Date().timeIntervalSince(lastSpaceTap) < 0.4, before.hasSuffix(" "), let prev = before.dropLast().last, prev.isLetter || prev.isNumber {
            deleteBackward()
            insert(". ")
            remember(". ")
        } else {
            insert(" ")
            remember(" ")
        }
        lastSpaceTap = Date()
        if layer != .letters { layer = .letters }
        textChanged()
    }

    func newline() {
        feedback()
        insert("\n")
        remember("\n")
        textChanged()
    }

    func backspace() {
        feedback()
        deleteBackward()
        if !typed.isEmpty { typed.removeLast() }
        textChanged()
    }

    /// Tap: next letter upper case; double tap: caps lock; tap again: off.
    func shiftTapped() {
        feedback()
        if layer == .symbols { layer = .digits; return }
        if layer == .digits { layer = .symbols; return }
        if capsLock {
            capsLock = false
            shifted = false
        } else if Date().timeIntervalSince(lastShiftTap) < 0.35 {
            capsLock = true
            shifted = true
        } else {
            shifted.toggle()
        }
        lastShiftTap = Date()
    }

    func toggleLayer() {
        feedback()
        layer = layer == .letters ? .digits : .letters
    }

    private func remember(_ s: String) {
        typed += s
        if typed.count > 400 { typed = String(typed.suffix(300)) }
    }

    func textChanged() {
        autoShift()
        pending?.cancel()
        let context = contextBefore()
        // The field emptied (sent, or another chat): start the buffer over.
        if context.isEmpty && contextAfter().isEmpty { typed = "" }
        let buffer = typed
        let work = DispatchWorkItem { [classifier, weak self] in
            // Whichever view of the text is more worrying: the app's context or what was typed here.
            let a = classifier.classify(context)
            let b = buffer.isEmpty ? RiskAssessment.none : classifier.classify(buffer)
            let useBuffer = b.level > a.level
            let result = useBuffer ? b : a
            let key = (useBuffer ? buffer : context).hashValue
            DispatchQueue.main.async { self?.assessed(result, hash: key) }
        }
        pending = work
        queue.asyncAfter(deadline: .now() + 0.3, execute: work)
    }

    /// Upper case at the start of a sentence, as the text field asks.
    private func autoShift() {
        guard layer == .letters, !capsLock else { return }
        let before = contextBefore()
        switch autocapitalization() {
        case .none:
            break
        case .allCharacters:
            shifted = true
        case .words:
            shifted = before.isEmpty || before.last?.isWhitespace == true
        default:
            let trimmed = before.trimmingCharacters(in: .whitespaces)
            shifted = trimmed.isEmpty || before.hasSuffix("\n") || (before.hasSuffix(" ") && [".", "!", "?"].contains(trimmed.last.map(String.init) ?? ""))
        }
    }

    private func feedback() {
        if haptics { tap.impactOccurred(intensity: 0.5) }
    }

    private func assessed(_ r: RiskAssessment, hash: Int) {
        guard nudgesOn, r.shouldNudge, let c = r.category, hash != acknowledgedHash, !acknowledgedTexts.contains(hash) else {
            if !r.shouldNudge { nudge = nil }
            return
        }
        if nudge == nil {
            // Category, severity and time only. The text itself is never stored.
            SharedStore.recordSignal(SignalCategory(c), Severity(r.level))
        }
        nudge = c
    }

    /// "Átírom": just let the child edit; "Mégis elküldöm": hide the card. Both stop asking for this text.
    func acknowledge() {
        acknowledgedHash = contextBefore().hashValue
        acknowledgedTexts = [contextBefore().hashValue, typed.hashValue]
        nudge = nil
    }

    var message: String {
        switch nudge {
        case .bullying: L("Biztos elküldöd? Így hangzik annak, aki megkapja.")
        case .grooming: L("Ez titkolózásnak tűnik. Ha valaki ilyet kér, szólj egy felnőttnek.")
        case .personalData: L("Személyes adatot küldenél. Biztosan ismered, akinek írsz?")
        case .selfHarm: L("Úgy tűnik, nehéz most. Ha szeretnéd, a Kék Vonal (116-111) ingyen, névtelenül meghallgat.")
        case nil: ""
        }
    }
}

struct KeyboardView: View {
    @ObservedObject var model: KeyboardModel

    /// Accent row + four key rows (Hungarian QWERTZ).
    static let keysHeight: CGFloat = 268
    static let nudgeHeight: CGFloat = 132

    private let accents = ["á", "é", "í", "ó", "ö", "ő", "ú", "ü", "ű"]
    private let letters = [["q", "w", "e", "r", "t", "z", "u", "i", "o", "p"],
                           ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
                           ["y", "x", "c", "v", "b", "n", "m"]]
    private let digits = [["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
                          ["-", "/", ":", ";", "(", ")", "€", "&", "@", "\""],
                          [".", ",", "?", "!", "'"]]
    private let symbols = [["[", "]", "{", "}", "#", "%", "^", "*", "+", "="],
                           ["_", "\\", "|", "~", "<", ">", "$", "£", "¥", "•"],
                           [".", ",", "?", "!", "'"]]

    var body: some View {
        VStack(spacing: 8) {
            if model.nudge != nil { nudgeCard.transition(.move(edge: .bottom).combined(with: .opacity)) }
            if model.layer == .letters { accentRow }
            keys
        }
        .padding(.horizontal, 3)
        .padding(.top, 6)
        .padding(.bottom, 4)
        .frame(maxHeight: .infinity, alignment: .bottom)
        .background(LinearGradient(colors: [Color(red: 0.07, green: 0.09, blue: 0.20), Color(red: 0.04, green: 0.05, blue: 0.10)],
                                   startPoint: .top, endPoint: .bottom))
        .animation(.snappy, value: model.nudge)
    }

    /// Rose-tinted card: heart tile, message, "Átírom" (white) and "Mégis elküldöm" (glass).
    private var nudgeCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 12) {
                IconTile(icon: "heart", color: SF.rose, size: 34, iconSize: 17)
                Text(model.message).font(.system(size: 15, weight: .semibold)).foregroundStyle(.white)
                    .fixedSize(horizontal: false, vertical: true)
                    .lineLimit(3)
            }
            HStack(spacing: 10) {
                CapsuleButton(title: L("Átírom"), filled: true, height: 40) { model.acknowledge() }
                CapsuleButton(title: L("Mégis elküldöm"), height: 40) { model.acknowledge() }
            }
        }
        .padding(12)
        .frame(height: Self.nudgeHeight - 10)
        .sfCard(RoundedRectangle(cornerRadius: 22, style: .continuous),
                tint: LinearGradient(colors: [SF.rose.opacity(0.35), SF.sunset.opacity(0.22)], startPoint: .leading, endPoint: .trailing))
        .padding(.horizontal, 3)
        .accessibilityElement(children: .contain)
    }

    private var accentRow: some View {
        HStack(spacing: 5) {
            ForEach(accents, id: \.self) { c in
                key(model.upper ? c.uppercased() : c, height: 36, fill: 0.14) { model.type(c) }
            }
        }
    }

    private var keys: some View {
        let rows = model.layer == .letters ? letters : model.layer == .digits ? digits : symbols
        return VStack(spacing: 10) {
            row(rows[0])
            row(rows[1])
            HStack(spacing: 5) {
                special(model.layer == .letters ? (model.capsLock ? "⇪" : "⇧") : (model.layer == .digits ? "#+=" : "123"),
                        width: 44, highlighted: model.layer == .letters && (model.shifted || model.capsLock)) { model.shiftTapped() }
                    .accessibilityLabel(model.layer == .letters ? L("Shift") : L("Szimbólumok"))
                row(rows[2])
                RepeatKey { model.backspace() }
                    .accessibilityLabel(L("Törlés"))
            }
            HStack(spacing: 5) {
                special(model.layer == .letters ? "123" : "ABC", width: 50) { model.toggleLayer() }
                if model.needsGlobe {
                    special("🌐", width: 42) { model.nextKeyboard() }.accessibilityLabel(L("Következő billentyűzet"))
                }
                Button { model.space() } label: {
                    Text("SafeFrame").font(.system(size: 15, weight: .medium)).foregroundStyle(SF.text60)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(Color.white.opacity(0.24), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(L("Szóköz"))
                special("↵", width: 64) { model.newline() }.accessibilityLabel(L("Új sor"))
            }
        }
    }

    private func row(_ chars: [String]) -> some View {
        HStack(spacing: 5) {
            ForEach(chars, id: \.self) { c in
                key(model.upper ? c.uppercased() : c, height: 44, fill: 0.24) { model.type(c) }
            }
        }
    }

    private func key(_ title: String, height: CGFloat, fill: Double, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: height > 40 ? 22 : 19))
                .foregroundStyle(.white)
                .frame(maxWidth: .infinity, minHeight: height)
                .background(Color.white.opacity(fill), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .contentShape(Rectangle())
        }
        .buttonStyle(KeyPressStyle())
    }

    private func special(_ title: String, width: CGFloat, highlighted: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.system(size: 16, weight: .semibold)).foregroundStyle(highlighted ? SF.onWhite : .white)
                .frame(width: width, height: 44)
                .background(highlighted ? Color.white : Color.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .contentShape(Rectangle())
        }
        .buttonStyle(KeyPressStyle())
    }
}

/// Pressed keys brighten, like the system keyboard.
private struct KeyPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .brightness(configuration.isPressed ? 0.25 : 0)
            .scaleEffect(configuration.isPressed ? 0.96 : 1)
    }
}

/// Backspace: deletes once on touch, then repeats while held (after 0.45 s, every 0.08 s).
private struct RepeatKey: View {
    let action: () -> Void
    @State private var timer: Timer?
    @State private var pressed = false

    var body: some View {
        Text("⌫").font(.system(size: 18, weight: .semibold)).foregroundStyle(.white)
            .frame(width: 44, height: 44)
            .background(Color.white.opacity(pressed ? 0.3 : 0.12), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        guard !pressed else { return }
                        pressed = true
                        action()
                        timer = Timer.scheduledTimer(withTimeInterval: 0.45, repeats: false) { _ in
                            Task { @MainActor in
                                guard pressed else { return }
                                timer = Timer.scheduledTimer(withTimeInterval: 0.08, repeats: true) { _ in
                                    Task { @MainActor in action() }
                                }
                            }
                        }
                    }
                    .onEnded { _ in
                        pressed = false
                        timer?.invalidate()
                        timer = nil
                    }
            )
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { action() }
    }
}
