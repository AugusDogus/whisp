import Foundation
import Observation
import os
import UIKit
import WhispCore

/// View-once playback of a queue of deliveries, story style. For each one:
/// open (download + decrypt) -> display -> acknowledge once -> release when
/// moving on or closing. Nothing is marked read before it was on screen.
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

  let request: ViewerRequest
  private(set) var index = 0
  private(set) var phase: Phase = .opening
  /// Playback progress of the current whisp, 0...1.
  private(set) var progress: Double = 0

  @ObservationIgnored private let core: any WhispCoreProtocol
  @ObservationIgnored private var opened: OpenedWhisp?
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
    let entry = current
    do {
      let opened = try await core.openWhisp(deliveryId: entry.item.deliveryId)
      // Closed or moved on while decrypting: delete the plaintext right away,
      // without replacing the whisp that is current now.
      guard !isClosed, current.item.deliveryId == opened.deliveryId else {
        await release(opened)
        return
      }
      self.opened = opened
      let url = URL(fileURLWithPath: opened.plaintextPath)
      switch opened.mediaKind {
      case .photo:
        guard let image = await CaptureStore.decodeForDisplay(url) else {
          phase = .failed(
            Problem(
              kind: .failure, title: "Couldn't show this whisp",
              message: "The photo couldn't be read. It stays unread so you can try again."))
          return
        }
        guard !isClosed, current.item.deliveryId == opened.deliveryId else { return }
        endPlayback()
        phase = .showing(.photo(image))
      case .video:
        AppAudioSession.beginPlayback()
        playsAudio = true
        phase = .showing(.video(url, duration: opened.durationMs.map { .milliseconds(Int64($0)) }))
      }
    } catch {
      guard !isClosed else { return }
      phase = .failed(FailureCopy.open(error))
    }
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

  /// Releases the current whisp and moves to the next. Returns false when the
  /// queue is finished (the caller closes the viewer).
  func advance() async -> Bool {
    guard !isLast else { return false }
    let previous = opened
    opened = nil
    index += 1
    progress = 0
    phase = .opening
    if let previous { await release(previous) }
    await open()
    return true
  }

  /// Drops the media, deletes the plaintext, and lets other apps' audio
  /// resume. Idempotent.
  func close() async {
    isClosed = true
    phase = .closed
    if let opened { await release(opened) }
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
