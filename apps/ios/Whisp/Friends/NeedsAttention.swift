import SwiftUI
import WhispCore

/// A send that stopped and needs the person, as a card on Friends: paused
/// (retry it), failed (dismiss it), or failed because a friend needs to update
/// whisp (acknowledge it).
struct StalledSend: Identifiable, Equatable {
  enum Action: Equatable {
    /// Paused: the core resumes it on `retry_send`.
    case retry
    /// Failed: `dismiss_send` removes it.
    case dismiss
    /// Failed until a friend updates whisp: retrying can't help, so the card
    /// only acknowledges it (and dismisses it).
    case gotIt

    var title: String {
      switch self {
      case .retry: "Retry"
      case .dismiss: "Dismiss"
      case .gotIt: "Got it"
      }
    }
  }

  let item: OutboxItem
  /// "Maya Chen", "Climbing crew".
  let recipients: String
  let message: String
  let action: Action

  /// "To Maya Chen", "To Climbing crew".
  var title: String { "To \(recipients)" }
  var id: String { item.jobId }
  var isPaused: Bool { action == .retry }

  /// Paused waits on you; failed is red; a friend who must update is
  /// theirs to fix: no ring, dimmed, the download badge (design.md 3.1).
  var ring: RingState {
    switch action {
    case .retry: RingState(ring: .paused, badge: .paused)
    case .dismiss: RingState(ring: .failed, badge: .failed)
    case .gotIt: RingState(ring: .none, badge: .needsUpdate, isDimmed: true)
    }
  }

  /// The button's spoken label, naming who the whisp was for so several
  /// cards don't read alike. Names keep their case.
  var actionLabel: String {
    switch action {
    case .retry: "Retry sending to \(recipients)"
    case .dismiss: "Dismiss the whisp to \(recipients)"
    case .gotIt: "Got it, whisp to \(recipients)"
    }
  }
}

extension AppModel {
  /// Paused and failed sends, in outbox order (newest first). Cached per outbox/friends/groups snapshot.
  var needsAttention: [StalledSend] {
    cachedStalledSends {
      outbox.compactMap { item in
        let names = item.recipientIds.compactMap(knownName(for:))
        let allNames = names.count == item.recipientIds.count ? names : []
        let recipients = self.recipients(of: item)
        switch item.status {
        case .blocked(_, let failure):
          return StalledSend(
            item: item, recipients: recipients, message: FailureCopy.send(failure, paused: true, names: allNames), action: .retry)
        case .failed(_, let failure):
          return StalledSend(
            item: item, recipients: recipients, message: FailureCopy.send(failure, paused: false, names: allNames),
            action: failure == .recipientUpdateRequired ? .gotIt : .dismiss)
        case .sending, .sent:
          return nil
        }
      }
    }
  }

  /// Retries every paused send, direct and group (the outbox accessory's
  /// "Paused · Tap to retry").
  func retryPausedSends() async throws(Problem) {
    var retried: [String] = []
    defer { if !retried.isEmpty { sends.runNow(jobIds: retried) } }
    for item in outbox where item.isPaused {
      do { try await core.retrySend(jobId: item.jobId) } catch { throw Problem(error, during: "retry send") }
      retried.append(item.jobId)
    }
  }
}

/// One stalled send: who it was for, what happened, and the one thing to do.
struct StalledSendCard: View {
  let send: StalledSend
  let people: [Person]
  let act: () -> Void
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  var body: some View {
    let layout =
      dynamicTypeSize.isAccessibilitySize
      ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(alignment: .center, spacing: 14))
    layout {
      HStack(alignment: .top, spacing: 14) {
        EmberRing(state: send.ring, diameter: 44) {
          if people.count > 1 {
            GroupAvatar(members: people, size: 44, ringed: true)
          } else if let person = people.first {
            Avatar(person, size: 44)
          }
        }
        VStack(alignment: .leading, spacing: 3) {
          Text(send.title).font(.subheadline.weight(.semibold)).lineLimit(2)
          Text(send.message)
            .font(.footnote)
            .foregroundStyle(send.action == .dismiss ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
            .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
      }
      if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 4) }
      Button(send.action.title, action: act)
        .font(.subheadline.weight(.semibold))
        .buttonStyle(.glass)
        .controlSize(.small)
        .accessibilityLabel(send.actionLabel)
        // Voice Control still matches the visible word.
        .accessibilityInputLabels([send.action.title])
    }
    .padding(16)
    .frame(maxWidth: .infinity, alignment: .leading)
    .glassEffect(.regular, in: .rect(cornerRadius: 28))
  }
}
