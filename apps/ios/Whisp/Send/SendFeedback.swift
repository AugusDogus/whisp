import Foundation
import WhispCore

/// Announces a send's outcome once, when this process sees its status change
/// (Expo `reconcileNativeSends` toasts): a pause, a failure, or a delivery
/// that skipped friends who need to update whisp. Jobs that finished while the
/// app was not running are not announced; their friend rows and Sending show
/// them.
struct SendFeedback {
  private var seen: [String: OutboxStatus] = [:]

  /// Records `items` and returns the notice for the latest change, if any.
  /// `names` resolves friend IDs, nil when unknown.
  mutating func update(_ items: [OutboxItem], names: (String) -> String?) -> Toast? {
    var notice: Toast?
    var next: [String: OutboxStatus] = [:]
    for item in items {
      next[item.jobId] = item.status
      guard let previous = seen[item.jobId], previous != item.status else { continue }
      notice = Self.notice(for: item, names: names) ?? notice
    }
    seen = next
    return notice
  }

  static func notice(for item: OutboxItem, names: (String) -> String?) -> Toast? {
    switch item.status {
    case .sending:
      return nil
    case .sent:
      let skipped = item.skippedRecipientIds
      guard !skipped.isEmpty else { return nil }
      return Toast(
        text: "Delivered. \(FailureCopy.needsUpdate(allNames(skipped, names)))", systemImage: "exclamationmark.circle",
        tone: .warning)
    case .blocked(let reason, let failure):
      FailureCopy.log(jobId: item.jobId, "paused: \(reason)")
      return Toast(text: item.copy(for: failure, paused: true, names: names), systemImage: "pause.circle", tone: .warning)
    case .failed(let reason, let failure):
      FailureCopy.log(jobId: item.jobId, "failed: \(reason)")
      return Toast(text: item.copy(for: failure, paused: false, names: names), systemImage: "exclamationmark.circle", tone: .failure)
    }
  }
}

extension OutboxItem {
  /// A paused send straight to friends (not a group) that includes `friendId`.
  func isPausedDirectSend(to friendId: String) -> Bool {
    guard case .blocked = status, groupId == nil else { return false }
    return recipientIds.contains(friendId)
  }

  /// Friends a sent whisp skipped because they need to update whisp.
  var skippedRecipientIds: [String] {
    guard case .sent = status else { return [] }
    return recipients.filter { $0.status == .skipped }.map(\.userId)
  }

  /// Plain wording for this send's `failure`, naming its friends when they
  /// need to update whisp.
  fileprivate func copy(for failure: FailureReason, paused: Bool, names: (String) -> String?) -> String {
    FailureCopy.send(failure, paused: paused, names: allNames(recipientIds, names))
  }

  /// The Sending screen's status line.
  func statusText(names: (String) -> String?) -> String {
    switch status {
    case .sending(_, let failure?):
      FailureCopy.send(failure, paused: false)
    case .sending(.some, nil):
      "Waiting to retry…"
    case .sending(nil, nil):
      "Sending…"
    case .sent:
      skippedRecipientIds.isEmpty
        ? "Delivered" : "Delivered. \(FailureCopy.needsUpdate(allNames(skippedRecipientIds, names)))"
    case .blocked(_, let failure):
      "\(copy(for: failure, paused: true, names: names)) Swipe to retry."
    case .failed(_, let failure):
      copy(for: failure, paused: false, names: names)
    }
  }
}

/// Every friend's name, or none unless all are known (Expo `friendNames`).
private func allNames(_ ids: [String], _ names: (String) -> String?) -> [String] {
  let known = ids.compactMap(names)
  return known.count == ids.count ? known : []
}
