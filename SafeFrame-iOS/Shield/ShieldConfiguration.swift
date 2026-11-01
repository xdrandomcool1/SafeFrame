import ManagedSettings
import ManagedSettingsUI
import UIKit

/// The shield the child sees on a blocked app: "Mára ennyi volt" + "Több időt kérek".
final class ShieldConfigurationProvider: ShieldConfigurationDataSource {
    override func configuration(shielding _: Application) -> ShieldConfiguration { make() }
    override func configuration(shielding _: Application, in _: ActivityCategory) -> ShieldConfiguration { make() }
    override func configuration(shielding _: WebDomain) -> ShieldConfiguration { make() }
    override func configuration(shielding _: WebDomain, in _: ActivityCategory) -> ShieldConfiguration { make() }

    private func make() -> ShieldConfiguration {
        let reason = UserDefaults(suiteName: "group.com.childsafety.engine")?.string(forKey: "shield_reason") ?? ""
        let subtitle: String
        switch reason {
        case "pause": subtitle = NSLocalizedString("Most szünet van. Ha fontos, kérj több időt.", comment: "")
        case "downtime": subtitle = NSLocalizedString("Pihenőidő van. Holnap reggel újra használhatod.", comment: "")
        case "category": subtitle = NSLocalizedString("Ezt az appot a megállapodásotok szerint most nem használhatod.", comment: "")
        default: subtitle = NSLocalizedString("A mai időkeret elfogyott. Ha fontos, kérj több időt.", comment: "")
        }
        return ShieldConfiguration(
            backgroundBlurStyle: .systemUltraThinMaterialDark,
            backgroundColor: UIColor(red: 7 / 255, green: 9 / 255, blue: 20 / 255, alpha: 0.85),
            icon: UIImage(named: "sf.shield.26")?.withTintColor(.white, renderingMode: .alwaysOriginal),
            title: .init(text: NSLocalizedString("Mára ennyi volt", comment: ""), color: .white),
            subtitle: .init(text: subtitle, color: UIColor(white: 1, alpha: 0.75)),
            primaryButtonLabel: .init(text: NSLocalizedString("Több időt kérek", comment: ""), color: .white),
            primaryButtonBackgroundColor: UIColor(red: 74 / 255, green: 125 / 255, blue: 1, alpha: 1),
            secondaryButtonLabel: .init(text: NSLocalizedString("Rendben", comment: ""), color: UIColor(white: 1, alpha: 0.8)))
    }
}
