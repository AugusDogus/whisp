import os
import SwiftUI
import WhispCore

/// How a conversation is protected, in plain words (docs/native/pq-mls.md).
/// A downgrade is explained calmly: whisps stay end-to-end encrypted. Same
/// wording as Android's `encryption_*` strings.
struct EncryptionCopy: Equatable {
  let title: String
  let message: String
  let systemImage: String

  /// Nil when there is nothing to say yet (no conversation).
  /// `names` resolves user IDs (the current account as "you"); nil means unknown.
  init?(_ encryption: ConversationEncryption, names: (String) -> String?) {
    switch encryption {
    case .notEstablished:
      return nil
    case .postQuantum:
      title = "Post-quantum encrypted"
      message = "End-to-end encrypted, with protection against future quantum computers."
      systemImage = "lock.shield"
    case .classical:
      title = "End-to-end encrypted"
      message = "Post-quantum protection turns on once everyone here updates whisp."
      systemImage = "lock"
    case .downgraded(let userIds):
      title = "Post-quantum protection is off"
      var people: [String] = []
      for name in userIds.map({ names($0) ?? "someone" }) where !people.contains(name) { people.append(name) }
      message =
        "Turned off by an older whisp on a device belonging to \(people.formatted(.list(type: .and))). Whisps here stay end-to-end encrypted."
      systemImage = "lock.open"
    }
  }
}

/// A list section describing a conversation's encryption, once loaded.
struct EncryptionSection: View {
  let encryption: ConversationEncryption?
  /// Names for user IDs; the current account reads as "you".
  let names: (String) -> String?

  var body: some View {
    if let encryption, let copy = EncryptionCopy(encryption, names: names) {
      Section {
        Label {
          VStack(alignment: .leading, spacing: 2) {
            Text(copy.title).font(.subheadline.weight(.semibold))
            Text(copy.message).font(.footnote).foregroundStyle(.secondary)
          }
        } icon: {
          Image(systemName: copy.systemImage).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
      }
    }
  }
}

extension AppModel {
  /// `target`'s encryption, or nil when there is nothing to show: an older
  /// server without post-quantum support answers 404, or it can't be loaded.
  func encryption(of target: ConversationTarget) async -> ConversationEncryption? {
    do {
      return try await core.conversationEncryption(target: target)
    } catch CoreError.Server(_, 404, _, _) {
      return nil
    } catch {
      Logger.app.notice("Loading conversation encryption failed: \(error.localizedDescription, privacy: .public)")
      if !(error is CancellationError) { Observability.record(error, during: "load conversation encryption") }
      return nil
    }
  }
}
