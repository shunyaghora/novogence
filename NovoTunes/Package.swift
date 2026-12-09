// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "NovoTunes",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(
            name: "NovoTunesCore",
            targets: ["NovoTunesCore"]
        ),
        .executable(
            name: "NovoTunes",
            targets: ["NovoTunes"]
        )
    ],
    targets: [
        .target(
            name: "NovoTunesCore",
            path: "Sources/NovoTunesCore",
            linkerSettings: [
                .linkedFramework("NetFS"),
                .linkedFramework("Security"),
                .linkedFramework("AVFoundation"),
                .linkedFramework("MediaPlayer")
            ]
        ),
        .executableTarget(
            name: "NovoTunes",
            dependencies: ["NovoTunesCore"],
            path: "Sources/NovoTunes"
        ),
        .testTarget(
            name: "NovoTunesTests",
            dependencies: ["NovoTunesCore"],
            path: "Tests/NovoTunesTests"
        )
    ]
)
