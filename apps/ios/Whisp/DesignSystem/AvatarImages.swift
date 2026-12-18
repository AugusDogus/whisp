import CryptoKit
import ImageIO
import SwiftUI
import UIKit

/// Profile photos, shared by every face in the app. A photo loaded once (on
/// Friends, say) is in memory for the next face that shows it (the send
/// sheet), so that face draws the photo on its first frame instead of its
/// monogram. Photos are also kept on disk across launches, until no face has
/// shown them for `retention` or the account signs out.
@MainActor final class AvatarImages {
  static let shared = AvatarImages(directory: URL.cachesDirectory.appending(path: "avatars", directoryHint: .isDirectory))

  /// A disk copy older than this is still shown, and fetched again behind it.
  static let maxAge: TimeInterval = 24 * 60 * 60
  /// A disk copy not refreshed for this long (no face showed it) is deleted.
  nonisolated static let retention: TimeInterval = 30 * 24 * 60 * 60

  private let directory: URL
  private let memory = NSCache<NSURL, UIImage>()
  private var loading: [URL: Task<UIImage?, Never>] = [:]
  /// Bumped by `removeAll`, so a load started before it stores nothing.
  private var generation = 0
  private let session: URLSession

  init(directory: URL) {
    self.directory = directory
    memory.countLimit = 300
    // Includes full-width banners, whose decoded size can dwarf a face.
    memory.totalCostLimit = 32 * 1024 * 1024
    let configuration = URLSessionConfiguration.default
    // This cache is the only one: no second copy in the URL cache.
    configuration.urlCache = nil
    configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
    session = URLSession(configuration: configuration)
    Task.detached(priority: .background) { Self.prune(directory) }
  }

  /// The photo, if it is already in memory.
  func cached(_ url: URL) -> UIImage? {
    memory.object(forKey: url as NSURL)
  }

  /// The photo from memory, disk or the network, decoded for display. `nil`
  /// when it cannot be loaded; the face keeps its monogram.
  func image(for url: URL) async -> UIImage? {
    if let image = cached(url) { return image }
    if let task = loading[url] { return await task.value }
    let file = file(for: url)
    let session = session
    let generation = generation
    let task = Task<UIImage?, Never> {
      let stored = await Task.detached(priority: .userInitiated) { Self.read(file) }.value
      if let stored {
        if stored.age > Self.maxAge { Task { await self.refresh(url, file: file, session: session) } }
        return stored.image
      }
      return await self.fetch(url, to: file, session: session, generation: generation)
    }
    loading[url] = task
    let image = await task.value
    guard generation == self.generation else { return image }
    loading[url] = nil
    if let image { insert(image, for: url) }
    return image
  }

  /// Forgets every photo, in memory and on disk, so the next account
  /// inherits none of this one's faces.
  func removeAll() {
    generation += 1
    memory.removeAllObjects()
    loading.removeAll()
    let fm = FileManager.default
    let dir = directory
    let trash = dir.deletingLastPathComponent().appending(path: ".trash-\(UUID().uuidString)", directoryHint: .isDirectory)
    if (try? fm.moveItem(at: dir, to: trash)) != nil {
      Task.detached(priority: .utility) { try? FileManager.default.removeItem(at: trash) }
    } else {
      try? fm.removeItem(at: dir)
    }
  }

