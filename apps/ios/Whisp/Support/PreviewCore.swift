#if DEBUG
  import Foundation
  import Synchronization
  import WhispCore

  /// In-memory stand-in for `WhispCore`, for previews, snapshot tests, and the
  /// Simulator demo (`-WhispDemo`). It behaves like the contract describes:
  /// listeners replay on subscribe, sends step through Compress (really
  /// compressed by `MediaCompressor`) to Sent, opened whisps are real files.
  final class PreviewCore: WhispCoreProtocol {
    enum Behavior: Sendable {
      /// Everything succeeds with sample data.
      case working
      /// Mirrors today's Rust stubs: network-backed calls throw `NotImplemented`.
      case notImplemented
    }

    private enum Stage: Sendable {
      case compress(source: String, output: String)
      case encrypting
      case confirming
    }

    private struct State: Sendable {
      var session: SessionState = .unknown
      var stored: SessionState
      var inbox: [InboxItem]
      var outbox: [OutboxItem]
      var stages: [String: Stage] = [:]
      var sessionListeners: [UUID: any SessionListener] = [:]
      var inboxListeners: [UUID: any InboxListener] = [:]
      var outboxListeners: [UUID: any OutboxListener] = [:]
    }

    private let behavior: Behavior
    private let state: Mutex<State>
    private let workDirectory: URL
    private let latency: Duration

    init(
      behavior: Behavior = .working, storedSession: SessionState = .signedIn(account: PreviewData.account),
      inbox: [InboxItem] = PreviewData.inbox(), outbox: [OutboxItem] = [], latency: Duration = .milliseconds(450)
    ) {
      self.behavior = behavior
      self.latency = latency
      state = Mutex(State(stored: storedSession, inbox: inbox, outbox: outbox))
      workDirectory = URL.temporaryDirectory.appending(path: "preview-core-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    // MARK: Session

    func sessionState() -> SessionState { state.withLock { $0.session } }

    func restoreSession() async throws -> SessionState {
      try await Task.sleep(for: latency)
      let session = state.withLock { state in
        state.session = state.stored
        return state.session
      }
      publishSession()
      return session
    }

    func beginSignIn(provider: AuthProvider) async throws -> SignInRequest {
      try await Task.sleep(for: latency)
      throw CoreError.NotImplemented(operation: "begin_sign_in")
    }

    func completeSignIn(callbackUrl: String) async throws -> Account {
      throw CoreError.NotImplemented(operation: "complete_sign_in")
    }

    func currentAccount() async throws -> Account {
      guard case .signedIn(let account) = sessionState() else { throw CoreError.NotSignedIn }
      return account
    }

    func signOut() async throws {
      state.withLock { $0.session = .signedOut }
      publishSession()
    }

    func prepareDevice() async throws -> DeviceInfo {
      try requireWorking("prepare_device")
      return DeviceInfo(deviceId: "00000000-0000-4000-8000-000000000001")
    }

    // MARK: Friends and inbox

    func friends() async throws -> [Friend] {
      try await Task.sleep(for: latency)
      try requireWorking("friends")
      return PreviewData.friends
    }

    func refreshInbox() async throws -> [InboxItem] {
      try await Task.sleep(for: latency)
      try requireWorking("refresh_inbox")
      publishInbox()
      return state.withLock { $0.inbox }
    }

    func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
      try requireWorking("open_whisp")
      try await Task.sleep(for: latency * 2)
      guard let item = state.withLock({ $0.inbox.first { $0.deliveryId == deliveryId } }) else {
        throw CoreError.NotFound(what: "delivery \(deliveryId)")
      }
      let seed = abs(deliveryId.hashValue)
      guard let data = await MainActor.run(body: { SampleArtwork.photo(seed: seed) }) else {
        throw CoreError.Storage(operation: "render sample", reason: "rendering failed")
      }
      let directory = workDirectory.appending(path: "plaintext", directoryHint: .isDirectory)
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
      let file = directory.appending(path: "\(deliveryId).jpg")
      try data.write(to: file, options: .atomic)
      return OpenedWhisp(
        deliveryId: deliveryId, messageId: item.messageId, senderId: item.senderId, mediaKind: .photo,
        plaintextPath: file.path(percentEncoded: false))
    }

    func acknowledgeViewed(deliveryId: String) async throws {
      state.withLock { $0.inbox.removeAll { $0.deliveryId == deliveryId } }
      publishInbox()
    }

    func releaseWhisp(deliveryId: String) async throws {
      let file = workDirectory.appending(path: "plaintext/\(deliveryId).jpg")
      if FileManager.default.fileExists(atPath: file.path(percentEncoded: false)) {
        try FileManager.default.removeItem(at: file)
      }
    }

    func purgePlaintext() throws {}

    // MARK: Sending

    func enqueueSend(request: SendRequest) async throws -> String {
      try requireWorking("enqueue_send")
      let jobId = UUID().uuidString.lowercased()
      let jobDirectory = workDirectory.appending(path: "jobs/\(jobId)", directoryHint: .isDirectory)
      try FileManager.default.createDirectory(at: jobDirectory, withIntermediateDirectories: true)
      let source = jobDirectory.appending(path: "source")
      try FileManager.default.copyItem(at: URL(fileURLWithPath: request.sourcePath), to: source)
      let item = OutboxItem(
        jobId: jobId, mediaKind: request.mediaKind, recipientIds: request.recipientIds, createdAt: .now,
        status: .sending(lastError: nil))
      state.withLock { state in
        state.outbox.insert(item, at: 0)
        state.stages[jobId] = .compress(
          source: source.path(percentEncoded: false),
          output: jobDirectory.appending(path: "compressed.jpg").path(percentEncoded: false))
      }
      publishOutbox()
      return jobId
    }

    func outbox() async throws -> [OutboxItem] {
      try requireWorking("outbox")
      publishOutbox()
      return state.withLock { $0.outbox }
    }

    func advanceSend(jobId: String) async throws -> SendStep {
      try requireWorking("advance_send")
      guard let stage = state.withLock({ $0.stages[jobId] }) else { throw CoreError.NotFound(what: "send job \(jobId)") }
      switch stage {
      case .compress(let source, let output):
        if FileManager.default.fileExists(atPath: output) {
          state.withLock { $0.stages[jobId] = .encrypting }
          return .continue
        }
        return .compress(mediaKind: .photo, sourcePath: source, outputPath: output)
      case .encrypting:
        try await Task.sleep(for: latency * 3)
        state.withLock { $0.stages[jobId] = .confirming }
        return .continue
      case .confirming:
        setStatus(.sent, for: jobId)
        state.withLock { $0.stages[jobId] = nil }
        return .sent
      }
    }

    func reportSendInterruption(jobId: String, reason: SendInterruption) async throws -> SendStep {
      let text = "Sending paused (\(reason)). Retry to continue."
      setStatus(.blocked(reason: text), for: jobId)
      return .blocked(reason: text)
    }

    func recordTransferResult(transferTag: String, outcome: TransferOutcome) throws {}

    func retrySend(jobId: String) async throws {
      setStatus(.sending(lastError: nil), for: jobId)
    }

    func dismissSend(jobId: String) async throws {
      state.withLock { $0.outbox.removeAll { $0.jobId == jobId } }
      publishOutbox()
    }

    // MARK: Subscriptions

    func subscribeSession(listener: any SessionListener) -> Subscription {
      let id = UUID()
      let current = state.withLock { state in
        state.sessionListeners[id] = listener
        return state.session
      }
      listener.onSessionChanged(state: current)
      return PreviewSubscription { [weak self] in self?.unsubscribe(id) }
    }

    func subscribeInbox(listener: any InboxListener) -> Subscription {
      let id = UUID()
      let current = state.withLock { state in
        state.inboxListeners[id] = listener
        return state.inbox
      }
      listener.onInboxChanged(items: current)
      return PreviewSubscription { [weak self] in self?.unsubscribe(id) }
    }

    func subscribeOutbox(listener: any OutboxListener) -> Subscription {
      let id = UUID()
      let current = state.withLock { state in
        state.outboxListeners[id] = listener
        return state.outbox
      }
      listener.onOutboxChanged(items: current)
      return PreviewSubscription { [weak self] in self?.unsubscribe(id) }
    }

    // MARK: Helpers

    private func unsubscribe(_ id: UUID) {
      state.withLock { state in
        state.sessionListeners[id] = nil
        state.inboxListeners[id] = nil
        state.outboxListeners[id] = nil
      }
    }

    private func requireWorking(_ operation: String) throws {
      if behavior == .notImplemented { throw CoreError.NotImplemented(operation: operation) }
    }

    private func setStatus(_ status: OutboxStatus, for jobId: String) {
      state.withLock { state in
        if let index = state.outbox.firstIndex(where: { $0.jobId == jobId }) {
          state.outbox[index].status = status
        }
      }
      publishOutbox()
    }

    private func publishSession() {
      let (session, listeners) = state.withLock { ($0.session, Array($0.sessionListeners.values)) }
      listeners.forEach { $0.onSessionChanged(state: session) }
    }

    private func publishInbox() {
      let (items, listeners) = state.withLock { ($0.inbox, Array($0.inboxListeners.values)) }
      listeners.forEach { $0.onInboxChanged(items: items) }
    }

    private func publishOutbox() {
      let (items, listeners) = state.withLock { ($0.outbox, Array($0.outboxListeners.values)) }
      listeners.forEach { $0.onOutboxChanged(items: items) }
    }
  }

  private final class PreviewSubscription: Subscription, @unchecked Sendable {
    private let onCancel: @Sendable () -> Void

    init(onCancel: @escaping @Sendable () -> Void) {
      self.onCancel = onCancel
      super.init(noHandle: Subscription.NoHandle())
    }

    required init(unsafeFromHandle handle: UInt64) {
      onCancel = {}
      super.init(unsafeFromHandle: handle)
    }

    override func cancel() { onCancel() }
  }

  /// Runs send jobs in-process with no OS scheduling or transfers.
  final class InProcessSends: SendScheduling {
    private let runner: SendRunner

    init(core: any WhispCoreProtocol) {
      runner = SendRunner(
        core: core,
        compress: { kind, source, output in try await MediaCompressor.compress(kind, from: source, to: output) },
        startTransfer: { _ in })
    }

    @MainActor
    func runNow(jobIds: [String]?) {
      let runner = runner
      Task { _ = await runner.run(jobIds: jobIds) }
    }
  }
#endif
