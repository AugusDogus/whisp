import AuthenticationServices
import Foundation
import os
import WhispCore

/// A failure phrased for people: what happened and what to do next.
/// Built from `CoreError` cases, never by parsing text.
struct Problem: Error, Equatable, Hashable, Sendable {
  enum Kind: Equatable, Hashable, Sendable {
    /// The core has not implemented this yet. Nothing changed.
    case unavailable
    /// No usable connection; retrying later is expected to work.
    case offline
    /// The session is gone; sign in again.
    case signedOut
    /// Protected data (Keychain) is locked.
    case locked
    /// The upgrade from the previous whisp app has not finished; a restart finishes it.
    case finishingUpdate
    /// Anything else.
    case failure
  }

  var kind: Kind
  var title: String
  var message: String

  init(kind: Kind, title: String, message: String) {
    self.kind = kind
    self.title = title
    self.message = message
  }

  init(_ error: any Error) {
    self.init(describing: error, report: true)
  }

  init(_ error: any Error, during action: StaticString) {
    self.init(describing: error, report: false)
    guard !(error is Problem), !(error is CancellationError), (error as? URLError)?.code != .cancelled,
      (error as? ASWebAuthenticationSessionError)?.code != .canceledLogin else { return }
    if case PhotoLibrary.Failure.denied = error { return }
    Task { @MainActor in Observability.record(.actionFailure(error, during: action)) }
  }

  /// The viewer supplies its own stage-specific report when a failure becomes visible.
  init(describing error: any Error, report: Bool) {
    switch error {
    case let problem as Problem:
      self = problem
    case let error as CoreError:
      if report { Observability.recordLater(error) }
      self.init(core: error)
    case let error as ASWebAuthenticationSessionError where error.code == .presentationContextInvalid:
      self.init(kind: .failure, title: "Couldn't open sign-in", message: "whisp couldn't show the Discord sign-in page. Try again.")
    case let error as URLError where error.code == .notConnectedToInternet:
      self.init(kind: .offline, title: "You're offline", message: "Check your connection and try again.")
    default:
      if report { Observability.recordLater(error) }
      self.init(kind: .failure, title: "Something went wrong", message: error.localizedDescription)
    }
  }

  static let inboxUnavailable = Problem(
    kind: .failure, title: "Couldn't refresh your inbox",
    message: "New whisps may be missing. Try again in a moment.")

  private init(core error: CoreError) {
    let text = error.localizedDescription
    switch error {
    case .NotImplemented:
      self.init(
        kind: .unavailable, title: "Not available yet",
        message: "This part of whisp is still being built. Nothing was changed.")
    case .Network:
      self.init(
        kind: .offline, title: "Can't reach whisp",
        message: "Check your connection and try again. Anything queued is kept.")
    case .NotSignedIn, .Unauthorized:
      self.init(
        kind: .signedOut, title: "Signed out",
        message: "Sign in again to continue. Queued whisps are kept.")
    case .ProtectedDataUnavailable:
      self.init(
        kind: .locked, title: "Unlock your \(DeviceNoun.current)",
        message: "Unlock your \(DeviceNoun.current) to use whisp's encryption keys.")
    case .SignInFailed:
      self.init(kind: .failure, title: "Sign-in didn't finish", message: "\(text) Try again.")
    case .Server(_, _, _, .alreadyViewed?):
      self = FailureCopy.alreadyOpened
    case .Server(_, _, _, .sentBeforeDevice?):
      self = FailureCopy.sentBeforeDevice
    case .Server(let operation, 500...599, _, let failure)
      where ["messages.inbox", "groups.inbox", "friends.list"].contains(operation)
        && (failure == nil || failure == .unknown || failure == .serverUnavailable):
      self = .inboxUnavailable
    case .Server(_, _, _, let failure?) where failure != .unknown:
      // The server's text is diagnostic once it gave a stable reason.
      Logger.app.notice("Server failure (\(String(describing: failure), privacy: .public)): \(text, privacy: .private)")
      self.init(
        kind: failure == .offline ? .offline : .failure, title: "whisp had a problem",
        message: FailureCopy.send(failure, paused: false))
    case .Server(_, _, let reason, _):
      self.init(kind: .failure, title: "whisp had a problem", message: reason)
    case .Storage:
      self.init(kind: .failure, title: "Couldn't save", message: "\(text) Check free space and try again.")
    case .NotFound:
      self.init(kind: .failure, title: "No longer available", message: "\(text) Pull to refresh.")
    case .ProtocolFailure(operation: CoreError.pendingImportOperation, _):
      self.init(
        kind: .finishingUpdate, title: "Finishing your upgrade",
        message: "Restart whisp to finish, then try again. whisps from before the update are kept.")
    case .ProtocolFailure, .AccountChanged, .InvalidInput:
      self.init(kind: .failure, title: "Something went wrong", message: text)
    }
  }

  var systemImage: String {
    switch kind {
    case .unavailable: "hammer"
    case .offline: "wifi.slash"
    case .signedOut: "person.crop.circle.badge.exclamationmark"
    case .locked: "lock"
    case .finishingUpdate: "arrow.clockwise"
    case .failure: "exclamationmark.triangle"
    }
  }
}

/// A value that loads asynchronously and can fail.
enum Loadable<Value: Sendable>: Sendable {
  case loading
  case loaded(Value)
  case failed(Problem)

  var value: Value? {
    if case .loaded(let value) = self { value } else { nil }
  }

  var problem: Problem? {
    if case .failed(let problem) = self { problem } else { nil }
  }
}

extension Loadable: Equatable where Value: Equatable {}

extension CoreError {
  /// whisp-core's only `ProtocolFailure` for this operation: the Expo import is
  /// still pending for this account (docs/native/migration.md, "An unfinished
  /// import"). An expected state the UI shows as "Finishing your upgrade".
  static let pendingImportOperation = "encryption setup"
}
