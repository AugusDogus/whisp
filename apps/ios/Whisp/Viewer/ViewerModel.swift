import Foundation
import Observation
import os
import UIKit
import WhispCore

/// One-time viewing of a delivery:
/// open (download + decrypt) -> display -> acknowledge once -> release on close.
@Observable @MainActor
final class ViewerModel {
  enum Phase {
    case opening
    case showing(UIImage)
    case failed(Problem)
    case closed
  }

  let request: ViewerRequest
  private(set) var phase: Phase = .opening

  @ObservationIgnored private let core: any WhispCoreProtocol
  @ObservationIgnored private var opened: OpenedWhisp?
  @ObservationIgnored private var acknowledged = false
  @ObservationIgnored private var released = false
  @ObservationIgnored private var isClosed = false

  init(request: ViewerRequest, core: any WhispCoreProtocol) {
    self.request = request
    self.core = core
  }

  func open() async {
    guard case .opening = phase, opened == nil else { return }
    do {
      let opened = try await core.openWhisp(deliveryId: request.item.deliveryId)
      self.opened = opened
      // Closed while decrypting: delete the plaintext right away.
      guard !isClosed else {
        await release()
        return
      }
      guard opened.mediaKind == .photo else {
        phase = .failed(
          Problem(kind: .unavailable, title: "Videos aren't supported yet", message: "This version of whisp can only show photos. The whisp stays unread."))
        return
      }
      guard let image = await CaptureStore.decodeForDisplay(URL(fileURLWithPath: opened.plaintextPath)) else {
        phase = .failed(
          Problem(kind: .failure, title: "Couldn't show this whisp", message: "The photo couldn't be read. It stays unread so you can try again."))
        return
      }
      guard !isClosed else { return }
      phase = .showing(image)
    } catch {
      guard !isClosed else { return }
      phase = .failed(Problem(error))
    }
  }

  /// Call once the decoded image is on screen. Marks the delivery read exactly once.
  func didDisplay() async {
    guard !acknowledged, !isClosed, case .showing = phase, let opened else { return }
    acknowledged = true
    do {
      try await core.acknowledgeViewed(deliveryId: opened.deliveryId)
    } catch {
      // The whisp stays unread on the server and can be opened again.
      Logger.viewer.error("Acknowledging a viewed whisp failed: \(error.localizedDescription, privacy: .public)")
    }
  }

  /// Drops the image and deletes the plaintext. Idempotent.
  func close() async {
    isClosed = true
    phase = .closed
    await release()
  }

  /// Holds a background assertion so closing by leaving the app still
  /// deletes the plaintext before iOS suspends the process.
  private func release() async {
    guard let opened, !released else { return }
    released = true
    let assertion = BackgroundAssertion()
    assertion.begin(name: "Delete viewed whisp")
    defer { assertion.end() }
    do {
      try await core.releaseWhisp(deliveryId: opened.deliveryId)
    } catch {
      // AppModel purges plaintext on the next foreground activation.
      Logger.viewer.error("Releasing a whisp failed: \(error.localizedDescription, privacy: .public)")
    }
  }
}
