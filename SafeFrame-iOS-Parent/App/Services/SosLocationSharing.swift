import CoreLocation
import Foundation
import SafeFrameParentKit
import SwiftUI

// SOS 2.0 (4.0): the parent's own position shared with the child's phone for one active incident.
//
// Rules (docs/PAIRING_PROTOCOL.md §10, SosIncidentModels.swift):
// - Explicit opt-in per incident, ACTIVE incidents only; stopped on resolve or opt-out.
// - One-shot per tap: each "share" sends a single foreground fix, not a continuous stream.
//   The parent taps "Frissítem" to send an updated fix; nothing runs in the background.
// - Expiring (max `SosLocationShare.maxTtlMs` = 1 h), latest-only per parent, no history.
// - Location permission is requested only at the moment of opt-in, never at launch.
// - Foreground-only: iOS gives a when-in-use fix while the app is open; there is no background
//   location for this app (UIBackgroundModes has only `fetch`). The UI says so honestly.
// - A late fix (arriving after opt-out or incident resolve) is never sent: `handleLocation`
//   checks `sharingIncidentId` before invoking the pending closure.

@MainActor
@Observable
final class SosLocationSharing {
    private let manager = CLLocationManager()
    private var delegate: Delegate?
    /// The incident this iPhone is currently sharing its position for (nil = not sharing).
    private(set) var sharingIncidentId: String?
    /// The child's family id that owns the current share (nil in demo mode or when not sharing).
    private(set) var sharingFamilyId: String?
    /// The last fix sent, for the UI's "shared X ago" line.
    private(set) var lastSharedAt: Int64 = 0
    private(set) var lastError: String?
    /// One-shot continuation waiting for the first fix after opt-in.
    private var pendingShare: ((CLLocation) -> Void)?

    var authorizationStatus: CLAuthorizationStatus { manager.authorizationStatus }

    var canRequestPermission: Bool {
        manager.authorizationStatus == .notDetermined
    }

    var isAuthorized: Bool {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways: true
        default: false
        }
    }

    init() {
        let d = Delegate()
        delegate = d
        manager.delegate = d
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.distanceFilter = 50
        d.onLocation = { [weak self] loc in self?.handleLocation(loc) }
        d.onError = { [weak self] message in self?.handleError(message) }
        d.onAuthorizationChange = { [weak self] status in self?.handleAuthorizationChange(status) }
    }

    /// Opt in for one incident: asks for permission if needed, then requests a single fix.
    /// `onFix` receives the location to send through `ParentReducer.sosShareLocation`.
    /// Returns false when the system will not give a fix (denied/restricted).
    ///
    /// When the status is `.notDetermined`, the system alert is shown; the pending share is
    /// resumed by `handleAuthorizationChange` once the user answers.
    func startSharing(incidentId: String, familyId: String? = nil, onFix: @escaping (CLLocation) -> Void) -> Bool {
        switch manager.authorizationStatus {
        case .notDetermined:
            pendingShare = onFix
            sharingIncidentId = incidentId
            sharingFamilyId = familyId
            lastError = nil
            manager.requestWhenInUseAuthorization()
            return true
        case .authorizedWhenInUse, .authorizedAlways:
            sharingIncidentId = incidentId
            sharingFamilyId = familyId
            lastError = nil
            manager.requestLocation()
            return true
        case .denied, .restricted:
            lastError = "A helymeghatározás nincs engedélyezve. Kapcsold be a Beállításokban."
            return false
        @unknown default:
            lastError = "A helymeghatározás nem érhető el."
            return false
        }
    }

    /// Opt out: stops sharing for the current incident. The child keeps the last share until it
    /// expires (`SosLocationShare.maxTtlMs`); no new fixes are sent. Any fix still in flight
    /// is discarded by the `sharingIncidentId` guard in `handleLocation`.
    func stopSharing() {
        sharingIncidentId = nil
        sharingFamilyId = nil
        pendingShare = nil
        manager.stopUpdatingLocation()
    }

    /// Called when a child is removed locally: stops sharing if that child owns the active share.
    func stopSharing(forFamily familyId: String) {
        if sharingFamilyId == familyId { stopSharing() }
    }

    /// Called by the app when an incident resolves: sharing stops at once.
    func incidentResolved(incidentId: String) {
        if sharingIncidentId == incidentId { stopSharing() }
    }

    // MARK: Delegate callbacks

    /// The system authorization alert was answered (or the status changed in Settings).
    /// Resume the pending one-shot request on grant; fail cleanly on denial.
    private func handleAuthorizationChange(_ status: CLAuthorizationStatus) {
        switch status {
        case .authorizedWhenInUse, .authorizedAlways:
            // Permission granted — if a share is pending for an incident we are still
            // opted into, request the fix now.
            if pendingShare != nil, sharingIncidentId != nil {
                lastError = nil
                manager.requestLocation()
            }
        case .denied, .restricted:
            // Permission denied — fail the pending share cleanly and stop.
            if pendingShare != nil || sharingIncidentId != nil {
                pendingShare = nil
                sharingIncidentId = nil
                sharingFamilyId = nil
                lastError = "A helymeghatározás nincs engedélyezve. Kapcsold be a Beállításokban."
            }
        case .notDetermined:
            break // Still waiting for the user's choice; the pending share stays armed.
        @unknown default:
            break
        }
    }

    /// A location fix arrived. Guard: only deliver when we are still opted into an incident
    /// and a share is pending — a late fix after opt-out or resolve is discarded.
    private func handleLocation(_ location: CLLocation) {
        guard sharingIncidentId != nil, let onFix = pendingShare else { return }
        pendingShare = nil
        lastSharedAt = Date().millis
        lastError = nil
        onFix(location)
    }

    private func handleError(_ message: String) {
        // A failure (e.g. location unknown) clears the pending share but keeps the opt-in
        // state, so the parent can tap "Frissítem" to try again.
        pendingShare = nil
        lastError = message
    }

    private final class Delegate: NSObject, CLLocationManagerDelegate {
        var onLocation: ((CLLocation) -> Void)?
        var onError: ((String) -> Void)?
        var onAuthorizationChange: ((CLAuthorizationStatus) -> Void)?

        func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
            onAuthorizationChange?(manager.authorizationStatus)
        }

        func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
            guard let loc = locations.last else { return }
            onLocation?(loc)
        }

        func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
            let message: String
            if let clError = error as? CLError {
                switch clError.code {
                case .denied:
                    message = "A helymeghatározás nincs engedélyezve."
                case .locationUnknown:
                    message = "A helyzet egyelőre nem határozható meg. Próbáld újra."
                default:
                    message = "A helyzet nem határozható meg. Próbáld újra."
                }
            } else {
                message = "A helyzet nem határozható meg."
            }
            onError?(message)
        }
    }
}
