import Foundation
import os
import WhispCore

/// Short, plain wording for send and open failures (Expo `failure-copy.ts`).
/// Core messages (`OutboxStatus` reasons, `lastError`, `CoreError.Server`'s
/// `reason`) are diagnostic: they are logged, never shown. Only the typed
/// `FailureReason` picks the wording.
enum FailureCopy {
  /// Friends who were skipped because they cannot receive whisps until they
  /// update. Pass names only when every affected friend is known.
  static func needsUpdate(_ names: [String]) -> String {
    guard !names.isEmpty else { return "Someone you picked needs to update whisp first." }
    let verb = names.count == 1 ? "needs" : "need"
    return "\(names.formatted(.list(type: .and))) \(verb) to update whisp before they can get encrypted whisps."
  }

  /// A paused or failed send. `names` are the friends it was for, used when
  /// they need to update whisp.
  static func send(_ failure: FailureReason, paused: Bool, names: [String] = []) -> String {
    switch failure {
    case .offline: "No connection. whisp will send it when you're back online."
    case .signedOut: "Sign in again to finish sending this whisp."
    case .sharingRestricted: "You can't send whisps right now. Check Profile for details."
    case .deviceUnavailable: "whisp is still setting up on this \(DeviceNoun.current). Reopen whisp, then try again."
    case .updateRequired: "This version of whisp is no longer supported. Update whisp to continue."
    case .recipientUpdateRequired: needsUpdate(names)
    case .recipientsChanged: "Someone you picked can't get whisps from you right now. Try sending it again."
    case .expired: "This whisp expired before it could send. Take it again."
    case .rejected: "This whisp couldn't be uploaded. Take it again."
    case .serverUnavailable: "whisp is having trouble right now. It will keep trying."
    case .compression: "This photo or video couldn't be prepared. Take it again."
    case .notDelivered: "This whisp couldn't be delivered. Send it again."
    case .storage: "Your \(DeviceNoun.current) is low on storage. Free up some space, then try again."
    case .alreadyViewed, .sentBeforeDevice, .unknown:
      paused ? "This whisp is paused until you retry it." : "This whisp couldn't be sent. Try sending it again."
    }
  }

  /// No connection, on a screen that isn't about sends (Android `error_offline`).
  static let offline = "Can't reach whisp. Check your connection and try again."

  /// The cause under a failure's own title on a screen that isn't about sends
  /// (sign-in, startup, devices, the terms check): offline says whisp can't be
  /// reached, without the outbox's "Anything queued is kept." or a send's
  /// wording; anything else is the problem's message.
  static func cause(_ problem: Problem) -> String {
    problem.kind == .offline ? offline : problem.message
  }

  /// Opening a whisp this account already viewed.
  static let alreadyOpened = Problem(
    kind: .failure, title: "Already opened", message: "You already saw this whisp. Each whisp can be viewed once.")

  /// Retry the claimed video in place before leaving the viewer.
  static let unplayable = Problem(
    kind: .failure, title: "Couldn't show this whisp",
    message: "The video couldn't be played. Try again before leaving this screen.")

  /// Opening a whisp whose key hasn't reached this device yet (the inbox
  /// normally hides these). It arrives when the sender's whisp next runs.
  static let sentBeforeDevice = Problem(kind: .failure, title: "Not ready yet", message: "Check back in a bit.")

  static let incompleteInvitation = Problem(
    kind: .failure, title: "Couldn't open this whisp",
    message: "This device can't decrypt this whisp. It stays unread. Try another device or ask the sender to send it again.")

  /// A claim can reach the server even when the response never reaches us.
  static func open(_ error: any Error, claiming: Bool = false) -> Problem {
    Logger.viewer.notice("A whisp could not be opened: \(error.localizedDescription, privacy: .private)")
    if case CoreError.Server(_, _, _, .alreadyViewed?) = error {
      return alreadyOpened
    }
    if case CoreError.Server(_, _, _, .sentBeforeDevice?) = error {
      return sentBeforeDevice
    }
    if case CoreError.ProtocolFailure(operation: "missing Welcome tree", _) = error {
      return incompleteInvitation
    }
    let problem = Problem(describing: error, report: false)
    switch problem.kind {
    case .offline:
      if !claiming {
        return Problem(
          kind: .offline, title: "Couldn't load this whisp",
          message: "It's still unopened. You can try again later from Friends.")
      }
      return Problem(kind: .offline, title: "Couldn't open this whisp", message: offline)
    case .signedOut, .locked, .finishingUpdate:
      return problem
    case .failure, .unavailable:
      return Problem(
        kind: .failure, title: "Couldn't open this whisp",
        message: claiming ? "Refresh your inbox and try again." : "Close it and try again. It stays unread.")
    }
  }

  /// Logs a send job's diagnostic text, which never reaches the screen.
  static func log(jobId: String, _ detail: String) {
    Logger.send.notice("Send \(jobId, privacy: .private): \(detail, privacy: .private)")
  }
}
