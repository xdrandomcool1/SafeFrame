// swift-tools-version: 6.0
// xtool build wrapper (SwiftPM + Linux/WSL + Darwin SDK). Not used by XcodeGen or the CI: build.sh
// copies this file, xtool.yml and the sources into a separate build directory and builds there.
// The repository (App/, Resources/, SafeFrameParentKit/, project.yml) stays the source of truth.
import PackageDescription

let package = Package(
    name: "SafeFrameParent",
    platforms: [.iOS("26.0")],
    products: [
        .library(name: "SafeFrameParent", targets: ["SafeFrameParent"])
    ],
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
    ]
)
