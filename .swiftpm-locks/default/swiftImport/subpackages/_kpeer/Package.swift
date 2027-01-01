// swift-tools-version: 5.9
import PackageDescription
let package = Package(
  name: "_kpeer",
  platforms: [
    .iOS("17.0")
  ],
  products: [
    .library(
      name: "_kpeer",
      type: .none,
      targets: ["_kpeer"]
    )
  ],
  dependencies: [
    .package(
      url: "https://github.com/webrtc-sdk/Specs.git",
      exact: "150.7871.10"
    )
  ],
  targets: [
    .target(
      name: "_kpeer",
      dependencies: [
        .product(
          name: "WebRTC",
          package: "Specs"
        )
      ]
    )
  ]
)
