// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "NovoChat",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .library(
            name: "NovoChatCore",
            targets: ["NovoChatCore"]
        ),
        .executable(
            name: "NovoChat",
            targets: ["NovoChat"]
        )
    ],
    targets: [
        .target(
            name: "NovoChatCore",
            path: "Sources/NovoChatCore",
            linkerSettings: [
                .linkedLibrary("sqlite3")
            ]
        ),
        .executableTarget(
            name: "NovoChat",
            dependencies: ["NovoChatCore"],
            path: "Sources/NovoChat"
        ),
        .testTarget(
            name: "NovoChatTests",
            dependencies: ["NovoChatCore"],
            path: "Tests/NovoChatTests"
        )
    ]
)
