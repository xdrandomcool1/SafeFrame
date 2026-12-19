// swift-tools-version: 6.0
// xtool build wrapper (SwiftPM + Linux/WSL + Darwin SDK). Not used by XcodeGen or the CI: build.sh
// copies this file, xtool.yml and the sources into a separate build directory and builds there.
// The repository (App/, Resources/, SafeFrameParentKit/, project.yml) stays the source of truth.
import PackageDescription

// `SF_NO_WIDGETS=1 build.sh` builds the app without the widget extension (an xtool without
// `extensions` support); build.sh also drops `extensions` from xtool.yml then.
let widgets = Context.environment["SF_NO_WIDGETS"] != "1"

let package = Package(
    name: "SafeFrameParent",
    platforms: [.iOS("26.0")],
    products: [
        .library(name: "SafeFrameParent", targets: ["SafeFrameParent"])
    ] + (widgets ? [
        // The WidgetKit extension (xtool.yml `extensions`): widgets, Live Activities, Control Center.
        .library(name: "SafeFrameParentWidgets", targets: ["SafeFrameParentWidgets"])
    ] : []),
    dependencies: [
        .package(path: "SafeFrameParentKit")
    ],
    targets: [
        .target(
            name: "SafeFrameParent",
            dependencies: [.product(name: "SafeFrameParentKit", package: "SafeFrameParentKit")],
            path: "Sources/SafeFrameParent",
            // project.yml: SWIFT_VERSION 5.0 for the app target (the kit builds in Swift 6 mode).
            swiftSettings: [.swiftLanguageMode(.v5)]
        )
    ] + (widgets ? [
        // build.sh copies Widgets/Extension + Widgets/Shared here (Widgets/Shared also into the app
        // target: SwiftPM targets cannot share a source folder).
        .target(
            name: "SafeFrameParentWidgets",
            dependencies: [.product(name: "SafeFrameParentKit", package: "SafeFrameParentKit")],
            path: "Sources/SafeFrameParentWidgets",
            swiftSettings: [.swiftLanguageMode(.v5)]
        )
    ] : [])
)
