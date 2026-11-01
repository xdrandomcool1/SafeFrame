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

    override func viewDidLoad() {
        super.viewDidLoad()
        model.insert = { [weak self] in self?.textDocumentProxy.insertText($0) }
        model.deleteBackward = { [weak self] in self?.textDocumentProxy.deleteBackward() }
        model.nextKeyboard = { [weak self] in self?.advanceToNextInputMode() }
        model.contextBefore = { [weak self] in self?.textDocumentProxy.documentContextBeforeInput ?? "" }
        model.needsGlobe = needsInputModeSwitchKey
        let host = UIHostingController(rootView: KeyboardView(model: model))
        host.view.backgroundColor = .clear
        host.sizingOptions = .intrinsicContentSize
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
    }

    override func textDidChange(_: UITextInput?) { model.textChanged() }
}

@MainActor
final class KeyboardModel: ObservableObject {
    @Published var nudge: RiskCategory?
    @Published var shifted = true
    @Published var numbers = false
    var needsGlobe = true

    var insert: (String) -> Void = { _ in }
    var deleteBackward: () -> Void = {}
    var nextKeyboard: () -> Void = {}
    var contextBefore: () -> String = { "" }

    private let classifier = LexiconTextRiskClassifier()
    private let queue = DispatchQueue(label: "safeframe.classifier", qos: .utility)
    private var pending: DispatchWorkItem?
    /// The child already answered for this text: don't ask again until it changes.
    private var acknowledgedHash: Int?
    private var nudgesOn: Bool { SharedStore.loadState().keyboardNudges }

    func type(_ s: String) {
        insert(shifted && !numbers ? s.uppercased() : s)
        if shifted { shifted = false }
        textChanged()
    }

    func backspace() { deleteBackward(); textChanged() }

    func textChanged() {
        pending?.cancel()
        let text = contextBefore()
        let work = DispatchWorkItem { [classifier, weak self] in
            let result = classifier.classify(text)
            DispatchQueue.main.async { self?.assessed(result, hash: text.hashValue) }
        }
        pending = work
        queue.asyncAfter(deadline: .now() + 0.3, execute: work)
    }

    private func assessed(_ r: RiskAssessment, hash: Int) {
        guard nudgesOn, r.shouldNudge, let c = r.category, hash != acknowledgedHash else {
            if !r.shouldNudge { nudge = nil }
            return
        }
        if nudge == nil {
            // Category, severity and time only. The text itself is never stored.
            SharedStore.recordSignal(SignalCategory(c), Severity(r.level))
        }
        nudge = c
    }

    /// "Átírom": select nothing, just let the child edit; "Mégis elküldöm": hide the card.
    func acknowledge() {
        acknowledgedHash = contextBefore().hashValue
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

    private let letters = [["q", "w", "e", "r", "t", "z", "u", "i", "o", "p"],
                           ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
                           ["y", "x", "c", "v", "b", "n", "m"]]
    private let digits = [["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
                          ["-", "/", ":", ";", "(", ")", "€", "&", "@", "\""],
                          [".", ",", "?", "!", "'"]]

    var body: some View {
        VStack(spacing: 10) {
            if model.nudge != nil { nudgeCard.transition(.move(edge: .bottom).combined(with: .opacity)) }
            keys
        }
        .padding(.horizontal, 4)
        .padding(.top, 8)
        .padding(.bottom, 4)
        .animation(.snappy, value: model.nudge)
    }

    /// Rose-tinted card: heart tile, message, "Átírom" (white) and "Mégis elküldöm" (glass).
    private var nudgeCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 12) {
                IconTile(icon: "heart", color: SF.rose, size: 36, iconSize: 18)
                Text(model.message).font(.system(size: 16, weight: .semibold)).foregroundStyle(.white)
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack(spacing: 10) {
                CapsuleButton(title: L("Átírom"), filled: true) { model.acknowledge() }
                CapsuleButton(title: L("Mégis elküldöm")) { model.acknowledge() }
            }
        }
        .padding(14)
        .sfCard(RoundedRectangle(cornerRadius: 24, style: .continuous),
                tint: LinearGradient(colors: [SF.rose.opacity(0.35), SF.sunset.opacity(0.22)], startPoint: .leading, endPoint: .trailing))
        .padding(.horizontal, 4)
        .accessibilityElement(children: .contain)
    }

    private var keys: some View {
        let rows = model.numbers ? digits : letters
        return VStack(spacing: 11) {
            row(rows[0])
            row(rows[1])
            HStack(spacing: 6) {
                special(model.numbers ? "#+=" : "⇧", width: 44) { model.shifted.toggle() }
                    .opacity(model.numbers ? 0.6 : 1)
                row(rows[2])
                special("⌫", width: 44) { model.backspace() }
                    .accessibilityLabel(L("Törlés"))
            }
            HStack(spacing: 6) {
                special(model.numbers ? "ABC" : "123", width: 52) { model.numbers.toggle() }
                if model.needsGlobe {
                    special("🌐", width: 44) { model.nextKeyboard() }.accessibilityLabel(L("Következő billentyűzet"))
                }
                Button { model.type(" ") } label: {
                    Text("SafeFrame").font(.system(size: 15, weight: .medium)).foregroundStyle(SF.text60)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(Color.white.opacity(0.22), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)
                .accessibilityLabel(L("Szóköz"))
                special("↵", width: 70) { model.type("\n") }.accessibilityLabel(L("Új sor"))
            }
        }
    }

    private func row(_ chars: [String]) -> some View {
        HStack(spacing: 6) {
            ForEach(chars, id: \.self) { c in
                Button { model.type(c) } label: {
                    Text(model.shifted && !model.numbers ? c.uppercased() : c)
                        .font(.system(size: 22))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(Color.white.opacity(0.22), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        }
    }

    private func special(_ title: String, width: CGFloat, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.system(size: 17, weight: .medium)).foregroundStyle(.white)
                .frame(width: width, height: 44)
                .background(Color.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 9, style: .continuous))
        }
        .buttonStyle(.plain)
    }
}
