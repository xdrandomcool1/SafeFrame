import MapKit
import SafeFrameKit
import SwiftUI

/// "Hol van?": the child's last shared position and speed on the parent phone.
struct LocationView: View {
    @EnvironmentObject private var model: AppModel
    @State private var camera: MapCameraPosition = .automatic

    var body: some View {
        Page(aurora: .parent) {
            LargeTitle(title: L("Hol van?"))
            if let loc = model.state.location {
                map(loc)
                details(loc)
                CapsuleButton(title: L("Megnyitás a Térképben"), height: 50) { openInMaps(loc) }
            } else {
                empty
            }
            Text(L("A helyzet végponttól végpontig titkosítva érkezik a gyerek telefonjáról; a szerver nem látja. A gyerek az appban látja, hogy megosztja."))
                .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 4)
        }
        .onAppear { if let loc = model.state.location { camera = Self.region(loc) } }
        .onChange(of: model.state.location) { _, loc in if let loc { withAnimation { camera = Self.region(loc) } } }
    }

    private func map(_ loc: ChildLocation) -> some View {
        let point = CLLocationCoordinate2D(latitude: loc.latitude, longitude: loc.longitude)
        return Map(position: $camera) {
            MapCircle(center: point, radius: max(loc.accuracy, 10))
                .foregroundStyle(SF.periwinkle.opacity(0.22))
            Annotation(model.childName, coordinate: point) {
                SFIcon(name: "pin", size: 22).foregroundStyle(.white)
                    .frame(width: 40, height: 40)
                    .background(SF.primary, in: Circle())
                    .overlay { Circle().strokeBorder(.white, lineWidth: 2) }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
        .frame(height: 320)
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(SF.hairline, lineWidth: 1) }
    }

    private func details(_ loc: ChildLocation) -> some View {
        let age = Date().millis - loc.atMillis
        let stale = age > 15 * 60_000
        return ListGroup {
            ListRow(title: L("Sebesség"), icon: "send", iconColor: SF.mint,
                    value: loc.kmh.map { LF("%d km/h", $0) } ?? L("nem ismert"))
            RowSeparator()
            ListRow(title: L("Mozgás"), icon: "play", iconColor: SF.periwinkle, value: Self.motion(loc.motion))
            RowSeparator()
            ListRow(title: L("Frissítve"), subtitle: stale ? L("Régi adat: a telefon talán ki van kapcsolva vagy nincs neten.") : nil,
                    icon: "clock", iconColor: stale ? SF.sunset : SF.lilac, value: Self.relative(loc.atMillis))
            RowSeparator()
            ListRow(title: L("Pontosság"), icon: "pin", iconColor: SF.lilac, value: LF("±%d m", Int(loc.accuracy.rounded())))
        }
    }

    private var empty: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("Még nincs helyadat")).font(SFFont.rowTitle).foregroundStyle(.white)
            Text(L("A gyerek telefonján engedélyezd a helymeghatározást a SafeFrame-nek („Mindig”), és nyisd meg egyszer az appot. Utána itt látod, hol van és milyen gyorsan halad."))
                .font(SFFont.footnote).foregroundStyle(SF.text62)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: 0.11)
    }

    private func openInMaps(_ loc: ChildLocation) {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D(latitude: loc.latitude, longitude: loc.longitude)))
        item.name = model.childName
        item.openInMaps()
    }

    static func region(_ loc: ChildLocation) -> MapCameraPosition {
        .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: loc.latitude, longitude: loc.longitude),
                                   latitudinalMeters: 900, longitudinalMeters: 900))
    }

    static func motion(_ m: ChildLocation.Motion) -> String {
        switch m {
        case .still: L("Áll")
        case .walking: L("Gyalog")
        case .cycling: L("Biciklin vagy rolleren")
        case .vehicle: L("Járműben")
        case .unknown: L("nem ismert")
        }
    }

    static func relative(_ millis: Int64) -> String {
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .full
        return f.localizedString(for: Date(millis: millis), relativeTo: Date())
    }
}
