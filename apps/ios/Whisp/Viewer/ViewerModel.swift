import Foundation
import Observation
import os
import UIKit
import WhispCore

/// View-once playback of a queue of deliveries, story style. For each one:
/// prepare -> claim exclusively -> display -> acknowledge -> release.
/// A claim consumes the delivery. Preparation alone never consumes it.
///
/// While one whisp shows, the next is opened ahead, so a tap can claim it
/// while the old one burns (design.md 3.7). Opening ahead acknowledges
/// nothing, keeps at most one plaintext ahead, and releases it on close.
@Observable @MainActor
final class ViewerModel {
  enum Media: Equatable {
    case photo(UIImage)
    case video(URL)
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
    case failed(OpenedWhisp?, Problem, TelemetryRecord)

    var opened: OpenedWhisp? {
      switch self {
      case .ready(let opened, _): opened
      case .failed(let opened, _, _): opened
      }
    }
  }

  let request: ViewerRequest
  private(set) var index = 0
  private(set) var phase: Phase = .opening
  /// Playback progress of the current whisp, 0...1.
  private(set) var progress: Double = 0

  @ObservationIgnored private let core: any WhispCoreProtocol
  private let onClaimed: (@MainActor (String) -> Void)?
  @ObservationIgnored private var opened: OpenedWhisp?
  /// Decrypted whisps for a 2-minute replay batch (`request.replaySenderId != nil`).
  @ObservationIgnored private var replayWhisps: [OpenedWhisp] = []
  /// Opens in flight, by queue position.
  @ObservationIgnored private var loads: [Int: Task<Void, Never>] = [:]
  /// The next whisp, opened ahead and waiting for its turn.
  @ObservationIgnored private var ahead: (index: Int, loaded: Loaded)?
  private var acknowledged: Set<String> = []
  // A lost response may still mean the server consumed this whisp.
  private var claimAttempted = false
  /// Whisps this viewer put on screen: the only ones a display callback may
  /// mark read, even after the viewer moved on or closed.
  @ObservationIgnored private var shown: Set<String> = []
  @ObservationIgnored private var released: Set<String> = []
  @ObservationIgnored private var isClosed = false
  @ObservationIgnored private(set) var isClaiming = false
  /// Whether a video took the audio session, so it is handed back.
  @ObservationIgnored private var playsAudio = false

  init(request: ViewerRequest, core: any WhispCoreProtocol, onClaimed: (@MainActor (String) -> Void)? = nil) {
    self.request = request
    self.core = core
    self.onClaimed = onClaimed
  }

  var current: ViewerEntry { request.entries[index] }
  var isLast: Bool {
    if request.replaySenderId != nil, !replayWhisps.isEmpty {
      return index == replayWhisps.count - 1
    }
    return index == request.entries.count - 1
  }

  /// Whether the header shows progress. A new whisp can open before its list
  /// row says it is a video, so what is showing decides too.
  var showsFuse: Bool {
    if case .showing(.video) = phase { return true }
    return request.entries.count > 1 || current.item.mediaKind == .video
  }

  var canTapToAdvance: Bool {
    guard case .showing = phase else { return false }
    if let opened, request.replaySenderId != nil {
      return shown.contains(opened.deliveryId)
    }
    return acknowledged.contains(current.item.deliveryId)
  }

  var canSkipForNow: Bool { canRetry && !claimAttempted }

  /// A prepared video can retry playback in this viewer. Never retry
  /// for an already opened whisp, one sent before this device was set up
  /// (its key comes later), a signed-out session, or a pending update.
  var canRetry: Bool {
    guard case .failed(let problem) = phase, problem != FailureCopy.alreadyOpened,
      problem != FailureCopy.sentBeforeDevice, problem != FailureCopy.incompleteInvitation
    else { return false }
    switch problem.kind {
    case .offline, .locked, .failure: return true
    case .signedOut, .unavailable, .finishingUpdate: return false
    }
  }

