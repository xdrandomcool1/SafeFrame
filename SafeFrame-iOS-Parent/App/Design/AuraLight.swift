import SwiftUI

// The aura (4.2.1, the website's look): the protection is a light around whatever matters now.
//
// Rules, the same as on the site (docs/DESIGN_SYSTEM.md "The aura in the iPhone app"):
//  - one light per page, on the one thing the page is about at that moment;
//  - its colour means something (`AuraMood`), it is never decoration on a second card;
//  - nothing loops: it comes up once, drifts only with the scroll position, sends one wave when
//    something was sent, and rests. Reduce Motion and Low Power Mode show it still.

/// What the light says. The colours are the site's (`LIGHT` in web/static/aura.js).
enum AuraMood: Equatable {
    /// The protection runs, the day goes on.
    case ember
    /// Looking, waiting, locked: calm.
    case sage
    /// An SOS.
    case blaze
    /// The protection is off or silent, or there is no data.
    case ash
    /// The family: a request, a welcome, the wordmark.
    case dawn
    /// A pause, bedtime, school time.
    case dusk

    var core: Color {
        switch self {
        case .ember: Color(hex: 0xFFC98C)
        case .sage: Color(hex: 0xEEF3CF)
        case .blaze: Color(hex: 0xFFC084)
        case .ash: Color(hex: 0xC9CDBB)
        case .dawn: Color(hex: 0xFFD9A4)
        case .dusk: Color(hex: 0xF5C08A)
        }
    }

    var glow: Color {
        switch self {
        case .ember: Color(hex: 0xFF6430)
        case .sage: Color(hex: 0x7FB07A)
        case .blaze: Color(hex: 0xFF431C)
        case .ash: Color(hex: 0x55695A)
        case .dawn: Color(hex: 0xFF7D3C)
        case .dusk: Color(hex: 0xC4502C)
        }
    }

    var far: Color {
        switch self {
        case .ember: Color(hex: 0x1C5F4C)
        case .sage: Color(hex: 0x175A55)
        case .blaze: Color(hex: 0x7A1F14)
        case .ash: Color(hex: 0x1B2B26)
        case .dawn: Color(hex: 0x8F3322)
        case .dusk: Color(hex: 0x1B5044)
        }
    }
}

extension View {
    /// Puts the page's light around this card. [mood] nil = this card is not lit now; the light goes
    /// out here while it comes up on another one. [wave]: every change sends one wave outwards.
    func sfAura(_ mood: AuraMood?, radius: CGFloat = Sf.cardRadius, spread: CGFloat = 74, wave: Int = 0) -> some View {
        background {
            ZStack {
                if let mood {
                    AuraLight(mood: mood, radius: radius, spread: spread, wave: wave)
                        .id(mood)
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.7), value: mood)
        }
        // The light falls behind the neighbouring cards, never over them.
        .zIndex(mood == nil ? 0 : -1)
    }
}

/// The light itself, drawn around the size it is given (as a card's background).
struct AuraLight: View {
    let mood: AuraMood
    var radius: CGFloat = Sf.cardRadius
    var spread: CGFloat = 74
    var wave = 0
    @Environment(\.accessibilityReduceMotion) private var reduce
    /// The card's place in its scroll view moves the folds of the light: scrolling back plays it backwards.
    @State private var scrolled: CGFloat = 0

    private var reach: CGFloat { spread * 2.7 }

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        Group {
            if AuraRenderer.shared != nil {
                AuraSurface(look: AuraLook(mood: mood, reach: reach, radius: radius, spread: spread,
                                           drift: still ? 0 : -scrolled * 0.0035), wave: wave, still: still)
                    .padding(-reach)
                    .onGeometryChange(for: CGFloat.self) { ($0.frame(in: .scrollView(axis: .vertical)).minY / 2).rounded() * 2 } action: { scrolled = $0 }
            } else {
                fallback
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// No GPU: the same light as three soft layers.
    private var fallback: some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        return ZStack {
            shape.fill(mood.far).padding(-spread * 0.4).blur(radius: spread * 0.6).opacity(0.8)
            shape.fill(mood.glow).padding(-spread * 0.1).blur(radius: spread * 0.32).opacity(0.6)
            shape.fill(mood.core).blur(radius: spread * 0.1).opacity(0.7)
        }
    }
}

/// The eclipse (the site's last picture): a dark disc with the light behind its edge and the shield, or
/// anything else, standing in it.
struct AuraDisc<Content: View>: View {
    var size: CGFloat = 220
    var mood: AuraMood = .dawn
    @ViewBuilder var content: Content

    var body: some View {
        ZStack {
            Circle().fill(SfPalette.night)
            content
        }
        .frame(width: size, height: size)
        .background { AuraLight(mood: mood, radius: size / 2, spread: size * 0.36) }
        .frame(maxWidth: .infinity)
    }
}
