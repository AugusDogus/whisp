import CryptoKit
import SwiftUI
import UIKit

/// Profile photos, shared by every face in the app. A photo loaded once (on
/// Friends, say) is in memory for the next face that shows it (the send
/// sheet), so that face draws the photo on its first frame instead of its
/// monogram. Photos are also kept on disk across launches.
@MainActor final class AvatarImages {
  static let shared = AvatarImages(directory: URL.cachesDirectory.appending(path: "avatars", directoryHint: .isDirectory))

  /// A disk copy older than this is still shown, and fetched again behind it.
  static let maxAge: TimeInterval = 24 * 60 * 60

  private let directory: URL
  private let memory = NSCache<NSURL, UIImage>()
  private var loading: [URL: Task<UIImage?, Never>] = [:]
  private let session: URLSession

  init(directory: URL) {
    self.directory = directory
    memory.countLimit = 300
    let configuration = URLSessionConfiguration.default
    // This cache is the only one: no second copy in the URL cache.
    configuration.urlCache = nil
    configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
    session = URLSession(configuration: configuration)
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
    let task = Task<UIImage?, Never> {
      let stored = await Task.detached(priority: .userInitiated) { Self.read(file) }.value
      if let stored {
        if stored.age > Self.maxAge { Task { await self.refresh(url, file: file, session: session) } }
        return stored.image
      }
      return await Self.fetch(url, to: file, session: session)
    }
    loading[url] = task
    let image = await task.value
    loading[url] = nil
    if let image { memory.setObject(image, forKey: url as NSURL) }
    return image
  }

  /// Loads photos ahead of the faces that will show them.
  func prefetch(_ urls: some Sequence<URL>) {
    for url in Set(urls) where cached(url) == nil && loading[url] == nil {
      Task { _ = await image(for: url) }
    }
  }

  /// Puts a photo in memory, as a load would.
  func insert(_ image: UIImage, for url: URL) {
    memory.setObject(image, forKey: url as NSURL)
  }

  private func refresh(_ url: URL, file: URL, session: URLSession) async {
    if let image = await Self.fetch(url, to: file, session: session) {
      memory.setObject(image, forKey: url as NSURL)
    }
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

  private nonisolated static func fetch(_ url: URL, to file: URL, session: URLSession) async -> UIImage? {
    do {
      let (data, response) = try await session.data(from: url)
      if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { return nil }
      guard let image = await UIImage(data: data)?.byPreparingForDisplay() else { return nil }
      try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
      try? data.write(to: file, options: .atomic)
      return image
    } catch {
      // Offline or gone: the face keeps its monogram and tries again next time.
      return nil
    }
  }
}

/// A remote profile image (a blurred-photo banner, a Discord banner or
/// cosmetic) loaded through `AvatarImages`, so an image another view already
/// loaded draws on the first frame instead of `placeholder`.
struct CachedImage<Content: View, Placeholder: View>: View {
  let url: URL
  @ViewBuilder let content: (Image) -> Content
  @ViewBuilder let placeholder: () -> Placeholder
  /// The image this view loaded itself (others' loads are read from the cache).
  @State private var loaded: (url: URL, image: UIImage)?

  var body: some View {
    let image = loaded?.url == url ? loaded?.image : AvatarImages.shared.cached(url)
    Group {
      if let image {
        content(Image(uiImage: image))
      } else {
        placeholder()
      }
    }
    .task(id: url) {
      guard AvatarImages.shared.cached(url) == nil else { return }
      if let image = await AvatarImages.shared.image(for: url) { loaded = (url, image) }
    }
  }
}