  /// Only pre-claim failures can reopen. A playback failure retries the
  /// same private file until the viewer leaves, never a second claim.
  func retry() async {
    guard canRetry, !isClosed else { return }
    if let failed = opened {
      if failed.mediaKind == .video {
        let url = URL(fileURLWithPath: failed.plaintextPath)
        show(.ready(failed, .video(url)))
        return
      }
      phase = .opening
      opened = nil
      await release(failed)
      guard !isClosed else { return }
      released.remove(failed.deliveryId)
    }
    phase = .opening
    await open()
  }

  /// Opens the current whisp. Safe to call repeatedly.
  func open() async {
    guard case .opening = phase, opened == nil, !isClosed, !isClaiming else { return }
    if let senderId = request.replaySenderId {
      await openReplay(senderId: senderId)
      return
    }
    await load(index).value
  }

  private func openReplay(senderId: String) async {
    do {
      let whisps = try await core.openReplay(senderId: senderId)
      if isClosed {
        for whisp in whisps { await release(whisp) }
        return
      }
      guard !whisps.isEmpty else {
        phase = .closed
        return
      }
      replayWhisps = whisps
      index = 0
      await showReplay(at: 0)
    } catch {
      guard !isClosed else { return }
      show(.failed(nil, FailureCopy.open(error, claiming: false), .viewerFailure(error)))
    }
  }

  private func showReplay(at position: Int) async {
    guard position < replayWhisps.count else { return }
    let whisp = replayWhisps[position]
    let url = URL(fileURLWithPath: whisp.plaintextPath)
    switch whisp.mediaKind {
    case .photo:
      guard let image = await CaptureStore.decodeForDisplay(url) else {
        show(
          .failed(
            whisp,
            Problem(kind: .failure, title: "Couldn't show this whisp", message: "The photo couldn't be read."),
            .viewerMedia(.photo)))
        return
      }
      guard !isClosed, position == index else { return }
      show(.ready(whisp, .photo(image)))
    case .video:
      show(.ready(whisp, .video(url)))
    }
  }

  /// Starts (or joins) the open of the whisp at `position`. When it finishes
  /// it is shown if it is current and still opening, kept if it is ahead, and
  /// released at once if the viewer closed or moved past it.
  private func load(_ position: Int) -> Task<Void, Never> {
    if let task = loads[position] { return task }
    let entry = request.entries[position]
    let task = Task {
      let loaded = await decrypt(entry)
      defer { loads[position] = nil }
      if isClosed || position < index {
        if let opened = loaded.opened { await release(opened) }
      } else if position == index {
        guard case .opening = phase, opened == nil else {
          if let opened = loaded.opened, opened.deliveryId != self.opened?.deliveryId { await release(opened) }
          return
        }
        await claimAndShow(loaded, at: position)
      } else {
        ahead = (position, loaded)
      }
    }
    loads[position] = task
    return task
  }

