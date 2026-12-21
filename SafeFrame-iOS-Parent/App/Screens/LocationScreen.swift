import MapKit
import SafeFrameParentKit
import SwiftUI

/// "Térkép" (4.0.0, was "Hol van?"): radically simpler and map-centric — one large map with the
/// child's pin, accuracy circle and saved places; a pill with name + motion + speed over it; one
/// compact card under it (freshness with an honest stale warning, accuracy, current place, one
/// primary Útvonal action); the saved places behind a single collapsed disclosure. Places stay on
/// this iPhone; the child's phone never sees them.
///
/// When the SOS card focused the map (`model.sosFocus`), the map shows the SOS signal's OWN
/// position, labelled as such with its own freshness — never the current position silently in its
/// place — and a button returns to the child's newest position.
struct LocationScreen: View {
    @Environment(AppModel.self) private var model
    @State private var adding = false
    /// The exact point captured when the add-place alert was opened (review fix): the
    /// confirmation saves THIS point, never a potentially newer heartbeat position re-read later.
    @State private var addingAt: ChildLocation?
    @State private var newName = ""

    var body: some View {
        let s = model.state
        let now = model.now
        let name = model.childName
        let focus = model.sosFocus
        // The shown position: the SOS signal's own fix when focused, otherwise the newest one.
        let shown = focus?.location ?? s.location
        ScrollView {
            VStack(spacing: Sf.gap) {
                if let loc = shown {
                    mapHero(loc, name: name, focus: focus, now: now)
                    summaryCard(loc, state: s, name: name, focus: focus, now: now)
                    // 4.1.0 dispatcher demo: the simulated dispatcher's status beside the SOS map.
                    if focus != nil {
                        ForEach(dispatcherBands(s)) { band in
                            DispatcherBandView(band: band, compact: true).sfCard()
                        }
                    }
                } else {
                    ContentUnavailableView {
                        Label("Még nincs helyadat", systemImage: "location.slash")
                    } description: {
                        Text("A gyerek telefonján engedélyezd a helymeghatározást a SafeFrame-nek (Mindig), és nyisd meg egyszer az appot.")
                    }
                    .foregroundStyle(SfPalette.ink2)
                    .sfCard()
                }
                placesDisclosure(s, shown: shown, focused: focus != nil)
                Text("A helyzet végponttól végpontig titkosítva érkezik; a szerver nem látja. A gyerek az appban látja, hogy megosztja.")
                    .font(.footnote).foregroundStyle(SfPalette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 4)
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.top, 4)
            .padding(.bottom, 24)
        }
        .scrollIndicators(.hidden)
        .sfPageBackground()
        .navigationTitle("Térkép")
        .childSwitcher(model)
        .refreshable { await model.syncOnce() }
        .alert("Mi legyen a hely neve?", isPresented: $adding) {
            TextField("Például: Nagyi", text: $newName)
            Button("Mentés") {
                if let l = addingAt {
                    _ = model.addPlace(name: newName, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM)
                }
                newName = ""
                addingAt = nil
            }
            Button("Mégse", role: .cancel) { newName = ""; addingAt = nil }
        } message: {
            Text("A hely \(model.childName) azon a pontján lesz, amit a térképen Most láttál, 150 méteres körrel.")
        }
    }

    /// Dispatcher bands of the active SOS 2.0 incidents (SIMULÁCIÓ – DEMÓ). Witness positions are
    /// shown only here, on the in-app SOS map — never in notifications, widgets or Live Activities.
    private func dispatcherBands(_ s: ParentState) -> [DispatcherBand] {
        s.sosIncidents.filter { $0.incident.isActive }.compactMap {
            DispatcherPresentation.band(for: $0.incident.id, in: s)
        }.filter { $0.status != nil }
    }

    /// The large map with the name/motion/speed pill over it, and — when focused — the SOS banner.
    @ViewBuilder private func mapHero(_ loc: ChildLocation, name: String, focus: SosFocus?, now: Int64) -> some View {
        ZStack(alignment: .topLeading) {
            ChildMap(location: loc, places: model.state.places, name: name, height: 400,
                     witnesses: focus != nil ? dispatcherBands(model.state).flatMap { band in
                         band.witnessFixes.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
                     } : [])
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: motionSymbol(loc.motion))
                    Text(pillText(loc, name: name)).fontWeight(.semibold)
                }
                .font(.subheadline)
                .foregroundStyle(SfPalette.ink)
                .padding(.horizontal, 14).padding(.vertical, 10)
                .glassEffect(.regular, in: Capsule())
                .accessibilityElement(children: .combine)
                if let focus {
                    // The map shows the SOS position: said in words, with the fix's own freshness.
                    HStack(spacing: 8) {
                        Image(systemName: "sos.circle.fill")
                        Text("SOS helyszíne · \(Fmt.signalTime(focus.atMillis))")
                        if SosMapRules.isStale(focus.location, now: now) { Text("· régi adat") }
                    }
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(SfPalette.onTerra)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(SfPalette.paperSerious, in: Capsule())
                    .accessibilityElement(children: .combine)
                    Button { model.clearSosFocus() } label: {
                        Label("Vissza a mostani helyhez", systemImage: "location")
                            .font(.footnote.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .controlSize(.small)
                    .tint(SfPalette.ink)
                }
            }
            .padding(12)
        }
        .clipShape(RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
    }

