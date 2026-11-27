import MapKit
import SafeFrameParentKit
import SwiftUI

/// "Hol van?" (Android LocationScreen): the map, name + motion + speed, the facts, "Megnyitás
/// térképen", then the saved places.
struct LocationScreen: View {
    @Environment(AppModel.self) private var model
    @State private var adding = false
    @State private var newName = ""
    @State private var removing: Place?

    var body: some View {
        let s = model.state
        let now = model.now
        let name = model.childName
        Page(title: "Hol van?") {
            if let loc = s.location {
                let stale = now - loc.atMillis > 15 * 60_000
                ChildMap(location: loc, places: s.places, name: name)
                Spacer().frame(height: Sf.groupGap + 8)
                SurfaceCard {
                    HStack(spacing: 14) {
                        IconTile(glyph: .sf(.pin), size: 40, iconSize: 20)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(name).font(SfFont.titleMedium).foregroundStyle(SfPalette.ink)
                            Text(Labels.motion(loc.motion)).font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
                        }
                    }
                    Spacer().frame(height: 16)
                    HStack(alignment: .lastTextBaseline, spacing: 6) {
                        Text(loc.kmh.map { "\($0)" } ?? "–").font(SfFont.serif(48)).foregroundStyle(SfPalette.ink)
                        Text("km/h").font(SfFont.titleMedium).foregroundStyle(SfPalette.ink2)
                    }
                }
                Spacer().frame(height: Sf.groupGap + 8)
                InsetGroup {
                    GroupRow("Frissítve", subtitle: stale ? "Régi adat: a telefon talán ki van kapcsolva vagy nincs neten" : nil,
                             glyph: .sf(.clock), iconTint: stale ? SfPalette.attention : nil, value: Fmt.relative(loc.atMillis, now: now))
                    RowDivider()
                    GroupRow("Pontosság", glyph: .sf(.pin), value: "±\(Int(loc.accuracy.rounded())) m")
                    RowDivider()
                    GroupRow("Koordináták", glyph: .sf(.send), value: String(format: "%.5f, %.5f", loc.latitude, loc.longitude))
                }
                PrimaryButton(title: "Megnyitás térképen") {
                    if let url = mapsURL(loc, name) { UIApplication.shared.open(url) }
                }
            } else {
                SurfaceCard {
                    IconTile(glyph: .sf(.pin), size: 40, iconSize: 20)
                    Spacer().frame(height: 14)
                    Text("Még nincs helyadat").font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink)
                    Spacer().frame(height: 8)
                    Text("A gyerek telefonján engedélyezd a helymeghatározást a SafeFrame-nek („Mindig”), és nyisd meg egyszer az appot. Utána itt látod, hol van és milyen gyorsan halad.")
                        .font(SfFont.bodyLarge).foregroundStyle(SfPalette.ink2)
                }
            }
            Spacer().frame(height: Sf.groupGap)
            places(s)
            Spacer().frame(height: 16)
            Text("A helyzet végponttól végpontig titkosítva érkezik a gyerek telefonjáról; a szerver nem látja. A gyerek az appban látja, hogy megosztja.")
                .font(SfFont.bodySmall).foregroundStyle(SfPalette.ink2).padding(.horizontal, 4)
        }
        .alert("Mi legyen a hely neve?", isPresented: $adding) {
            TextField("Például Nagyi", text: $newName)
            Button("Mentés") {
                if let l = model.state.location { _ = model.addPlace(name: newName, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM) }
                newName = ""
            }
            Button("Mégse", role: .cancel) { newName = "" }
        }
        .alert(removing?.name ?? "", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } })) {
            Button("Törlés", role: .destructive) { if let p = removing { model.removePlace(p.id) }; removing = nil }
            Button("Mégse", role: .cancel) { removing = nil }
        } message: {
            Text("Erre a helyre nem kapsz több értesítést.")
        }
    }

    @ViewBuilder private func places(_ s: ParentState) -> some View {
        let missing = ["Otthon", "Iskola"].filter { n in !s.places.contains { $0.name == n } }
        InsetGroup(header: "Helyek", footer: "Szólunk, ha megérkezik vagy elmegy. A helyek csak a te telefonodon vannak, a gyerek telefonja nem látja őket.") {
            ForEach(Array(s.places.enumerated()), id: \.element.id) { pair in
                if pair.offset > 0 { RowDivider() }
                let here = s.insidePlaces.contains(pair.element.id)
                GroupRow(pair.element.name, glyph: .sf(.pin), iconTint: here ? SfPalette.positive : nil,
                         value: here ? "Itt van" : "Nincs itt", action: { removing = pair.element })
            }
            if let l = s.location {
                ForEach(Array(missing.enumerated()), id: \.element) { pair in
                    if !s.places.isEmpty || pair.offset > 0 { RowDivider() }
                    GroupRow("Mentés ide: \(pair.element)", glyph: .sf(.plus), showChevron: true, action: {
                        _ = model.addPlace(name: pair.element, latitude: l.latitude, longitude: l.longitude, radius: Geofence.defaultRadiusM)
                    })
                }
                if s.places.count < ParentReducer.maxPlaces {
                    if !s.places.isEmpty || !missing.isEmpty { RowDivider() }
                    GroupRow("Új hely ezen a ponton", glyph: .sf(.plus), showChevron: true, action: { adding = true })
                }
            } else if s.places.isEmpty {
                GroupRow("Helyet akkor tudsz menteni, ha már látszik a gyerek a térképen.")
            }
        }
    }
}

