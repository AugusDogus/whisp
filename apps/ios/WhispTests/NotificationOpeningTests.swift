import Foundation
import SwiftUI
import Synchronization
import Testing
import UIKit
import WhispCore

@testable import Whisp

/// Deliberately ignore cancellation until the test releases the native call.
private final class DelayedNotificationCore: StubCore, @unchecked Sendable {
  let session = Mutex(SessionState.signedIn(account: PreviewData.account))
  private let responses = Mutex<[CheckedContinuation<[InboxItem], any Error>]>([])
  var waiting: Int { responses.withLock { $0.count } }

  override func sessionState() -> SessionState { session.withLock { $0 } }
  override func refreshInbox() async throws -> [InboxItem] {
    try await withCheckedThrowingContinuation { continuation in
      responses.withLock { $0.append(continuation) }
    }
  }

  func finish(_ index: Int = 0, offline: Bool = false) {
    let response = responses.withLock { $0.remove(at: index) }
    if offline {
      response.resume(throwing: CoreError.Network(reason: "offline"))
    } else {
      response.resume(returning: PreviewData.inbox())
    }
  }
}

@Suite @MainActor struct NotificationOpeningTests {
  private let target = NotificationTarget.whisp(senderId: "u-maya", deliveryId: "d-1")

  @Test func coverBlocksTheUnderlyingWindowUntilCancellation() async throws {
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let model = makeModel(PreviewCore(latency: .zero))
    model.open(target)
    let window = UIWindow(windowScene: scene)
    let host = UIHostingController(rootView: NotificationCover(opening: try #require(model.router.opening), model: model))
    window.rootViewController = host
    window.isHidden = false
    defer { window.isHidden = true }
    try await waitUntil { scene.windows.contains { $0.rootViewController is UIHostingController<OpeningWhisp> } }
    let cover = try #require(scene.windows.first { $0.rootViewController is UIHostingController<OpeningWhisp> })
    #expect(cover.windowLevel > window.windowLevel)
    #expect(cover.hitTest(CGPoint(x: 24, y: 100), with: nil) != nil)
    model.cancelNotification()
    window.rootViewController = nil
    try await waitUntil { cover.isHidden }
  }

  @Test func newestTapWinsWhenTheFirstFinishesLast() async throws {
    let core = DelayedNotificationCore()
    let model = makeModel(core)
    let first = model.open(target)
    try await waitUntil { core.waiting == 1 }
    let second = model.open(.whisp(senderId: "u-priya", deliveryId: "d-3"))
    try await waitUntil { core.waiting == 2 }
    core.finish(1)
    await second?.value
    let viewer = try #require(model.router.viewer)
    #expect(viewer.entries.map(\.item.deliveryId) == ["d-3"])
    core.finish()
    await first?.value
    #expect(model.router.viewer?.id == viewer.id)
    #expect(model.router.opening == nil)
  }

  @Test func leavingOrCancellingNeverReopensOverAManualViewer() async throws {
    for background in [true, false] {
      let core = DelayedNotificationCore()
      let model = makeModel(core)
      model.seedForPreview(session: core.sessionState(), inbox: PreviewData.inbox())
      let task = model.open(target)
      try await waitUntil { core.waiting == 1 }
      model.openWhisps(from: "u-priya")
      #expect(model.router.viewer == nil)
      if background { model.deactivate() } else { model.cancelNotification() }
      model.notificationActivityChanged(active: true)
      model.openWhisps(from: "u-priya")
      core.finish()
      await task?.value
      #expect(model.router.viewer?.entries.map(\.item.deliveryId) == ["d-3"])
      #expect(model.router.opening == nil)
      #expect(core.waiting == 0)
    }
  }

  @Test func failedTapCanRetryButCannotFollowAnAccountChange() async throws {
    let core = DelayedNotificationCore()
    let model = makeModel(core)
    let task = model.open(target)
    try await waitUntil { core.waiting == 1 }
    core.finish(offline: true)
    await task?.value
    #expect(model.router.opening?.problem?.kind == .offline)
    let retry = model.open(target)
    try await waitUntil { core.waiting == 1 }
    core.session.withLock { $0 = .signedOut }
    core.finish()
    await retry?.value
    #expect(model.router.opening == nil)
    #expect(model.router.viewer == nil)
    #expect(model.router.tab == .camera)
  }

  @Test func cancelBeforeRestoreDiscardsTap() async throws {
    let model = makeModel(PreviewCore(latency: .zero))
    model.open(target)
    #expect(model.router.opening?.isMessage == true)
    model.cancelNotification()
    await model.start()
    try await waitUntil { model.account != nil && !model.inbox.isEmpty }
    #expect(model.router.opening == nil)
    #expect(model.router.viewer == nil)
    #expect(model.router.tab == .camera)
  }

  @Test func inactiveTapWaitsForActivationAndCanRetry() async throws {
    let core = DelayedNotificationCore()
    let model = makeModel(core)
    model.notificationActivityChanged(active: false)
    #expect(model.open(target) == nil)
    #expect(core.waiting == 0)
    model.notificationActivityChanged(active: true)
    try await waitUntil { core.waiting == 1 }
    core.finish(offline: true)
    try await waitUntil { model.router.opening?.problem?.kind == .offline }
    let retry = model.open(target)
    try await waitUntil { core.waiting == 1 }
    core.finish()
    await retry?.value
    #expect(model.router.viewer?.entries.map(\.item.deliveryId) == ["d-1", "d-2"])
    #expect(model.router.opening == nil)
  }
}
