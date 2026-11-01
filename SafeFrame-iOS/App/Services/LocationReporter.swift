import CoreLocation
import Foundation
import SafeFrameKit
import UIKit

/// Child phone only: shares the position and speed with the parent phone, end-to-end encrypted.
/// "Mindig" access keeps it going in the background (iOS shows the blue location indicator to the
/// child); "Használat közben" shares only while the app is open.
@MainActor
final class LocationReporter: NSObject, ObservableObject {
    static let shared = LocationReporter()

    enum Access { case notDetermined, whileUsing, always, denied }

    @Published private(set) var access: Access = .notDetermined
    /// Why the last attempt failed, for Settings → Ellenőrzés (nil when fine).
    @Published private(set) var lastError: String?
    /// The next fix is sent even if coarse (indoors, Wi-Fi only): someone asked for it.
    private var forceNext = false
    private let manager = CLLocationManager()
    private var lastSent: ChildLocation?

    override private init() {
        super.init()
        manager.delegate = self
        manager.activityType = .otherNavigation
        // With automatic pausing a phone that lies still stops reporting entirely, and the
        // parent's "Hol van?" never fills; the 30 m filter keeps it cheap instead.
        manager.pausesLocationUpdatesAutomatically = false
        access = Self.map(manager.authorizationStatus)
    }

    /// Onboarding / settings: "Használat közben" first, then iOS offers "Mindig" on its own.
    func requestAccess() {
        switch manager.authorizationStatus {
        case .notDetermined: manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse: manager.requestAlwaysAuthorization()
        case .denied, .restricted:
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        default: break
        }
    }

    /// Called on launch (also when iOS relaunches the app for a significant location change)
    /// and whenever the app comes to the foreground.
    func start() {
        guard AppFlavor.role == .child else { return }
        access = Self.map(manager.authorizationStatus)
        switch access {
        case .always:
            manager.allowsBackgroundLocationUpdates = true
            manager.showsBackgroundLocationIndicator = true
            manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
            manager.distanceFilter = 30
            manager.startUpdatingLocation()
            manager.startMonitoringSignificantLocationChanges()
        case .whileUsing:
            manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
            manager.distanceFilter = 30
            manager.startUpdatingLocation()
        case .notDetermined, .denied:
            break
        }
    }

    func stop() {
        manager.stopUpdatingLocation()
        manager.stopMonitoringSignificantLocationChanges()
    }

    /// One fresh position now (after pairing, or as a keep-alive), whatever the throttle says.
    func sendNow() {
        access = Self.map(manager.authorizationStatus)
        guard AppFlavor.role == .child else { return }
        guard access == .always || access == .whileUsing else {
            lastError = L("Nincs engedély a helymeghatározásra")
            return
        }
        lastSent = nil
        forceNext = true
        lastError = nil
        manager.requestLocation()
        manager.startUpdatingLocation() // requestLocation alone can give up indoors
    }

    /// While the app runs: a position at least every 5 minutes even if the child does not move,
    /// so the parent sees it is current.
    func keepAlive() {
        guard let last = lastSent else { return sendNow() }
        if Date().millis - last.atMillis >= 5 * 60_000 { sendNow() }
    }

    /// Once a minute while moving slowly, every 20 s in a vehicle, or after 150 m.
    private func shouldSend(_ l: ChildLocation) -> Bool {
        guard let last = lastSent else { return true }
        let gap = l.atMillis - last.atMillis
        let moved = CLLocation(latitude: l.latitude, longitude: l.longitude)
            .distance(from: CLLocation(latitude: last.latitude, longitude: last.longitude))
        let interval: Int64 = l.motion == .vehicle ? 20_000 : 60_000
        return gap >= interval || moved >= 150
    }

    fileprivate func received(_ l: ChildLocation) {
        // Before pairing there is nobody to send to: don't let that fix throttle the first real one.
        guard SyncService.isPaired else { return }
        guard l.accuracy >= 0, l.accuracy <= (forceNext ? 3000 : 200), shouldSend(l) else { return }
        forceNext = false
        lastError = nil
        lastSent = l
        Task { await FamilyActions.shareLocation(l) }
    }

    fileprivate func authorizationChanged(_ status: CLAuthorizationStatus) {
        access = Self.map(status)
        if access == .whileUsing { manager.requestAlwaysAuthorization() }
        start()
    }

    private static func map(_ s: CLAuthorizationStatus) -> Access {
        switch s {
        case .authorizedAlways: .always
        case .authorizedWhenInUse: .whileUsing
        case .denied, .restricted: .denied
        default: .notDetermined
        }
    }
}

extension LocationReporter: CLLocationManagerDelegate {
    nonisolated func locationManager(_: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let c = locations.last else { return }
        let l = ChildLocation(latitude: c.coordinate.latitude, longitude: c.coordinate.longitude,
                              accuracy: c.horizontalAccuracy, speed: c.speed, atMillis: c.timestamp.millis)
        Task { @MainActor in LocationReporter.shared.received(l) }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in LocationReporter.shared.authorizationChanged(status) }
    }

    nonisolated func locationManager(_: CLLocationManager, didFailWithError error: Error) {
        let message = (error as? CLError)?.code == .denied ? L("Nincs engedély a helymeghatározásra") : L("A telefon most nem talál helyzetet")
        Task { @MainActor in LocationReporter.shared.lastError = message }
    }
}
