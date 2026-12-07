import Foundation
import Observation
import os
import UIKit
import WhispCore

/// View-once playback of a queue of deliveries, story style. For each one:
/// open (download + decrypt) -> display -> acknowledge once -> release when
/// moving on or closing. Nothing is marked read before it was on screen.
///
/// While one whisp shows, the next is opened ahead, so a tap shows it at once
/// while the old one burns (design.md 3.7). Opening ahead acknowledges
/// nothing, keeps at most one plaintext ahead, and releases it on close.
@Observable @MainActor
final class ViewerModel {
  enum Media: Equatable {
    case photo(UIImage)
    /// `duration` comes from the MP4 header, before the player is ready.
    case video(URL, duration: Duration?)
  }

  enum Phase: Equatable {
    case opening
    case showing(Media)
    case failed(Problem)
    case closed
  }

  /// A finished open, ready to show. `opened` is nil when nothing was
  /// decrypted (so there is no plaintext to release).
  private enum Loaded {
    case ready(OpenedWhisp, Media)
    case failed(OpenedWhisp?, Problem)

    var opened: OpenedWhisp? {
      switch self {
      case .ready(let opened, _): opened
      case .failed(let opened, _): opened
      }
    }
  }

  let request: ViewerRequest
  private(set) var index = 0
  private(set) var phase: Phase = .opening
  /// Playback progress of the current whisp, 0...1.
  private(set) var progress: Double = 0

  @ObservationIgnored private let core: any WhispCoreProtocol
  @ObservationIgnored private var opened: OpenedWhisp?
  /// Opens in flight, by queue position.
  @ObservationIgnored private var loads: [Int: Task<Void, Never>] = [:]
  /// The next whisp, opened ahead and waiting for its turn.
  @ObservationIgnored private var ahead: (index: Int, loaded: Loaded)?
  @ObservationIgnored private var acknowledged: Set<String> = []
  @ObservationIgnored private var released: Set<String> = []
  @ObservationIgnored private var isClosed = false
  /// Whether a video took the audio session, so it is handed back.
  @ObservationIgnored private var playsAudio = false

  init(request: ViewerRequest, core: any WhispCoreProtocol) {
    self.request = request
    self.core = core
  }

  var current: ViewerEntry { request.entries[index] }
  var isLast: Bool { index == request.entries.count - 1 }

  /// Opens the current whisp. Safe to call repeatedly.
  func open() async {
    guard case .opening = phase, opened == nil, !isClosed else { return }
    await load(index).value
  }

  /// Starts (or joins) the open of the whisp at `position`. When it finishes
  /// it is shown if it is current and still opening, kept if it is ahead, and
  /// released at once if the viewer closed or moved past it.
  private func load(_ position: Int) -> Task<Void, Never> {
    if let task = loads[position] { return task }
    let entry = request.entries[position]
    let task = Task {
      let loaded = await decrypt(entry)
      loads[position] = nil
      if isClosed || position < index {
        if let opened = loaded.opened { await release(opened) }
      } else if position == index {
        guard case .opening = phase, opened == nil else {
          if let opened = loaded.opened, opened.deliveryId != self.opened?.deliveryId { await release(opened) }
          return
        }
        show(loaded)
      } else {
        ahead = (position, loaded)
      }
    }
    loads[position] = task
    return task
  }

  private func decrypt(_ entry: ViewerEntry) async -> Loaded {
    do {
      let opened = try await core.openWhisp(deliveryId: entry.item.deliveryId)
      let url = URL(fileURLWithPath: opened.plaintextPath)
      switch opened.mediaKind {
      case .photo:
        guard let image = await CaptureStore.decodeForDisplay(url) else {
          return .failed(
            opened,
            Problem(
              kind: .failure, title: "Couldn't show this whisp",
              message: "The photo couldn't be read. It stays unread so you can try again."))
        }
        return .ready(opened, .photo(image))
      case .video:
        return .ready(opened, .video(url, duration: opened.durationMs.map { .milliseconds(Int64($0)) }))
      }
    } catch {
      return .failed(nil, FailureCopy.open(error))
    }
  }

  /// Puts a finished open on screen, then opens the next one ahead.
  private func show(_ loaded: Loaded) {
    opened = loaded.opened
    switch loaded {
    case .ready(_, .photo(let image)):
      endPlayback()
      phase = .showing(.photo(image))
    case .ready(_, let media):
      if !playsAudio {
        AppAudioSession.beginPlayback()
        playsAudio = true
      }
      phase = .showing(media)
    case .failed(_, let problem):
      endPlayback()
      phase = .failed(problem)
    }
    if !isLast, ahead == nil { _ = load(index + 1) }
  }

  /// Call once the current media's first frame is on screen. Marks the
  /// delivery read exactly once.
  func didDisplay() async {
    guard !isClosed, case .showing(let media) = phase, let opened, !acknowledged.contains(opened.deliveryId) else {
      return
    }
    acknowledged.insert(opened.deliveryId)
    if case .photo = media { progress = 1 }
    do {
      try await core.acknowledgeViewed(deliveryId: opened.deliveryId)
    } catch {
      // The whisp stays unread on the server and can be opened again.
      acknowledged.remove(opened.deliveryId)
      Logger.viewer.error("Acknowledging a viewed whisp failed: \(error.localizedDescription, privacy: .public)")
      Observability.recordLater(error, during: "acknowledge viewed")
    }
  }

  func updateProgress(_ value: Double) {
    progress = value
  }

  /// Releases the current whisp and moves to the next, at once when it was
  /// opened ahead; a failed open ahead is opened again. Returns false when the queue is finished (the caller
  /// closes the viewer).
  func advance() async -> Bool {
    guard !isLast else { return false }
    let previous = opened
    opened = nil
    index += 1
    progress = 0
    if let ready = ahead, ready.index == index, ready.loaded.opened != nil {
      ahead = nil
      show(ready.loaded)
    } else {
      // An open ahead that decrypted nothing (offline, server busy) is
      // retried by `open()` below instead of shown as final.
      if ahead?.index == index { ahead = nil }
      phase = .opening
    }
    if let previous { await release(previous) }
    await open()
    return true
  }

  /// Drops the media, deletes the plaintext (and any opened ahead), and lets
  /// other apps' audio resume. Opens still in flight release themselves when
  /// they finish. Idempotent.
  func close() async {
    isClosed = true
    phase = .closed
    let waiting = ahead?.loaded.opened
    ahead = nil
    if let opened { await release(opened) }
    if let waiting { await release(waiting) }
    endPlayback()
  }

  private func endPlayback() {
    guard playsAudio else { return }
    playsAudio = false
    AppAudioSession.end()
  }

  /// Holds a background assertion so closing by leaving the app still
  /// deletes the plaintext before iOS suspends the process.
  private func release(_ opened: OpenedWhisp) async {
    guard !released.contains(opened.deliveryId) else { return }
    released.insert(opened.deliveryId)
    let assertion = BackgroundAssertion()
    assertion.begin(name: "Delete viewed whisp")
    defer { assertion.end() }
    do {
      try await core.releaseWhisp(deliveryId: opened.deliveryId)
    } catch {
      // AppModel purges plaintext on the next foreground activation.
      Logger.viewer.error("Releasing a whisp failed: \(error.localizedDescription, privacy: .public)")
      Observability.recordLater(error, during: "release whisp")
    }
  }
}
