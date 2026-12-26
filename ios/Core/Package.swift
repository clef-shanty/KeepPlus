// swift-tools-version: 6.0
import PackageDescription

// Everything in KeepPlus that is not a screen. It also builds on Linux, where the tests can run without Xcode.
let package = Package(
    name: "KeepPlusCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "KeepPlusCore", targets: ["KeepPlusCore"])],
    targets: [
        // Apple's SDKs come with both libraries. On Linux: apt install libsqlite3-dev zlib1g-dev
        .systemLibrary(name: "CSQLite"),
        .systemLibrary(name: "CZlib"),
        .target(
            name: "KeepPlusCore",
            dependencies: [
                .target(name: "CSQLite", condition: .when(platforms: [.linux])),
                .target(name: "CZlib", condition: .when(platforms: [.linux])),
            ],
            linkerSettings: [.linkedLibrary("sqlite3"), .linkedLibrary("z")]
        ),
        .testTarget(name: "KeepPlusCoreTests", dependencies: ["KeepPlusCore"], resources: [.copy("Fixtures/vault.zip")]),
    ],
    swiftLanguageModes: [.v5]
)