/// The in-app map (Android ChildMap: 300 pt, radius 28), the accuracy circle and the gradient pin.
private struct ChildMap: View {
    let location: ChildLocation
    let places: [Place]
    let name: String
    @State private var position: MapCameraPosition = .automatic

    var body: some View {
        let c = CLLocationCoordinate2D(latitude: location.latitude, longitude: location.longitude)
        Map(position: $position) {
            ForEach(places) { p in
                MapCircle(center: CLLocationCoordinate2D(latitude: p.latitude, longitude: p.longitude), radius: p.radiusM)
                    .foregroundStyle(SfPalette.positive.opacity(0.12))
                    .stroke(SfPalette.positive.opacity(0.5), lineWidth: 1)
            }
            MapCircle(center: c, radius: max(location.accuracy, 10))
                .foregroundStyle(Color(argb: 0x388FB0FF))
                .stroke(Color(argb: 0x8C8FB0FF), lineWidth: 2)
            Annotation(name, coordinate: c, anchor: .bottom) { MapPin() }
                .annotationTitles(.hidden)
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
        .environment(\.colorScheme, .dark)
        .frame(height: 300)
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .onAppear { center(c) }
        .onChange(of: location) { _, l in center(CLLocationCoordinate2D(latitude: l.latitude, longitude: l.longitude)) }
    }

    private func center(_ c: CLLocationCoordinate2D) {
        withAnimation(.smooth) {
            // Zoom 16 on osmdroid is roughly a 1.2 km wide view.
            position = .region(MKCoordinateRegion(center: c, latitudinalMeters: 1100, longitudinalMeters: 1100))
        }
    }
}

/// res/drawable/sf_map_pin.xml: a blue → violet pin with a white dot and a white rim.
private struct MapPin: View {
    var body: some View {
        ZStack {
            PinShape()
                .fill(LinearGradient(colors: [Color(hex: 0x4A7DFF), Color(hex: 0x9B5CFF)], startPoint: .topLeading, endPoint: .bottomTrailing))
            PinShape().stroke(.white, lineWidth: 2.5)
            Circle().fill(.white).frame(width: 12, height: 12).offset(y: -6)
        }
        .frame(width: 40, height: 48)
    }
}

private struct PinShape: Shape {
    func path(in r: CGRect) -> Path {
        let sx = r.width / 40, sy = r.height / 48
        var p = Path()
        p.move(to: CGPoint(x: 20 * sx, y: 46 * sy))
        p.addCurve(to: CGPoint(x: 36 * sx, y: 18 * sy), control1: CGPoint(x: 20 * sx, y: 46 * sy), control2: CGPoint(x: 36 * sx, y: 30 * sy))
        p.addArc(center: CGPoint(x: 20 * sx, y: 18 * sy), radius: 16 * sx, startAngle: .degrees(0), endAngle: .degrees(180), clockwise: true)
        p.addCurve(to: CGPoint(x: 20 * sx, y: 46 * sy), control1: CGPoint(x: 4 * sx, y: 30 * sy), control2: CGPoint(x: 20 * sx, y: 46 * sy))
        p.closeSubpath()
        return p
    }
}