  /// Deletes disk copies not refreshed for `retention`.
  nonisolated static func prune(_ directory: URL, now: Date = .now) {
    let key = URLResourceKey.contentModificationDateKey
    let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [key])) ?? []
    for file in files {
      guard let modified = (try? file.resourceValues(forKeys: [key]))?.contentModificationDate,
        now.timeIntervalSince(modified) > retention
      else { continue }
      try? FileManager.default.removeItem(at: file)
    }
  }

  /// Loads photos ahead of the faces that will show them.
  func prefetch(_ urls: some Sequence<URL>) {
    for url in Set(urls) where cached(url) == nil && loading[url] == nil {
      Task { _ = await image(for: url) }
    }
  }

  /// The bytes of an image already loaded to disk (an animated banner's
  /// frames), or nil when it is not there.
  func storedData(for url: URL) async -> Data? {
    let file = file(for: url)
    let generation = generation
    let data = await Task.detached(priority: .userInitiated) { try? Data(contentsOf: file) }.value
    guard generation == self.generation, !Task.isCancelled else { return nil }
    return data
  }

  /// Puts a photo in memory, as a load would.
  func insert(_ image: UIImage, for url: URL) {
    let cost = image.cgImage.map { $0.bytesPerRow * $0.height } ?? 0
    memory.setObject(image, forKey: url as NSURL, cost: cost)
  }

  private func refresh(_ url: URL, file: URL, session: URLSession) async {
    let generation = generation
    if let image = await fetch(url, to: file, session: session, generation: generation), generation == self.generation {
      insert(image, for: url)
    }
  }

  /// Downloads a photo and keeps it on disk unless `removeAll` ran since
  /// `generation`. Disk writes run off the main actor.
  private func fetch(_ url: URL, to file: URL, session: URLSession, generation: Int) async -> UIImage? {
    guard let (data, image) = await Self.download(url, session: session) else { return nil }
    guard generation == self.generation else { return nil }
    let temporary = file.deletingLastPathComponent().appending(path: UUID().uuidString)
    let written = await Task.detached(priority: .utility) {
      do {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: temporary)
        return true
      } catch {
        return false
      }
    }.value
    defer { try? FileManager.default.removeItem(at: temporary) }
    guard generation == self.generation else { return nil }
    // Publish on the same actor as sign-out, after the slow write has finished.
    if written { _ = rename(temporary.path, file.path) }
    return image
  }

  private func file(for url: URL) -> URL {
    let digest = SHA256.hash(data: Data(url.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined()
    return directory.appending(path: digest)
  }

  private nonisolated static func read(_ file: URL) -> (image: UIImage, age: TimeInterval)? {
    guard let data = try? Data(contentsOf: file), let image = UIImage(data: data)?.preparingForDisplay() else {
      return nil
    }
    let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
    return (image, modified.map { -$0.timeIntervalSinceNow } ?? 0)
  }

  private nonisolated static func download(_ url: URL, session: URLSession) async -> (Data, UIImage)? {
    do {
      let (data, response) = try await session.data(from: url)
      if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { return nil }
      guard let image = await UIImage(data: data)?.byPreparingForDisplay() else { return nil }
      return (data, image)
    } catch {
      // Offline or gone: the face keeps its monogram and tries again next time.
      return nil
    }
  }
}

/// A remote profile image (a blurred-photo banner, a Discord banner or
/// cosmetic) loaded through `AvatarImages`, so an image another view already
/// loaded draws on the first frame instead of `placeholder`. An animated one
/// (Discord's animated banners, as animated WebP) plays frame by frame, decoded
/// as it goes rather than held whole; still under Reduce Motion and in snapshots.
struct CachedImage<Content: View, Placeholder: View>: View {
  let url: URL
  @ViewBuilder let content: (Image) -> Content
  @ViewBuilder let placeholder: () -> Placeholder
  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @Environment(\.isStill) private var isStill
  /// The image this view shows, held so it stays when the shared cache drops
  /// it. Until the view's first load, an image already cached draws directly.
  @State private var loaded: (url: URL, image: UIImage)?
  /// The current frame of an animated image.
  @State private var frame: (url: URL, image: CGImage)?

  var body: some View {
    let image = loaded?.url == url ? loaded?.image : AvatarImages.shared.cached(url)
    Group {
      if let frame, frame.url == url {
        content(Image(decorative: frame.image, scale: 1))
      } else if let image {
        content(Image(uiImage: image))
      } else {
        placeholder()
      }
    }
    .task(id: url) {
      if let image = await AvatarImages.shared.image(for: url) { loaded = (url, image) }
      guard !reduceMotion, !isStill, url.query?.contains("animated=true") == true,
        let data = await AvatarImages.shared.storedData(for: url)
      else { return }
      let stop = AnimationStop()
      let status = CGAnimateImageDataWithBlock(data as CFData, nil) { _, image, halt in
        // ImageIO calls back on the main queue.
        MainActor.assumeIsolated {
          if stop.requested { halt.pointee = true } else { frame = (url, image) }
        }
      }
      guard status == noErr else { return }
      // Plays until the view goes away or its URL changes.
      while !Task.isCancelled { try? await Task.sleep(for: .seconds(60)) }
      stop.requested = true
    }
  }
}

/// Tells an ImageIO animation to stop at its next frame.
@MainActor private final class AnimationStop {
  var requested = false
}
