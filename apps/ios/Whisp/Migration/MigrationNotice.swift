import WhispCore

/// What the Expo import has to tell the person (docs/native/migration.md,
/// "Outcomes for the UI"). Each notice shows where it applies until it no
/// longer does or is dismissed.
enum MigrationNotice: Hashable, Sendable {
  /// The Expo sign-in expired or could not be read. Shown while signed out.
  case signInAgain
  /// This account's Expo encryption identity could not be carried over, for
  /// good: whisps sent to it before the update can't be opened here. Shown
  /// while that account is signed in.
  case olderWhispsLocked(userId: String)
  /// The import stopped on a storage failure; it runs again on the next launch.
  case restartToFinish

  /// The notices for one import outcome, in display order. An account that
  /// is `UnreadableKey` is read again on the next launch, so it is not final
  /// and says nothing yet. A signed-out Expo app needs no "again".
  static func notices(for outcome: LegacyImportOutcome) -> [MigrationNotice] {
    switch outcome {
    case .imported(let report):
      var notices: [MigrationNotice] = []
      switch report.session {
      case .expired, .unreadable: notices.append(.signInAgain)
      case .imported, .keptNative, .signedOut: break
      }
      for account in report.accounts {
        switch account.result {
        case .failed(.missingKey), .failed(.wrongKey), .failed(.damagedState):
          notices.append(.olderWhispsLocked(userId: account.userId))
        case .failed(.unreadableKey), .imported, .keptNativeDevice:
          break
        }
      }
      return notices
    case .failed(.storage):
      return [.restartToFinish]
    case .failed(.verificationFailed), .nothingToImport, .verified, .finished, .locked:
      return []
    }
  }

  var title: String {
    switch self {
    case .signInAgain: "Sign in again"
    case .olderWhispsLocked: "Some older whisps can't be opened"
    case .restartToFinish: "Finishing your upgrade"
    }
  }

  var message: String {
    switch self {
    case .signInAgain: "whisp was updated. Sign in again to continue."
    case .olderWhispsLocked:
      "Whisps sent to you before the update can't be opened on this iPhone. New whisps work as usual."
    case .restartToFinish: "whisp couldn't finish updating. Free up some space and restart whisp. Your data is safe."
    }
  }

  var systemImage: String {
    switch self {
    case .signInAgain: "person.crop.circle"
    case .olderWhispsLocked: "clock.arrow.circlepath"
    case .restartToFinish: "arrow.clockwise"
    }
  }
}
