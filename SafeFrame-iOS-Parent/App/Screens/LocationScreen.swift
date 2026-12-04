import MapKit
import SafeFrameParentKit
import SwiftUI

/// "Hol van?": the map with the child's last position, how they move, the facts, then the saved
/// places (swipe to delete). Places stay on this iPhone; the child's phone never sees them.
struct LocationScreen: View {
    @Environment(AppModel.self) private var model
    @State private var adding = false
    @State private var newName = ""

    var body: some View {
        let s = model.state
        let now = model.now
        let name = model.childName
        List {
            if let loc = s.location {
                let stale = now - loc.atMillis > 15 * 60_000
                Section {
                    ChildMap(location: loc, places: s.places, name: name)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                        .sfReveal(0)
                }
                Section {
                    FactRow(title: "Frissítve", value: Fmt.relative(loc.atMillis, now: now), symbol: "clock",
                            tint: stale ? SfPalette.attention : SfPalette.sageLight,
                            valueColor: stale ? SfPalette.attention : SfPalette.ink2)
                    FactRow(title: "Pontosság", value: "±\(Int(loc.accuracy.rounded())) m", symbol: "scope")
                    if let url = mapsURL(loc, name) {
                        Link(destination: url) {
                            RowLabel(title: "Megnyitás a Térképben", symbol: "map", tint: SfPalette.terra, titleColor: SfPalette.terra)
                        }
                    }
                } footer: {
                    if stale { SfFooter("Régi adat: a telefon talán ki van kapcsolva, vagy nincs internet.") }
                }
                .sfRows()
            } else {
                Section {
                    ContentUnavailableView {
                        Label("Még nincs helyadat", systemImage: "location.slash")
                    } description: {
                        Text("A gyerek telefonján engedélyezd a helymeghatározást a SafeFrame-nek (Mindig), és nyisd meg egyszer az appot.")
                    }
                    .foregroundStyle(SfPalette.ink2)
                }
                .sfRows()
            }

            places(s)

            Section {
            } footer: {
                SfFooter("A helyzet végponttól végpontig titkosítva érkezik; a szerver nem látja. A gyerek az appban látja, hogy megosztja.")
            }
        }
        .sfPageBackground()
        .navigationTitle("Hol van?")
        .childSwitcher(model)
        .refreshable { await model.syncOnce() }
        .alert("Mi legyen a hely neve?", isPresented: $adding) {
            TextField("Például: Nagyi", text: $newName)
            Button("Mentés") {
                if let l = model.state.location {
                    _ = model.addPlace(name: newName, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM)
                }
                newName = ""
            }
            Button("Mégse", role: .cancel) { newName = "" }
        } message: {
            Text("A hely \(model.childName) mostani helyzete lesz, 150 méteres körrel.")
        }
    }

    @ViewBuilder private func places(_ s: ParentState) -> some View {
        let missing = ["Otthon", "Iskola"].filter { n in !s.places.contains { $0.name == n } }
        Section {
            ForEach(s.places) { p in
                let here = s.insidePlaces.contains(p.id)
                LabeledContent {
                    Text(here ? "Itt van" : "Nincs itt").foregroundStyle(here ? SfPalette.positive : SfPalette.ink2)
                } label: {
                    RowLabel(title: p.name, symbol: here ? "mappin.circle.fill" : "mappin.circle", tint: here ? SfPalette.positive : SfPalette.ink2)
                }
                .swipeActions {
                    Button("Törlés", systemImage: "trash", role: .destructive) { model.removePlace(p.id) }
                }
            }
            if let l = s.location {
                ForEach(missing, id: \.self) { n in
                    Button {
                        Haptics.tap()
                        _ = model.addPlace(name: n, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM)
                    } label: {
                        RowLabel(title: "\(n) itt van", subtitle: "Mentés a mostani helyén", symbol: n == "Otthon" ? "house" : "graduationcap",
                                 tint: SfPalette.terra)
                    }
                }
                if s.places.count < ParentReducer.maxPlaces {
                    Button { adding = true } label: {
                        RowLabel(title: "Új hely ezen a ponton", symbol: "plus", tint: SfPalette.terra, titleColor: SfPalette.terra)
                    }
                }
            } else if s.places.isEmpty {
                Text("Helyet akkor menthetsz, ha már látszik a gyerek a térképen.").font(.subheadline).foregroundStyle(SfPalette.ink2)
            }
        } header: {
            SfHeader("Helyek")
        } footer: {
            SfFooter("Szólunk, ha megérkezik vagy elmegy. A helyek csak ezen az iPhone-on vannak. Törlés: húzd balra.")
        }
        .sfRows()
    }
}

/// The map (dark, no points of interest), the accuracy circle, the saved places and the child as a
/// sand disc with a terracotta ring. A glass pill in the top corner says how they move.
private struct ChildMap: View {
    let location: ChildLocation
    let places: [Place]
    let name: String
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
        .frame(height: 330)
        .clipShape(RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
        // Top left: the bottom corners carry the map's attribution and legal link.
        .overlay(alignment: .topLeading) {
            HStack(spacing: 8) {
                Image(systemName: symbol(location.motion))
                Text(motionText).fontWeight(.semibold)
            }
            .font(.subheadline)
            .foregroundStyle(SfPalette.ink)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .glassEffect(.regular, in: Capsule())
            .padding(12)
            .accessibilityElement(children: .combine)
        }
        .onAppear { center(c, animated: false) }
        .onChange(of: location) { _, l in center(CLLocationCoordinate2D(latitude: l.latitude, longitude: l.longitude), animated: true) }
        .accessibilityLabel("Térkép: \(name) utolsó helye")
    }

    private var motionText: String {
        let m = Labels.motion(location.motion)
        if let k = location.kmh, k > 0, location.motion != .still { return "\(m) · \(k) km/h" }
        return m
    }

    private func symbol(_ m: ChildLocation.Motion) -> String {
        switch m {
        case .still: "figure.stand"
        case .walking: "figure.walk"
        case .cycling: "bicycle"
        case .vehicle: "car.fill"
        case .unknown: "location"
        }
    }

    private func center(_ c: CLLocationCoordinate2D, animated: Bool) {
        let region = MapCameraPosition.region(MKCoordinateRegion(center: c, latitudinalMeters: 1100, longitudinalMeters: 1100))
        if animated { withAnimation(.smooth(duration: 0.8)) { position = region } } else { position = region }
    }
}
