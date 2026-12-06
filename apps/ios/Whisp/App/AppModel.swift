import AuthenticationServices
import Foundation
import Observation
import os
import UIKit
import WhispCore

enum AppTab: Hashable {
  case camera, friends
}

/// A delivery the viewer should open.
struct ViewerRequest: Identifiable, Hashable {
  let item: InboxItem
  let senderName: String
  let senderImageURL: URL?
  var id: String { item.deliveryId }
}

/// Navigation state shared across tabs.
@Observable @MainActor
final class Router {
  var tab: AppTab = .camera
  var viewer: ViewerRequest?
  var showingProfile = false
  /// Friends to preselect in the next send sheet (reply from the friends list).
  var replyRecipients: [String] = []
}

/// Owns the core for the UI: mirrors its session, inbox, and outbox into
/// observable state and runs the lifecycle in core-contract.md.
@Observable @MainActor
final class AppModel {
  let core: any WhispCoreProtocol
  let sends: any SendScheduling
  let camera: CameraModel
  let router = Router()

  private(set) var session: SessionState
  /// Why the session could not be restored (locked Keychain, unreadable record).
  private(set) var startupProblem: Problem?
  private(set) var friends: Loadable<[Friend]> = .loading
  private(set) var inbox: [InboxItem] = []
  private(set) var inboxProblem: Problem?
  private(set) var outbox: [OutboxItem] = []
  private(set) var isSigningIn = false
  var signInProblem: Problem?

  @ObservationIgnored private let directories: AppDirectories?
  @ObservationIgnored private var observers: [Task<Void, Never>] = []
  @ObservationIgnored private var started = false

  init(core: any WhispCoreProtocol, sends: any SendScheduling, camera: CameraModel, directories: AppDirectories?) {
    self.core = core
    self.sends = sends
    self.camera = camera
    self.directories = directories
    session = core.sessionState()
  }

  var account: Account? {
    if case .signedIn(let account) = session { account } else { nil }
  }

  var unreadCount: Int { inbox.count }

  // MARK: Lifecycle

  /// Foreground start: observe the core, purge crash leftovers, restore the session.
  func start() async {
    guard !started else { return }
    started = true
    observe()
    if let directories {
      do { try directories.prepare() } catch {
        Logger.app.error("Preparing app directories failed: \(error.localizedDescription, privacy: .public)")
      }
    }
    CaptureStore.purge()
    purgePlaintext()
    await restoreSession()
  }

  /// Every later foreground activation. Also sweeps plaintext a viewer could
  /// not delete because the app was suspended mid-release.
  func activate() async {
    guard started else { return }
    purgePlaintext()
    guard account != nil else { return }
    sends.runNow(jobIds: nil)
    await prepareDevice()
    await refreshInbox()
  }

  /// Retries while the Keychain is locked: after the unlock notification, or
  /// with a short backoff when iOS already reports protected data as
  /// available but the Keychain still refuses. Stops when cancelled.
  func restoreSession() async {
    var backoff: [Duration] = [.seconds(1), .seconds(2), .seconds(5)]
    while !Task.isCancelled {
      do {
        _ = try await core.restoreSession()
        startupProblem = nil
        return
      } catch CoreError.ProtectedDataUnavailable {
        startupProblem = Problem(CoreError.ProtectedDataUnavailable)
        if UIApplication.shared.isProtectedDataAvailable {
          let delay = backoff.count > 1 ? backoff.removeFirst() : backoff[0]
          do { try await Task.sleep(for: delay) } catch { return }
        } else {
          await waitForProtectedData()
        }
      } catch {
        startupProblem = Problem(error)
        return
      }
    }
  }

  private func purgePlaintext() {
    do { try core.purgePlaintext() } catch {
      Logger.app.error("Purging leftover plaintext failed: \(error.localizedDescription, privacy: .public)")
    }
  }

  private func observe() {
    let core = core
    observers = [
      Task { [weak self] in
        for await state in core.sessionUpdates() { self?.apply(state) }
      },
      Task { [weak self] in
        for await items in core.inboxUpdates() { self?.inbox = items.sorted { $0.receivedAt < $1.receivedAt } }
      },
      Task { [weak self] in
        for await items in core.outboxUpdates() { self?.outbox = items.sorted { $0.createdAt > $1.createdAt } }
      },
    ]
  }

  private func apply(_ state: SessionState) {
    let wasSignedIn = account != nil
    session = state
    switch state {
    case .signedIn where !wasSignedIn:
      startupProblem = nil
      Task { await didSignIn() }
    case .signedOut:
      friends = .loading
      inbox = []
      inboxProblem = nil
      // The next account must not inherit this one's unsent photo or sheets.
      camera.discard()
      router.tab = .camera
      router.viewer = nil
      router.showingProfile = false
      router.replyRecipients = []
    default:
      break
    }
  }

