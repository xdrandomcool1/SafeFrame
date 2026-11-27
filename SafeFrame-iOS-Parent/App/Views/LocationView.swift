import MapKit
import SafeFrameParentKit
import SwiftUI

/// "Hol van?": the child's last shared position on Apple Maps, with the saved places. Places stay
/// on this iPhone; arriving / leaving is worked out here from the position the child already shares.
struct LocationView: View {
    @Environment(AppModel.self) private var model
    @State private var position: MapCameraPosition = .automatic
    @State private var addingPlace = false
    @State private var followChild = true

    var body: some View {
        let s = model.state
        NavigationStack {
            Map(position: $position) {
                ForEach(s.places) { p in
                    MapCircle(center: CLLocationCoordinate2D(latitude: p.latitude, longitude: p.longitude), radius: p.radiusM)
                        .foregroundStyle(Color.blue.opacity(0.15))
                        .stroke(Color.blue.opacity(0.6), lineWidth: 1)
                    Annotation(p.name, coordinate: CLLocationCoordinate2D(latitude: p.latitude, longitude: p.longitude)) {
                        Image(systemName: p.name.lowercased().contains("iskola") ? "graduationcap.fill" : "house.fill")
                            .font(.caption)
                            .padding(6)
                            .foregroundStyle(.white)
                            .background(Color.blue, in: .circle)
                    }
                }
                if let l = s.location {
                    let c = CLLocationCoordinate2D(latitude: l.latitude, longitude: l.longitude)
                    MapCircle(center: c, radius: max(l.accuracy, 5))
                        .foregroundStyle(Brand.accent.opacity(0.18))
                    Annotation(model.childName, coordinate: c) {
                        ZStack {
                            Circle().fill(Brand.accent).frame(width: 34, height: 34)
                            Text(String(model.childName.prefix(1))).font(.headline).foregroundStyle(.white)
                        }
                        .overlay { Circle().stroke(.white, lineWidth: 3) }
                        .shadow(radius: 3)
                    }
                }
            }
            .mapControls {
                MapCompass()
                MapScaleView()
            }
            .safeAreaInset(edge: .bottom) {
                LocationPanel(addingPlace: $addingPlace)
                    .padding(.horizontal)
                    .padding(.bottom, 8)
            }
            .navigationTitle("Hol van?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Gyerekre ugrás", systemImage: "scope") { followChild = true; recenter() }
                        .disabled(s.location == nil)
                }
            }
            .sheet(isPresented: $addingPlace) { AddPlaceSheet() }
            .onAppear(perform: recenter)
            .onChange(of: s.location) { _, _ in if followChild { recenter() } }
            .onMapCameraChange(frequency: .onEnd) { ctx in
                // The parent moved the map by hand: stop following until "Gyerekre ugrás".
                if let l = model.state.location {
                    let d = Geofence.distanceM(ctx.region.center.latitude, ctx.region.center.longitude, l.latitude, l.longitude)
                    followChild = d < 300
                }
            }
        }
    }

    private func recenter() {
        guard let l = model.state.location else { return }
        withAnimation(.smooth) {
            position = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: l.latitude, longitude: l.longitude),
                                                  latitudinalMeters: 900, longitudinalMeters: 900))
        }
    }
}

/// Content panel over the map: where, how fresh, how the child moves, places.
private struct LocationPanel: View {
    @Environment(AppModel.self) private var model
    @Binding var addingPlace: Bool

    var body: some View {
        let s = model.state
        VStack(alignment: .leading, spacing: 10) {
            if let l = s.location {
                let motion = Labels.motion(l.motion)
                HStack {
                    Label(motion.0, systemImage: motion.1).font(.headline)
                    if let k = l.kmh, k > 0 { Text("· \(k) km/h").foregroundStyle(.secondary) }
                    Spacer()
                    Text(Fmt.relative(l.atMillis)).font(.subheadline).foregroundStyle(.secondary)
                }
                HStack(spacing: 8) {
                    let inside = s.places.filter { s.insidePlaces.contains($0.id) }.map(\.name)
                    if !inside.isEmpty { StatusPill(text: inside.joined(separator: ", "), systemImage: "mappin.circle.fill", color: .blue) }
                    StatusPill(text: "±\(Int(l.accuracy)) m", systemImage: "scope")
                    Spacer()
                    if let url = URL(string: "https://maps.apple.com/?ll=\(l.latitude),\(l.longitude)&q=\(model.childName.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "")") {
                        Link(destination: url) { Label("Útvonal", systemImage: "arrow.triangle.turn.up.right.diamond") }
                            .buttonStyle(.bordered)
                    }
                }
            } else {
                Label("Még nincs megosztott hely", systemImage: "location.slash").font(.headline)
                Text("A gyerek telefonja akkor küld helyet, ha a SafeFrame-nek ott van helyhozzáférése.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            Divider()
            HStack {
                Text("Mentett helyek").font(.subheadline.weight(.semibold))
                Spacer()
                Button("Hely mentése", systemImage: "plus") { addingPlace = true }
                    .disabled(s.location == nil)
                    .font(.subheadline)
            }
            if s.places.isEmpty {
                Text("Mentsd el az otthont vagy az iskolát: szólok, ha \(model.childName) megérkezik vagy elindul.")
                    .font(.footnote).foregroundStyle(.secondary)
            } else {
                ScrollView(.horizontal) {
                    HStack {
                        ForEach(s.places) { p in
                            Menu {
                                Button("Törlés", systemImage: "trash", role: .destructive) { model.removePlace(p.id) }
                            } label: {
                                StatusPill(text: "\(p.name) · \(Int(p.radiusM)) m", systemImage: "mappin", color: .blue)
                            }
                        }
                    }
                }
                .scrollIndicators(.hidden)
            }
        }
        .padding(16)
        .background(.regularMaterial, in: .rect(cornerRadius: 24, style: .continuous))
    }
}

private struct AddPlaceSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var radius = Geofence.defaultRadiusM

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Név (pl. Otthon, Iskola)", text: $name)
                    HStack {
                        ForEach(["Otthon", "Iskola", "Edzés"], id: \.self) { n in
                            Button(n) { name = n }.buttonStyle(.bordered)
                        }
                    }
                } footer: {
                    Text("A hely \(model.childName) jelenlegi pozíciója lesz. Csak ezen az iPhone-on tárolódik, sehova nem küldöm el.")
                }
                Section("Sugár: \(Int(radius)) m") {
                    Slider(value: $radius, in: 50...1000, step: 25)
                }
            }
            .navigationTitle("Hely mentése")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Mégse") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Mentés") {
                        if let l = model.state.location,
                           model.addPlace(name: name, latitude: l.latitude, longitude: l.longitude, radius: radius) { dismiss() }
                    }
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}
