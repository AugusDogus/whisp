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

@Suite @MainActor struct LiveUpdatesTests {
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
