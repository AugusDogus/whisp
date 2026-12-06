import SwiftUI
import Testing
import UIKit

@testable import Whisp

/// Renders key screens in a real window of the test host and writes PNGs to
/// `apps/ios/Snapshots/` (gitignored) for visual review. Rendering through a
/// window, not `ImageRenderer`, keeps UIKit-backed views (lists, tab bars,
/// sheets, Liquid Glass) intact.
@Suite(.serialized) @MainActor struct SnapshotTests {
  static let size = CGSize(width: 402, height: 874)  // iPhone 17 Pro points

  @Test func signIn() async throws {
    try await render("sign-in") { SignInView().previewEnvironment(.signedOut) }
  }

  @Test func launchLocked() async throws {
    try await render("launch-locked") { LaunchView().previewEnvironment(.locked) }
  }

  @Test func camera() async throws {
    try await render("camera") { MainTabView().previewEnvironment(.signedIn) }
  }

  @Test func cameraReview() async throws {
    try await render("camera-review") { MainTabView().previewEnvironment(.reviewing) }
  }

  @Test func friends() async throws {
    try await render("friends") {
      FriendsScreen().previewEnvironment(.signedIn)
    }
  }

  @Test func friendsDark() async throws {
    try await render("friends-dark", style: .dark) {
      FriendsScreen().previewEnvironment(.signedIn)
    }
  }

  @Test func friendsNotAvailable() async throws {
    try await render("friends-not-available") { FriendsScreen().previewEnvironment(.notImplemented) }
  }

  @Test func friendsLargeText() async throws {
    try await render("friends-ax-large-text") {
      FriendsScreen()
        .previewEnvironment(.signedIn)
        .dynamicTypeSize(.accessibility2)
    }
  }

  @Test func sendSheet() async throws {
    let capture = PreviewData.capture
    try await render("send-sheet", settle: .seconds(1.5)) {
      Image(uiImage: capture.image)
        .resizable()
        .scaledToFill()
        .ignoresSafeArea()
        .sheet(isPresented: .constant(true)) {
          SendSheet(capture: capture, initialSelection: ["u-maya", "u-theo"]) { _ in }
        }
        .previewEnvironment(.signedIn)
    }
  }

  @Test func profile() async throws {
    try await render("profile", settle: .seconds(1.5)) {
      Color(.systemBackground)
        .sheet(isPresented: .constant(true)) { ProfileSheet().presentationDetents([.large]) }
        .previewEnvironment(.signedIn)
    }
  }

  @Test func viewer() async throws {
    try await render("viewer", settle: .seconds(1.5)) {
      ViewerScreen(model: PreviewEnvironment.signedIn.viewerModel())
    }
  }

  @Test func viewerFailed() async throws {
    try await render("viewer-not-available") {
      ViewerScreen(model: PreviewEnvironment.notImplemented.viewerModel())
    }
  }

  private func render(
    _ name: String, style: UIUserInterfaceStyle = .light, settle: Duration = .seconds(1),
    @ViewBuilder _ content: () -> some View
  ) async throws {
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    window.frame = CGRect(origin: .zero, size: Self.size)
    window.overrideUserInterfaceStyle = style
    window.rootViewController = UIHostingController(rootView: content())
    window.makeKeyAndVisible()
    defer {
      window.isHidden = true
      window.rootViewController = nil
    }
    try await Task.sleep(for: settle)

    let format = UIGraphicsImageRendererFormat()
    format.scale = 2
    let image = UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { _ in
      _ = window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
    }
    let data = try #require(image.pngData())
    #expect(data.count > 20_000, "\(name) rendered almost nothing")

    let directory = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
      .appending(path: "Snapshots", directoryHint: .isDirectory)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    try data.write(to: directory.appending(path: "\(name).png"))
  }
}
