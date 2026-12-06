// swift-tools-version: 6.0
// Local package for apps/ios. Run packages/whisp-core/scripts/build-apple.sh
// first: it produces WhispCoreFFI.xcframework and Sources/WhispCore/WhispCore.swift.
import PackageDescription

let package = Package(
  name: "WhispCore",
  platforms: [.iOS("26.0")],
  products: [
    .library(name: "WhispCore", targets: ["WhispCore"])
  ],
  targets: [
    .binaryTarget(name: "WhispCoreFFI", path: "WhispCoreFFI.xcframework"),
    .target(
      name: "WhispCore",
      dependencies: ["WhispCoreFFI"],
      path: "Sources/WhispCore"
    ),
  ]
)