  private func didSignIn() async {
    await prepareDevice()
    do {
      _ = try await core.outbox()
    } catch {
      Logger.app.notice("Loading the outbox failed: \(error.localizedDescription, privacy: .public)")
    }
    sends.runNow(jobIds: nil)
    async let friends: Void = refreshFriends()
    async let inbox: Void = refreshInbox()
    _ = await (friends, inbox)
  }

  private func prepareDevice() async {
    do {
      _ = try await core.prepareDevice()
    } catch {
      // Sends and opens surface their own errors; this keeps keys topped up.
      Logger.app.notice("Preparing the device failed: \(error.localizedDescription, privacy: .public)")
    }
  }

  private func waitForProtectedData() async {
    guard !UIApplication.shared.isProtectedDataAvailable else { return }
    let notifications = NotificationCenter.default.notifications(
      named: UIApplication.protectedDataDidBecomeAvailableNotification)
    for await _ in notifications.map({ _ in () }) { return }
  }

  // MARK: Auth

  /// Runs the Discord OAuth flow. `authenticate` presents the web session and
  /// returns the callback URL.
  func signIn(authenticate: (_ url: URL, _ callbackScheme: String) async throws -> URL) async {
    guard !isSigningIn else { return }
    isSigningIn = true
    defer { isSigningIn = false }
    do {
      let request = try await core.beginSignIn(provider: .discord)
      guard let url = URL(string: request.authorizeUrl) else {
        throw Problem(kind: .failure, title: "Sign-in didn't start", message: "whisp received an invalid sign-in address. Try again.")
      }
      let callback = try await authenticate(url, request.callbackScheme)
      _ = try await core.completeSignIn(callbackUrl: callback.absoluteString)
    } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
      return
    } catch {
      signInProblem = Problem(error)
    }
  }

  func signOut() async throws(Problem) {
    do {
      try await core.signOut()
    } catch {
      throw Problem(error)
    }
  }

  // MARK: Friends and inbox

  func refreshFriends() async {
    do {
      friends = .loaded(try await core.friends())
    } catch {
      if friends.value == nil { friends = .failed(Problem(error)) }
      Logger.app.notice("Loading friends failed: \(error.localizedDescription, privacy: .public)")
    }
  }

  /// The core publishes the result; the inbox listener is the only writer of
  /// `inbox`, so a slow refresh can't overwrite a newer snapshot.
  func refreshInbox() async {
    do {
      _ = try await core.refreshInbox()
      inboxProblem = nil
    } catch {
      inboxProblem = Problem(error)
    }
  }

  func refresh() async {
    async let friends: Void = refreshFriends()
    async let inbox: Void = refreshInbox()
    _ = await (friends, inbox)
  }

  /// Opens the oldest unread whisp in `row`.
  func open(_ row: FriendRow) {
    guard let item = row.unread.first else { return }
    router.viewer = ViewerRequest(item: item, senderName: row.name, senderImageURL: row.imageURL)
  }

  /// Switches to the camera with `row` preselected as the recipient.
  func reply(to row: FriendRow) {
    router.replyRecipients = [row.id]
    router.tab = .camera
  }

  // MARK: Sending

  /// Queues `capture` for `recipients`. On success the capture file is
  /// deleted (the core copied it) and a background run starts.
  func send(_ capture: Capture, to recipients: [String]) async throws(Problem) {
    let jobId: String
    do {
      jobId = try await core.enqueueSend(
        request: SendRequest(
          sourcePath: capture.fileURL.path(percentEncoded: false), mediaKind: capture.kind,
          recipientIds: recipients))
    } catch {
      throw Problem(error)
    }
    camera.discard()
    router.replyRecipients = []
    sends.runNow(jobIds: [jobId])
  }

  func retrySend(_ item: OutboxItem) async throws(Problem) {
    do {
      try await core.retrySend(jobId: item.jobId)
    } catch {
      throw Problem(error)
    }
    sends.runNow(jobIds: [item.jobId])
  }

  func dismissSend(_ item: OutboxItem) async throws(Problem) {
    do {
      try await core.dismissSend(jobId: item.jobId)
    } catch {
      throw Problem(error)
    }
  }

  /// Display name for a friend ID, for outbox rows.
  func name(for friendId: String) -> String {
    friends.value?.first { $0.id == friendId }?.name ?? "a friend"
  }
}

#if DEBUG
  extension AppModel {
    /// Puts the model straight into a state for previews and snapshots.
    func seedForPreview(
      session: SessionState, startupProblem: Problem? = nil, friends: Loadable<[Friend]> = .loading,
      inbox: [InboxItem] = [], outbox: [OutboxItem] = []
    ) {
      self.session = session
      self.startupProblem = startupProblem
      self.friends = friends
      self.inbox = inbox
      self.outbox = outbox
    }
  }
#endif
