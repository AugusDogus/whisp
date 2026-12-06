import os
import SwiftUI
import WhispCore

/// How a conversation is protected, in plain words (docs/native/pq-mls.md).
/// A downgrade is explained calmly: whisps stay end-to-end encrypted.
struct EncryptionCopy: Equatable {
  let title: String
  let message: String
  let systemImage: String

  /// Nil when there is nothing to say yet (no conversation).
  /// `names` resolves user IDs; nil means unknown.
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
      let known = userIds.compactMap(names)
      let who =
        known.isEmpty || known.count != userIds.count
          ? "An older whisp on someone's device turned it off."
          : "An older whisp on \(known.count == 1 ? "a device" : "devices") belonging to \(known.formatted(.list(type: .and))) turned it off."
      message = "\(who) Whisps here stay end-to-end encrypted."
      systemImage = "lock.trianglebadge.exclamationmark"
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
  /// `target`'s encryption, or nil when it can't be loaded (offline, or an
  /// older server without post-quantum support answers 404): show nothing.
  func encryption(of target: ConversationTarget) async -> ConversationEncryption? {
    do {
      return try await core.conversationEncryption(target: target)
    } catch {
      Logger.app.notice("Loading conversation encryption failed: \(error.localizedDescription, privacy: .public)")
      return nil
    }
  }
}
