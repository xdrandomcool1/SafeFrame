// swift-tools-version: 6.0
import PackageDescription

// SafeFrameKit: everything the app, the extensions and the watch share.
// - SafeFrameKit: models, LimitPolicy, text-risk classifier, wire crypto. No networking, so the
//   keyboard extension can link it (enforced by KeyboardIsolationTests).
// - SafeFrameSync: the relay client, outbox and pairing flow. App + Notification Service only.
// On Apple platforms crypto comes from CryptoKit; on Linux (CI, Docker) from swift-crypto, which
// has the same API, so the shared test vectors also run without a Mac.
let package = Package(
    name: "SafeFrameKit",
    platforms: [.iOS(.v17), .watchOS(.v10), .macOS(.v14)],
    products: [
        .library(name: "SafeFrameKit", targets: ["SafeFrameKit"]),
        .library(name: "SafeFrameSync", targets: ["SafeFrameSync"])
    ],
    dependencies: [
        .package(url: "https://github.com/apple/swift-crypto.git", "3.0.0"..<"4.0.0")
    ],
    targets: [
        .target(
            name: "SafeFrameKit",
            dependencies: [.product(name: "Crypto", package: "swift-crypto", condition: .when(platforms: [.linux]))]
        ),
        .target(name: "SafeFrameSync", dependencies: ["SafeFrameKit"]),
        .testTarget(name: "SafeFrameKitTests", dependencies: ["SafeFrameKit"]),
        .testTarget(name: "SafeFrameSyncTests", dependencies: ["SafeFrameSync"])
    ]
)
