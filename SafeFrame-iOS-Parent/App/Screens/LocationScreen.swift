import MapKit
import SafeFrameParentKit
import SwiftUI

/// "Térkép": the map IS the page. It runs under the bars, and one glass panel floats over its foot:
/// who and how they move, how fresh the position is (an honest stale warning), the current place, and
/// one primary action, Útvonal. The saved places open in a sheet; they stay on this iPhone and the
/// child's phone never sees them.
///
/// When the SOS card focused the map (`model.sosFocus`), the map shows the SOS signal's OWN
/// position, labelled as such with its own freshness — never the current position silently in its
/// place — and a button returns to the child's newest position.
struct LocationScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dts
    @State private var showPlaces = false
    @State private var recenter = 0
    @State private var syncing = false

    var body: some View {
        let s = model.state
        let focus = model.sosFocus
        // The shown position: the SOS signal's own fix when focused, otherwise the newest one.
        let shown = focus?.location ?? s.location
        Group {
            if let loc = shown {
                ChildMap(location: loc, places: s.places, name: model.childName, recenter: recenter,
                         witnesses: focus != nil ? dispatcherBands(s).flatMap { band in
                             band.witnessFixes.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
                         } : [])
                    .safeAreaInset(edge: .bottom, spacing: 0) {
                        panel(loc, state: s, focus: focus, now: model.now)
                            .padding(.horizontal, 12).padding(.bottom, 10)
                    }
            } else {
                ContentUnavailableView {
                    Label("Még nincs helyadat", systemImage: "location.slash")
                } description: {
                    Text("A gyerek telefonján engedélyezd a helymeghatározást a SafeFrame-nek (Mindig), és nyisd meg egyszer az appot.")
                } actions: {
                    Button("Mentett helyek", systemImage: "mappin.and.ellipse") { showPlaces = true }
                        .buttonStyle(.bordered).buttonBorderShape(.capsule)
                }
                .foregroundStyle(SfPalette.ink2)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background { ForestBackground() }
            }
        }
        .navigationTitle("Térkép")
        .toolbar(removing: .title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarLeading) {
                Button("Frissítés", systemImage: "arrow.clockwise") {
                    Task { syncing = true; await model.syncOnce(); syncing = false }
                }
                .disabled(syncing)
                if shown != nil {
                    Button("Középre", systemImage: "scope") { Haptics.selection(); recenter += 1 }
                }
            }
        }
        .childSwitcher(model)
        .sheet(isPresented: $showPlaces) { PlacesSheet() }
    }

    /// Dispatcher bands of the active SOS 2.0 incidents (SIMULÁCIÓ – DEMÓ). Witness positions are
    /// shown only here, on the in-app SOS map — never in notifications, widgets or Live Activities.
    private func dispatcherBands(_ s: ParentState) -> [DispatcherBand] {
        s.sosIncidents.filter { $0.incident.isActive }.compactMap {
            DispatcherPresentation.band(for: $0.incident.id, in: s)
        }.filter { $0.status != nil }
    }

    /// The one floating panel: glass over the map. Buttons inside are bordered, never glass on glass.
    private func panel(_ loc: ChildLocation, state: ParentState, focus: SosFocus?, now: Int64) -> some View {
        let shape = RoundedRectangle(cornerRadius: 30, style: .continuous)
        return Group {
            if dts.isAccessibilitySize {
                ScrollView { panelContent(loc, state: state, focus: focus, now: now).padding(18) }.frame(maxHeight: 380)
            } else {
                panelContent(loc, state: state, focus: focus, now: now).padding(18)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(shape)
        .glassEffect(.regular.tint(SfPalette.deep.opacity(0.55)), in: shape)
    }

    private func panelContent(_ loc: ChildLocation, state: ParentState, focus: SosFocus?, now: Int64) -> some View {
        let stale = SosMapRules.isStale(loc, now: now)
        return VStack(alignment: .leading, spacing: 14) {
            if let focus {
                // The map shows the SOS position: said in words, with the way back.
                AdaptiveStack(spacing: 8) {
                    Label("SOS helyszíne · \(Fmt.signalTime(focus.atMillis))", systemImage: "sos.circle.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(SfPalette.onTerra)
                        .padding(.horizontal, 12).padding(.vertical, 7)
                        .background(SfPalette.paperSerious, in: Capsule())
                    Spacer(minLength: 0)
                    Button("Mostani hely", systemImage: "location") { model.clearSosFocus() }
                        .font(.footnote.weight(.semibold))
                        .buttonStyle(.bordered).buttonBorderShape(.capsule).tint(SfPalette.ink)
                        .accessibilityHint("Vissza a gyerek mostani helyéhez")
                }
            }
            HStack(spacing: 14) {
                Image(systemName: motionSymbol(loc.motion))
                    .font(.title2.weight(.semibold)).foregroundStyle(SfPalette.paperInk)
                    .frame(width: 48, height: 48)
                    .background(LinearGradient(colors: [SfPalette.sand2, SfPalette.sand], startPoint: .top, endPoint: .bottom), in: Circle())
                    .contentTransition(.symbolEffect(.replace))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(headline(loc, state: state, focused: focus != nil))
                        .sfDisplay(22, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("\(motionText(loc)) · \(Fmt.relative(loc.atMillis, now: now)) · ±\(Int(loc.accuracy.rounded())) m")
                        .font(.subheadline).foregroundStyle(stale ? SfPalette.attention : SfPalette.ink2)
                        .accessibilityLabel("\(motionText(loc)), \(Fmt.relative(loc.atMillis, now: now)), pontosság \(Int(loc.accuracy.rounded())) méter")
                }
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .combine)
            if stale {
                Label("Régi adat: a telefon talán ki van kapcsolva, vagy nincs internet.", systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote).foregroundStyle(SfPalette.attention)
                    .fixedSize(horizontal: false, vertical: true)
            }
            // 4.1.0 dispatcher demo: the simulated dispatcher's status beside the SOS map.
            if focus != nil {
                let bands = dispatcherBands(state)
                if !bands.isEmpty {
                    ScrollView {
                        VStack(spacing: 12) { ForEach(bands) { DispatcherBandView(band: $0, compact: true) } }
                    }
                    .frame(height: 170)
                }
            }
            AdaptiveStack(spacing: 10) {
                if let url = directionsURL(loc) {
                    Link(destination: url) {
                        Label("Útvonal", systemImage: "arrow.triangle.turn.up.right.diamond.fill")
                            .fontWeight(.semibold).frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(SfPalette.terraButton)
                    .accessibilityHint(focus != nil ? "Apple Maps útvonal az SOS helyszínére" : "Apple Maps útvonal a gyerek legutóbbi helyére")
                }
                Button { showPlaces = true } label: {
                    Label("Helyek", systemImage: "mappin.and.ellipse").fontWeight(.medium).frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .tint(SfPalette.ink)
                .accessibilityHint("Mentett helyek, értesítés érkezéskor és induláskor")
            }
            .buttonBorderShape(.capsule)
            .controlSize(.large)
        }
    }

    /// Where, in words: the saved place, or that it is none of them.
    private func headline(_ loc: ChildLocation, state: ParentState, focused: Bool) -> String {
        if let place = placeName(state, at: loc, focused: focused) { return focused ? "A jelzés helye: \(place)" : "\(model.childName) itt van: \(place)" }
        if focused { return "Az SOS jelzés helye" }
        return state.places.isEmpty ? "\(model.childName) legutóbbi helye" : "\(model.childName) ismert helyen kívül van"
    }

    /// The names of the saved places the shown position is inside. On the current position this is
    /// the child's own reported geofence state; under an SOS focus it is computed locally for the
    /// SOS point, so the card never mixes the SOS point with the current geofence state.
    private func placeName(_ s: ParentState, at loc: ChildLocation, focused: Bool) -> String? {
        let inside = focused ? Geofence.update(s.places, insideBefore: [], loc).inside : s.insidePlaces
        let names = s.places.filter { inside.contains($0.id) }.map(\.name)
        return names.isEmpty ? nil : names.joined(separator: ", ")
    }

    private func motionText(_ loc: ChildLocation) -> String {
        let m = Labels.motion(loc.motion)
        if let k = loc.kmh, k > 0, loc.motion != .still { return "\(m), \(k) km/h" }
        return m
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
/// sand disc with a terracotta ring. Full page: the panel over it is a safe area inset, so the camera
/// centres on what stays visible. The same map serves the current position and the SOS focus.
private struct ChildMap: View {
    let location: ChildLocation
    let places: [Place]
    let name: String
    /// Changes when the parent asks for the child back in the middle.
    var recenter = 0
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
                Avatar(name: name, size: 46)
                    .overlay { Circle().strokeBorder(SfPalette.terra, lineWidth: 3) }
                    .shadow(color: .black.opacity(0.45), radius: 6, y: 3)
            }
            .annotationTitles(.hidden)
        }
        .mapStyle(.standard(elevation: .realistic, emphasis: .muted, pointsOfInterest: .excludingAll))
        .mapControls { }
        .environment(\.colorScheme, .dark)
        .onAppear { center(c, animated: false) }
        .onChange(of: recenter) { _, _ in center(c, animated: true) }
        .onChange(of: location) { _, l in center(CLLocationCoordinate2D(latitude: l.latitude, longitude: l.longitude), animated: true) }
        .accessibilityLabel("Térkép: \(name) helye")
    }

    private func center(_ c: CLLocationCoordinate2D, animated: Bool) {
        let region = MapCameraPosition.region(MKCoordinateRegion(center: c, latitudinalMeters: 1100, longitudinalMeters: 1100))
        if animated { withAnimation(.smooth(duration: 0.8)) { position = region } } else { position = region }
    }
}

/// The saved places: where the child is now, adding Otthon / Iskola or an own one at the child's
/// CURRENT position, deleting. Adding is not offered under an SOS focus, so a place is never saved by
/// mistake at an old SOS point.
private struct PlacesSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var adding = false
    /// The exact point captured when the add-place alert was opened (review fix): the
    /// confirmation saves THIS point, never a potentially newer heartbeat position re-read later.
    @State private var addingAt: ChildLocation?
    @State private var newName = ""

    var body: some View {
        let s = model.state
        let focused = model.sosFocus != nil
        let shown = s.location
        NavigationStack {
            List {
                if !s.places.isEmpty {
                    Section {
                        ForEach(s.places) { p in
                            let here = s.insidePlaces.contains(p.id)
                            HStack(spacing: 12) {
                                RowIcon(symbol: here ? "mappin.circle.fill" : "mappin.circle", tint: here ? SfPalette.positive : SfPalette.ink2)
                                Text(p.name).foregroundStyle(SfPalette.ink)
                                Spacer(minLength: 8)
                                Text(here ? "Itt van" : "Nincs itt").font(.subheadline)
                                    .foregroundStyle(here ? SfPalette.positive : SfPalette.ink2)
                                Button { model.removePlace(p.id) } label: {
                                    Image(systemName: "trash").font(.footnote).foregroundStyle(SfPalette.muted).frame(width: 36, height: 36)
                                }
                                .buttonStyle(.borderless)
                                .accessibilityLabel("\(p.name) törlése")
                            }
                        }
                    }
                    .sfRows()
                }
                Section {
                    if !focused, let l = shown {
                        let missing = ["Otthon", "Iskola"].filter { n in !s.places.contains { $0.name == n } }
                        ForEach(missing, id: \.self) { n in
                            Button {
                                Haptics.tap()
                                _ = model.addPlace(name: n, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM)
                            } label: {
                                RowLabel(title: "\(n) itt van", subtitle: "Mentés a gyerek mostani helyén",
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
                    } else {
                        Text(focused
                             ? "SOS nézetben új helyet nem mentünk – előbb válts vissza a mostani helyhez."
                             : "Helyet akkor menthetsz, ha már látszik a gyerek a térképen.")
                            .font(.subheadline).foregroundStyle(SfPalette.ink2)
                    }
                } footer: {
                    SfFooter("Szólunk, ha megérkezik vagy elmegy. A helyek csak ezen az iPhone-on vannak. A helyzet végponttól végpontig titkosítva érkezik, a szerver nem látja; a gyerek az appban látja, hogy megosztja.")
                }
                .sfRows()
            }
            .sfPageBackground(branch: false)
            .navigationTitle("Helyek")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Kész") { dismiss() } } }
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
                Text("A hely ott lesz, ahol \(model.childName) a megnyitáskor volt a térképen, 150 méteres körrel.")
            }
        }
        .presentationDetents([.medium, .large])
    }
}
