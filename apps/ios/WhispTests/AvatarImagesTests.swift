import SwiftUI
import Testing
import UIKit
import WhispCore

@testable import Whisp

@Suite @MainActor struct AvatarImagesTests {
  /// A solid red square standing in for a profile photo.
  private static func photo() -> UIImage {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    return UIGraphicsImageRenderer(size: CGSize(width: 64, height: 64), format: format).image { context in
      UIColor.red.setFill()
      context.fill(CGRect(x: 0, y: 0, width: 64, height: 64))
    }
  }

  /// The RGB of the center pixel of a rendered view.
  private static func center(of view: some View) throws -> (red: Int, green: Int, blue: Int) {
    let renderer = ImageRenderer(content: view)
    renderer.scale = 1
    let image = try #require(renderer.cgImage)
    var pixel = [UInt8](repeating: 0, count: 4)
    let context = try #require(
      CGContext(
        data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
    context.draw(image, in: CGRect(x: -image.width / 2, y: -image.height / 2, width: image.width, height: image.height))
    return (Int(pixel[0]), Int(pixel[1]), Int(pixel[2]))
  }

  /// A face whose photo another screen already loaded draws the photo on its
  /// first frame, not its monogram (the send sheet after Friends).
  @Test func aLoadedPhotoShowsOnTheFirstFrame() throws {
    let url = try #require(URL(string: "https://example.invalid/avatars/\(UUID().uuidString).png"))
    AvatarImages.shared.insert(Self.photo(), for: url)

    let pixel = try Self.center(of: Avatar(name: "Maya Chen", imageURL: url, size: 44))

    #expect(pixel.red > 230 && pixel.green < 30 && pixel.blue < 30, "got \(pixel)")
  }

  /// A face on screen keeps its photo when the shared cache drops it (memory
  /// pressure, or more faces than the cache holds) and the face redraws.
  @Test func aShownPhotoOutlivesTheCacheDroppingIt() async throws {
    let url = try #require(URL(string: "https://example.invalid/avatars/\(UUID().uuidString).png"))
    AvatarImages.shared.insert(Self.photo(), for: url)
    let host = UIHostingController(rootView: Avatar(name: "Maya Chen", imageURL: url, size: 200))
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    window.frame = scene.screen.bounds
    window.rootViewController = host
    window.makeKeyAndVisible()
    defer {
      window.isHidden = true
      window.rootViewController = nil
    }
    try await Task.sleep(for: .seconds(1))

    AvatarImages.shared.removeAll()
    host.rootView = Avatar(name: "Maya C", imageURL: url, size: 200)
    try await Task.sleep(for: .seconds(1))

    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let shot = UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { _ in
      _ = window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
    }
    let pixel = try Self.center(of: Image(uiImage: shot))
    #expect(pixel.red > 230 && pixel.green < 30 && pixel.blue < 30, "got \(pixel)")
  }

  /// A profile banner made of the person's photo draws it, blurred, on its
  /// first frame when the photo is already loaded, instead of the mesh.
  @Test func aBlurredPhotoBannerShowsOnTheFirstFrame() throws {
    let url = try #require(URL(string: "https://example.invalid/avatars/\(UUID().uuidString).png"))
    AvatarImages.shared.insert(Self.photo(), for: url)
    let person = Person(id: "u-maya", name: "Maya Chen", imageURL: url)

    let pixel = try Self.center(of: ProfileBanner(person: person, cosmetics: nil).frame(width: 240, height: 136))

    #expect(pixel.red > 200 && pixel.green < 40 && pixel.blue < 40, "got \(pixel)")
  }

  /// A Discord banner already loaded draws on the profile's first frame.
  @Test func aLoadedDiscordBannerShowsOnTheFirstFrame() throws {
    let url = try #require(URL(string: "https://example.invalid/banners/\(UUID().uuidString).png"))
    AvatarImages.shared.insert(Self.photo(), for: url)
    let cosmetics = DiscordCosmetics(
      bannerUrl: url.absoluteString, accentColor: nil, avatarDecorationUrl: nil, guildTag: nil, nameplateUrl: nil,
      badges: [], lastSyncedAt: .now)
    let person = Person(id: "u-maya", name: "Maya Chen", imageURL: nil)

    let pixel = try Self.center(of: ProfileBanner(person: person, cosmetics: cosmetics).frame(width: 240, height: 136))

    #expect(pixel.red > 230 && pixel.green < 30 && pixel.blue < 30, "got \(pixel)")
  }

  /// A photo loaded once is kept on disk for the next launch.
  @Test func photosOutliveTheMemoryCache() async throws {
    let root = URL.temporaryDirectory.appending(path: "avatar-images-\(UUID().uuidString)", directoryHint: .isDirectory)
    defer { try? FileManager.default.removeItem(at: root) }
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    let source = root.appending(path: "maya.png")
    try #require(Self.photo().pngData()).write(to: source)

    let first = AvatarImages(directory: root.appending(path: "cache"))
    #expect(await first.image(for: source) != nil)
    #expect(first.cached(source) != nil)
    try FileManager.default.removeItem(at: source)

    let relaunched = AvatarImages(directory: root.appending(path: "cache"))
    #expect(relaunched.cached(source) == nil)
    let image = try #require(await relaunched.image(for: source))
    #expect(image.size == CGSize(width: 64, height: 64))
    let bytes = try #require(await relaunched.storedData(for: source))
    #expect(UIImage(data: bytes)?.size == image.size)
    relaunched.removeAll()
    #expect(await relaunched.storedData(for: source) == nil)
  }

  /// A photo that cannot be loaded leaves the monogram and caches nothing.
  @Test func aMissingPhotoIsNotCached() async throws {
    let root = URL.temporaryDirectory.appending(path: "avatar-images-\(UUID().uuidString)", directoryHint: .isDirectory)
    defer { try? FileManager.default.removeItem(at: root) }
    let missing = root.appending(path: "nobody.png")
    let images = AvatarImages(directory: root.appending(path: "cache"))

    #expect(await images.image(for: missing) == nil)
    #expect(images.cached(missing) == nil)
  }

  /// Signing out forgets every face: nothing stays in memory or on disk.
  @Test func removingAllForgetsMemoryAndDisk() async throws {
    let root = URL.temporaryDirectory.appending(path: "avatar-images-\(UUID().uuidString)", directoryHint: .isDirectory)
    defer { try? FileManager.default.removeItem(at: root) }
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    let maya = root.appending(path: "maya.png")
    try #require(Self.photo().pngData()).write(to: maya)
    let cache = root.appending(path: "cache")
    let images = AvatarImages(directory: cache)
    #expect(await images.image(for: maya) != nil)

    images.removeAll()

    #expect(images.cached(maya) == nil)
    let stored = (try? FileManager.default.contentsOfDirectory(atPath: cache.path())) ?? []
    #expect(stored.isEmpty, "still on disk: \(stored)")
  }

  /// Photos nobody has shown for a long time are deleted from disk.
  @Test func longUnusedPhotosArePruned() throws {
    let root = URL.temporaryDirectory.appending(path: "avatar-images-\(UUID().uuidString)", directoryHint: .isDirectory)
    defer { try? FileManager.default.removeItem(at: root) }
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    let old = root.appending(path: "old")
    let recent = root.appending(path: "recent")
    try Data([1]).write(to: old)
    try Data([1]).write(to: recent)
    try FileManager.default.setAttributes(
      [.modificationDate: Date.now.addingTimeInterval(-AvatarImages.retention - 60)], ofItemAtPath: old.path())

    AvatarImages.prune(root)

    #expect(!FileManager.default.fileExists(atPath: old.path()))
    #expect(FileManager.default.fileExists(atPath: recent.path()))
  }
}