    /// The one compact card under the map: freshness (with the stale warning), accuracy, the
    /// current place, and the single primary Útvonal action on the shown coordinates.
    @ViewBuilder private func summaryCard(_ loc: ChildLocation, state: ParentState, name: String, focus: SosFocus?, now: Int64) -> some View {
        let stale = SosMapRules.isStale(loc, now: now)
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: stale ? "exclamationmark.triangle.fill" : "clock.fill")
                    .foregroundStyle(stale ? SfPalette.attention : SfPalette.sageLight)
                Text(focus != nil ? "Az SOS jelzés helye" : "\(name) legutóbbi helye")
                    .font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                Spacer(minLength: 8)
                Text(Fmt.relative(loc.atMillis, now: now))
                    .font(.footnote)
                    .foregroundStyle(stale ? SfPalette.attention : SfPalette.ink2)
            }
            .accessibilityElement(children: .combine)
            if stale {
                Text("Régi adat: a telefon talán ki van kapcsolva, vagy nincs internet.")
                    .font(.footnote).foregroundStyle(SfPalette.attention)
                    .fixedSize(horizontal: false, vertical: true)
            }
            FlowLayout(spacing: 16, lineSpacing: 8) {
                Label("±\(Int(loc.accuracy.rounded())) m pontosság", systemImage: "scope")
                if let place = placeName(state, at: loc, focused: focus != nil) {
                    Label(focus != nil ? "A jelzés \(place) területén" : "Most: \(place)",
                          systemImage: "mappin.circle.fill")
                        .foregroundStyle(SfPalette.positive)
                } else if focus == nil, !state.places.isEmpty {
                    Label("Ismert helyen kívül", systemImage: "mappin.circle")
                }
            }
            .font(.footnote)
            .foregroundStyle(SfPalette.ink2)
            if let url = directionsURL(loc) {
                Link(destination: url) {
                    Label("Útvonal", systemImage: "arrow.triangle.turn.up.right.diamond")
                        .fontWeight(.semibold).frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .tint(SfPalette.terraButton)
                .controlSize(.large)
                .accessibilityHint(focus != nil ? "Apple Maps útvonal az SOS helyszínére" : "Apple Maps útvonal a gyerek legutóbbi helyére")
            }
        }
        .sfCard()
    }

    /// Saved places behind one collapsed disclosure: list with delete, quick-add of Otthon/Iskola
    /// and a custom place at the shown point. Adding is offered only on the current position (not
    /// under an SOS focus), so a place is never saved by mistake at an old SOS point.
    @ViewBuilder private func placesDisclosure(_ s: ParentState, shown: ChildLocation?, focused: Bool) -> some View {
        DisclosureGroup {
            VStack(alignment: .leading, spacing: 12) {
                ForEach(s.places) { p in
                    let here = s.insidePlaces.contains(p.id)
                    HStack(spacing: 12) {
                        RowIcon(symbol: here ? "mappin.circle.fill" : "mappin.circle",
                                tint: here ? SfPalette.positive : SfPalette.ink2)
                        Text(p.name).font(.subheadline).foregroundStyle(SfPalette.ink)
                        Spacer(minLength: 8)
                        Text(here ? "Itt van" : "Nincs itt")
                            .font(.footnote).foregroundStyle(here ? SfPalette.positive : SfPalette.ink2)
                        Button { model.removePlace(p.id) } label: {
                            Image(systemName: "trash").font(.footnote).foregroundStyle(SfPalette.muted)
                                .frame(width: 30, height: 30)
                        }
                        .accessibilityLabel("\(p.name) törlése")
                    }
                    .accessibilityElement(children: .combine)
                }
                if !focused, let l = shown {
                    let missing = ["Otthon", "Iskola"].filter { n in !s.places.contains { $0.name == n } }
                    ForEach(missing, id: \.self) { n in
                        Button {
                            Haptics.tap()
                            _ = model.addPlace(name: n, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM)
                        } label: {
                            RowLabel(title: "\(n) itt van", subtitle: "Mentés a mostani helyén",
                                     symbol: n == "Otthon" ? "house" : "graduationcap", tint: SfPalette.terra)
                        }
                    }
                    if s.places.count < ParentReducer.maxPlaces {
                        Button {
                            // Capture the shown point NOW; the alert confirms against this exact
                            // coordinate even if a newer heartbeat arrives while it is open.
                            addingAt = l
                            adding = true
                        } label: {
                            RowLabel(title: "Új hely ezen a ponton", symbol: "plus", tint: SfPalette.terra, titleColor: SfPalette.terra)
                        }
                    }
                } else if s.places.isEmpty {
                    Text(focused
                         ? "SOS nézetben új helyet nem mentünk – előbb válts vissza a mostani helyhez."
                         : "Helyet akkor menthetsz, ha már látszik a gyerek a térképen.")
                        .font(.subheadline).foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Text("Szólunk, ha megérkezik vagy elmegy. A helyek csak ezen az iPhone-on vannak.")
                    .font(.footnote).foregroundStyle(SfPalette.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.top, 10)
        } label: {
            HStack(spacing: 12) {
                RowIcon(symbol: "mappin.and.ellipse", tint: SfPalette.sageLight)
                Text("Helyek").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                Spacer(minLength: 8)
                Text("\(s.places.count)").font(.footnote).foregroundStyle(SfPalette.ink2)
            }
            .contentShape(.rect)
        }
        .tint(SfPalette.ink2)
        .sfCard()
    }

    /// The names of the saved places the shown position is inside. On the current position this is
    /// the child's own reported geofence state; under an SOS focus it is computed locally for the
    /// SOS point, so the card never mixes the SOS point with the current geofence state.
    private func placeName(_ s: ParentState, at loc: ChildLocation, focused: Bool) -> String? {
        let inside = focused ? Geofence.update(s.places, insideBefore: [], loc).inside : s.insidePlaces
        let names = s.places.filter { inside.contains($0.id) }.map(\.name)
        return names.isEmpty ? nil : names.joined(separator: ", ")
    }

    private func pillText(_ loc: ChildLocation, name: String) -> String {
        let m = Labels.motion(loc.motion)
        if let k = loc.kmh, k > 0, loc.motion != .still { return "\(name) · \(m) · \(k) km/h" }
        return "\(name) · \(m)"
    }

    private func motionSymbol(_ m: ChildLocation.Motion) -> String {
        switch m {
        case .still: "figure.stand"
        case .walking: "figure.walk"
        case .cycling: "bicycle"
        case .vehicle: "car.fill"
        case .unknown: "location"
        }
    }
}

/// The map (dark, no points of interest), the accuracy circle, the saved places and the child as a
/// sand disc with a terracotta ring. The name/motion pill and any SOS banner are overlaid by the
/// screen, so the same map serves the current position and the SOS focus.
private struct ChildMap: View {
    let location: ChildLocation
    let places: [Place]
    let name: String
    var height: CGFloat = 330
    /// 4.1.0 dispatcher demo: witness positions, only while the map shows an SOS.
    var witnesses: [CLLocationCoordinate2D] = []
    @State private var position: MapCameraPosition = .automatic

    var body: some View {
        let c = CLLocationCoordinate2D(latitude: location.latitude, longitude: location.longitude)
        Map(position: $position, interactionModes: [.pan, .zoom]) {
            ForEach(places) { p in
                MapCircle(center: CLLocationCoordinate2D(latitude: p.latitude, longitude: p.longitude), radius: p.radiusM)
                    .foregroundStyle(SfPalette.sage.opacity(0.18))
                    .stroke(SfPalette.sageLight.opacity(0.6), lineWidth: 1)
            }
            MapCircle(center: c, radius: max(location.accuracy, 10))
                .foregroundStyle(SfPalette.terra.opacity(0.16))
                .stroke(SfPalette.terra.opacity(0.55), lineWidth: 1.5)
            ForEach(Array(witnesses.enumerated()), id: \.offset) { _, w in
                Annotation("Szemtanú", coordinate: w, anchor: .bottom) {
                    Image(systemName: "camera.circle.fill")
                        .font(.title2)
                        .foregroundStyle(SfPalette.cream, SfPalette.paperAttention)
                        .shadow(color: .black.opacity(0.4), radius: 4, y: 2)
                        .accessibilityLabel("Szemtanú jelzése (szimuláció)")
                }
            }
            Annotation(name, coordinate: c, anchor: .center) {
                Avatar(name: name, size: 36)
                    .overlay { Circle().strokeBorder(SfPalette.terra, lineWidth: 3) }
                    .shadow(color: .black.opacity(0.45), radius: 6, y: 3)
            }
            .annotationTitles(.hidden)
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
        .mapControls { }
        .environment(\.colorScheme, .dark)
        .frame(height: height)
        .onAppear { center(c, animated: false) }
        .onChange(of: location) { _, l in center(CLLocationCoordinate2D(latitude: l.latitude, longitude: l.longitude), animated: true) }
        .accessibilityLabel("Térkép: \(name) helye")
    }

    private func center(_ c: CLLocationCoordinate2D, animated: Bool) {
        let region = MapCameraPosition.region(MKCoordinateRegion(center: c, latitudinalMeters: 1100, longitudinalMeters: 1100))
        if animated { withAnimation(.smooth(duration: 0.8)) { position = region } } else { position = region }
    }
}
