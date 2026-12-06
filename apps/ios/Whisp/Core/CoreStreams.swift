import WhispCore

/// Bridges the core's listener callbacks (delivered on Rust threads) into
/// `AsyncStream`s that `@MainActor` models can iterate. Only the latest
/// snapshot matters, so each stream keeps just the newest value.
extension WhispCoreProtocol {
  func sessionUpdates() -> AsyncStream<SessionState> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let subscription = subscribeSession(listener: Forwarder(continuation))
      continuation.onTermination = { _ in subscription.cancel() }
    }
  }

  func outboxUpdates() -> AsyncStream<[OutboxItem]> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let subscription = subscribeOutbox(listener: Forwarder(continuation))
      continuation.onTermination = { _ in subscription.cancel() }
    }
  }

  func inboxUpdates() -> AsyncStream<[InboxItem]> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let subscription = subscribeInbox(listener: Forwarder(continuation))
      continuation.onTermination = { _ in subscription.cancel() }
    }
  }
}

private final class Forwarder<Value: Sendable>: Sendable {
  let continuation: AsyncStream<Value>.Continuation
  init(_ continuation: AsyncStream<Value>.Continuation) { self.continuation = continuation }
}

extension Forwarder: SessionListener where Value == SessionState {
  func onSessionChanged(state: SessionState) { continuation.yield(state) }
}

extension Forwarder: OutboxListener where Value == [OutboxItem] {
  func onOutboxChanged(items: [OutboxItem]) { continuation.yield(items) }
}

extension Forwarder: InboxListener where Value == [InboxItem] {
  func onInboxChanged(items: [InboxItem]) { continuation.yield(items) }
}
