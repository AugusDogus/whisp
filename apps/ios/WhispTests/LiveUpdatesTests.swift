import Observation
import Synchronization
import Testing
import WhispCore

@testable import Whisp

/// Counts `startLiveUpdates` calls and the cancellations of what they returned.
private final class LiveCore: StubCore, @unchecked Sendable {
  let started = Mutex(0)
  let cancelled = Mutex(0)

  override func startLiveUpdates() async -> Subscription {
    started.withLock { $0 += 1 }
    return CallbackSubscription { [self] in cancelled.withLock { $0 += 1 } }
  }
}

private final class CallbackSubscription: Subscription, @unchecked Sendable {
  private let onCancel: @Sendable () -> Void

  init(onCancel: @escaping @Sendable () -> Void) {
    self.onCancel = onCancel
    super.init(noHandle: Subscription.NoHandle())
  }

  required init(unsafeFromHandle handle: UInt64) { fatalError("only created in tests") }

  override func cancel() { onCancel() }
}

/// A cold launch with replayable local rows but no usable network.
private final class OfflineCore: StubCore, @unchecked Sendable {
  override func sessionState() -> SessionState { .unknown }
  override func subscribeSession(listener: any SessionListener) -> Subscription {
    listener.onSessionChanged(state: .signedIn(account: PreviewData.account))
    return Subscription(noHandle: .init())
  }
  override func restoreSession() async throws -> SessionState { .signedIn(account: PreviewData.account) }
  override func subscribeInbox(listener: any InboxListener) -> Subscription {
    listener.onInboxChanged(items: PreviewData.inbox())
    return Subscription(noHandle: .init())
  }
  override func subscribeFriends(listener: any FriendsListener) -> Subscription {
    listener.onFriendsChanged(friends: PreviewData.friends())
    return Subscription(noHandle: .init())
  }
  override func refreshInbox() async throws -> [InboxItem] { throw CoreError.Network(reason: "offline") }
}

@Suite @MainActor struct LiveUpdatesTests {
  @Test func cachedWaitingNamesStillObserveInboxChanges() {
    let model = PreviewEnvironment.signedIn.makeModel()
    _ = model.waitingNames
    let changed = Mutex(false)
    withObservationTracking {
      _ = model.waitingNames
    } onChange: {
      changed.withLock { $0 = true }
    }
    model.seedForPreview(session: model.session, inbox: [])
    #expect(changed.withLock { $0 })
    #expect(model.waitingPeople.isEmpty)
  }

  @Test func offlineNotificationDoesNotOpenCachedWhisps() async throws {
    let model = makeModel(OfflineCore())
    await model.start()
    try await waitUntil { model.account != nil && !model.inbox.isEmpty }

    await model.open(.whisp(senderId: "u-maya", deliveryId: "d-1"))?.value
    #expect(model.router.opening?.problem?.kind == .offline)

    #expect(model.router.viewer == nil)
    #expect(model.router.tab == .camera)
  }

  @Test func restoresCachedFriendsAndInboxEvenWhenRefreshFails() async throws {
    let model = makeModel(OfflineCore())
    await model.start()
    try await waitUntil { model.inboxProblem != nil && model.friends.value != nil && !model.inbox.isEmpty }
    #expect(model.friends.value?.first?.name == "Maya Chen")
    #expect(model.inbox.map(\.deliveryId) == ["d-3", "d-1", "d-2"])
  }

  /// Whisps sent while the app is open must arrive without push: the model
  /// holds the core's polling from launch until it backgrounds, and resumes
  /// it on the next activation.
  @Test func pollsWhileForegroundedAndStopsInTheBackground() async {
    let core = LiveCore()
    let model = makeModel(core)

    await model.start()
    #expect(core.started.withLock { $0 } == 1)

    await model.activate()
    #expect(core.started.withLock { $0 } == 1, "an activation keeps the running poll")

    model.deactivate()
    #expect(core.cancelled.withLock { $0 } == 1)

    await model.activate()
    #expect(core.started.withLock { $0 } == 2)
    #expect(core.cancelled.withLock { $0 } == 1)
  }
}
