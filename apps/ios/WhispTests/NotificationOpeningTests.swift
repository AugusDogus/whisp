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

@Suite(.serialized) @MainActor struct NotificationOpeningTests {
  private let target = NotificationTarget.whisp(senderId: "u-maya", deliveryId: "d-1")

  @Test func delegateDoesNotRestartTheSceneLaunchTap() throws {
    let core = PreviewCore()
    let model = makeModel(core)
    let push = PushCoordinator(core: core, preferences: model.preferences, configuration: .init(environment: .development))
    push.model = model
    let tap = PushCoordinator.Tap(identifier: "alert", date: PreviewData.clock, target: target)
    push.open(tap)
    let opening = try #require(model.router.opening)
    #expect(opening.sender(in: model) == nil)
    push.open(tap)
    #expect(model.router.opening === opening)
    model.cancelNotification()
    push.open(tap)
    #expect(model.router.opening == nil)
    push.open(.init(identifier: "alert", date: PreviewData.clock.addingTimeInterval(1), target: target))
    #expect(model.router.opening?.target == target)
  }

  @Test func revealStartsEmptyAndExpandsFromTheCenterToEveryCorner() {
    for rect in [CGRect(x: 0, y: 0, width: 300, height: 400), CGRect(x: 8, y: 12, width: 400, height: 300)] {
      #expect(RevealCircle(progress: 0).path(in: rect).isEmpty)
      let middle = RevealCircle(progress: 0.5).path(in: rect).boundingRect
      #expect(middle.midX == rect.midX && middle.midY == rect.midY)
      #expect(middle.size == CGSize(width: 250, height: 250))
      #expect(RevealCircle(progress: 1).path(in: rect).boundingRect.contains(rect))
    }
  }

  @Test(arguments: [true, false])
  func notificationReachesThePresentedViewer(cold: Bool) async throws {
    let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let model = makeModel(PreviewCore(latency: .milliseconds(100)))
    let window = UIWindow(windowScene: scene)
    if cold { model.open(target) }
    window.rootViewController = UIHostingController(
      rootView: RootView().environment(model).environment(model.router).environment(\.scenePhase, .active))
    window.makeKeyAndVisible()
    defer {
      window.isHidden = true
      window.rootViewController = nil
    }
    if !cold {
      try await waitUntil { !model.inbox.isEmpty }
      model.open(.whisp(senderId: "u-priya", deliveryId: "d-3"))
    }
    let opening = try #require(model.router.opening)
    func notificationWindow() -> UIWindow? {
      scene.windows.first {
        ($0.rootViewController as? UIHostingController<OpeningWhisp>)?.rootView.opening === opening && !$0.isHidden
      }
    }
    try await waitUntil { notificationWindow() != nil }
    let cover = try #require(notificationWindow())
    try await waitUntil { model.router.viewer != nil }
    #expect(model.router.notificationCover === opening)
    #expect(model.router.presentedViewer == nil)
    let deliveryId = cold ? "d-1" : "d-3"
    try await waitUntil(timeout: .seconds(20)) {
      !model.inbox.isEmpty && !model.inbox.contains { $0.deliveryId == deliveryId }
    }
    // Keep the viewer on screen through the reveal before exercising dismissal.
    try await Task.sleep(for: .milliseconds(600))
    #expect(model.router.viewer?.entries.first?.item.deliveryId == deliveryId)
    #expect(notificationWindow() === cover)
    model.router.viewer = nil
    try await waitUntil { cover.isHidden }
  }

  @Test func directTapKeepsTheSameCoverThroughViewing() async throws {
    let core = DelayedNotificationCore()
    let model = makeModel(core)
    model.seedForPreview(session: core.sessionState(), inbox: PreviewData.inbox())
    let task = model.open(target)
    let cover = try #require(model.router.notificationCover)
    #expect(cover.sender(in: model)?.name == PreviewData.inbox()[0].senderName)
    #expect(model.router.viewer == nil)
    try await waitUntil { core.waiting == 1 }
    core.finish()
    await task?.value
    let viewer = try #require(model.router.viewer)
    #expect(model.router.notificationCover === cover)
    #expect(model.router.notificationViewer?.request == viewer)
    model.router.compose(to: .friends(["u-maya"]))
    #expect(model.router.notificationCover == nil)
    #expect(model.router.viewer == nil)
    #expect(model.router.tab == .camera)
  }

  @Test func cancellationDuringPresentationDropsThePendingViewer() async throws {
    let core = DelayedNotificationCore()
    let model = makeModel(core)
    let task = model.open(target)
    try await waitUntil { core.waiting == 1 }
    core.finish()
    await task?.value
    #expect(model.router.viewer != nil)
    model.deactivate()
    #expect(model.router.notificationCover == nil)
    #expect(model.router.viewer == nil)
  }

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

  @Test func updateRequiredNotificationAndVersionCheckGateTheApp() async throws {
    final class VersionCore: StubCore, @unchecked Sendable {
      let result = Mutex<Result<AppUpdatePolicy, CoreError>>(.success(.supported))
      override func checkAppVersion() async throws -> AppUpdatePolicy { try result.withLock { try $0.get() } }
    }
    let core = VersionCore()
    let model = makeModel(core)
    let required = AppUpdatePolicy.updateRequired(
      minBuild: 1050, updateUrl: "itms-beta://", message: "Update whisp to continue.")
    core.result.withLock { $0 = .success(required) }
    await model.open(.updateRequired)?.value
    #expect(model.updatePolicy == required)
    #expect(model.router.opening == nil)

    // Transient network error preserves the current policy instead of clearing or falsely blocking.
    core.result.withLock { $0 = .failure(.Network(reason: "offline")) }
    await model.checkAppVersion()
    #expect(model.updatePolicy == required)

    core.result.withLock { $0 = .success(.supported) }
    await model.checkAppVersion()
    #expect(model.updatePolicy == .supported)
  }
}
