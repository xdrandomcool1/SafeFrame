// swift-tools-version: 6.0
import PackageDescription

// SafeFrameParentKit: everything the iOS parent app needs that is not UI — wire crypto, the relay
// client, pairing, the outbox/inbox, the parent's family state and how every message changes it,
// and the demo child. No UIKit/SwiftUI, so `swift test` runs on Linux too (CI, this repo's
// containers) against the same docs/test-vectors the Kotlin and TypeScript suites use.
// On Apple platforms crypto comes from CryptoKit; on Linux from swift-crypto (same API).
let package = Package(
    name: "SafeFrameParentKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "SafeFrameParentKit", targets: ["SafeFrameParentKit"])
    ],
    dependencies: [
        .package(url: "https://github.com/apple/swift-crypto.git", "3.0.0"..<"4.0.0")
    ],
    targets: [
        .target(
            name: "SafeFrameParentKit",
            path: "code",
            dependencies: [.product(name: "Crypto", package: "swift-crypto", condition: .when(platforms: [.linux]))]
        ),
        .testTarget(name: "SafeFrameParentKitTests", dependencies: ["SafeFrameParentKit"], path: "tests")
    ]
)