  private func decrypt(_ entry: ViewerEntry) async -> Loaded {
    let attempted = claimAttempted && current.item.deliveryId == entry.item.deliveryId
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
              message: attempted ? "The photo couldn't be read. Try again." : "The photo couldn't be read. It stays unread so you can try again."),
            .viewerMedia(.photo))
        }
        return .ready(opened, .photo(image))
      case .video:
        return .ready(opened, .video(url))
      }
    } catch {
      return .failed(nil, FailureCopy.open(error, claiming: attempted), .viewerFailure(error))
    }
  }

  /// Puts a finished open on screen, then opens the next one ahead.
  private func show(_ loaded: Loaded) {
    opened = loaded.opened
    if case .ready(let whisp, _) = loaded { shown.insert(whisp.deliveryId) }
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
    case .failed(_, let problem, let report):
      Observability.record(report)
      endPlayback()
      phase = .failed(problem)
    }
    if request.replaySenderId == nil, !isLast, ahead == nil { _ = load(index + 1) }
  }

  /// Call once `deliveryId`'s media is on screen (a photo appeared, a
  /// video's first frame is ready), with the ID captured when it appeared.
  /// Finishes the receipt even if the callback lands after the viewer moved
  /// on or closed. The claim already consumed the whisp.
  func didDisplay(_ deliveryId: String) async {
    guard shown.contains(deliveryId), !acknowledged.contains(deliveryId) else { return }
    acknowledged.insert(deliveryId)
    if opened?.deliveryId == deliveryId, case .showing(.photo) = phase { progress = 1 }
    if request.replaySenderId != nil { return }
    do {
      try await core.acknowledgeViewed(deliveryId: deliveryId)
    } catch {
      // Only the server's confirmation is missing: the core kept the view
      // and retries it on every inbox refresh, so it never opens again.
      Logger.viewer.error("Acknowledging a viewed whisp failed: \(error.localizedDescription, privacy: .private)")
      Observability.recordLater(error, during: "acknowledge viewed")
    }
  }

  /// The first frame failed. Keep the claimed file for an in-place retry.
  func videoFailed(_ deliveryId: String) {
    guard opened?.deliveryId == deliveryId, !acknowledged.contains(deliveryId),
      case .showing(.video) = phase
    else { return }
    Observability.record(.viewerMedia(.video))
    shown.remove(deliveryId)
    endPlayback()
    phase = .failed(FailureCopy.unplayable)
  }

  /// Only the visible view calls this. A warning never cancels a transfer or consumes a view.
  func reportSlowViewer() {
    switch phase {
    case .opening:
      Observability.record(.viewerMedia(isClaiming ? .claim : .open, slow: true))
    case .showing(.video) where !acknowledged.contains(current.item.deliveryId):
      Observability.record(.viewerMedia(.video, slow: true))
    default: break
    }
  }

  /// A video fading out still reports: only the current one moves the progress.
  func updateProgress(_ value: Double, for deliveryId: String) {
    guard opened?.deliveryId == deliveryId, case .showing(.video) = phase else { return }
    progress = value
  }

  func advance() async -> Bool {
    guard canTapToAdvance else { return false }
    return await moveToNext()
  }

  func skipFailed() async -> Bool {
    guard case .failed = phase else { return false }
    return await moveToNext()
  }

  /// A failed preload retries on demand. An unfinished one joins the same task.
  private func moveToNext() async -> Bool {
    guard !isClosed, !isLast, !isClaiming else { return false }
    if request.replaySenderId != nil {
      let previous = opened
      opened = nil
      index += 1
      progress = 0
      phase = .opening
      if let previous { await release(previous) }
      await showReplay(at: index)
      return true
    }
    let previous = opened
    opened = nil
    index += 1
    claimAttempted = false
    let position = index
    progress = 0
    phase = .opening
    let ready = ahead
    ahead = nil
    if let ready, ready.index == position, ready.loaded.opened != nil {
      await claimAndShow(ready.loaded, at: position)
    } else {
      _ = load(position)
    }
    if let previous { await release(previous) }
    await loads[position]?.value
    return true
  }

  /// Claim only when the file is prepared and about to appear. The core
  /// removes the losing copy, including when it cannot reach the server.
  private func claimAndShow(_ loaded: Loaded, at position: Int) async {
    guard case .ready(let whisp, _) = loaded else {
      show(loaded)
      return
    }
    claimAttempted = true
    isClaiming = true
    defer { isClaiming = false }
    do {
      try await core.confirmUnviewed(deliveryId: whisp.deliveryId)
    } catch {
      guard !isClosed, position == index else { return }
      show(.failed(nil, FailureCopy.open(error, claiming: true), .viewerFailure(error, claiming: true)))
      return
    }
    // A successful claim consumes the delivery even if the viewer closed while waiting.
    onClaimed?(whisp.deliveryId)
    guard !isClosed, position == index else { return await release(whisp) }
    show(loaded)
  }

  /// Drops the media, deletes the plaintext (and any opened ahead), and lets
  /// other apps' audio resume. Opens still in flight release themselves when
  /// they finish. Idempotent.
  func close() async {
    isClosed = true
    phase = .closed
    let waiting = ahead?.loaded.opened
    ahead = nil
    if !replayWhisps.isEmpty {
      for whisp in replayWhisps { await release(whisp) }
      replayWhisps.removeAll()
    }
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
      Logger.viewer.error("Releasing a whisp failed: \(error.localizedDescription, privacy: .private)")
      Observability.recordLater(error, during: "release whisp")
    }
  }
}
