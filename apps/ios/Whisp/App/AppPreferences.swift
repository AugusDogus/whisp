import Foundation

/// Small, non-secret per-install settings. Secrets live in the Keychain via the core.
struct AppPreferences: @unchecked Sendable {
  // UserDefaults is thread-safe; it is just not marked Sendable.
  private let defaults: UserDefaults

  private static let onboardingKey = "whisp.onboarding.complete"
  private static let installationKey = "whisp.push.installationId"
  private static let personalColorKey = "whisp.signal.personalColor"
  private static let legacyMigrationDoneKey = "whisp.migration.legacyDone"

  init(defaults: UserDefaults) {
    self.defaults = defaults
  }

  static var standard: AppPreferences { AppPreferences(defaults: .standard) }

  /// A throwaway store for previews and tests.
  static func ephemeral(onboarded: Bool) -> AppPreferences {
    let name = "whisp.ephemeral.\(UUID().uuidString)"
    let defaults = UserDefaults(suiteName: name) ?? .standard
    defaults.removePersistentDomain(forName: name)
    let preferences = AppPreferences(defaults: defaults)
    preferences.onboardingComplete = onboarded
    return preferences
  }

  /// Permissions and terms were offered once on this install (Expo `whisp_onboarding_complete`).
  var onboardingComplete: Bool {
    get { defaults.bool(forKey: Self.onboardingKey) }
    nonmutating set { defaults.set(newValue, forKey: Self.onboardingKey) }
  }

  /// Missing until the person answers the one-time prompt or uses the switch.
  subscript(autoSaveFor accountID: String) -> Bool? {
    get { defaults.object(forKey: "whisp.camera.autoSave.\(accountID)") as? Bool }
    nonmutating set { defaults.set(newValue, forKey: "whisp.camera.autoSave.\(accountID)") }
  }

  /// Whether this account has already seen the one-time replay notification alert.
  subscript(seenReplayPromptFor accountID: String) -> Bool {
    get { defaults.bool(forKey: "whisp.replay.promptSeen.\(accountID)") }
    nonmutating set { defaults.set(newValue, forKey: "whisp.replay.promptSeen.\(accountID)") }
  }

  /// The personal color last derived for the signed-in account, so a launch
  /// paints it before the profile loads. Cleared on sign-out.
  var personalColor: DerivedPersonalColor? {
    get { defaults.string(forKey: Self.personalColorKey).flatMap(DerivedPersonalColor.init(encoded:)) }
    nonmutating set {
      if let newValue { defaults.set(newValue.encoded, forKey: Self.personalColorKey) } else {
        defaults.removeObject(forKey: Self.personalColorKey)
      }
    }
  }

  /// True once Expo migration reached `.finished` and onboarding state was applied,
  /// avoiding an FFI + disk read on every subsequent app launch.
  var legacyMigrationDone: Bool {
    get { defaults.bool(forKey: Self.legacyMigrationDoneKey) }
    nonmutating set { defaults.set(newValue, forKey: Self.legacyMigrationDoneKey) }
  }

  /// A UUID generated once per install, sent with push registration as Expo's `deviceId`.
  var installationId: String {
    if let existing = defaults.string(forKey: Self.installationKey), UUID(uuidString: existing) != nil {
      return existing
    }
    let created = UUID().uuidString.lowercased()
    defaults.set(created, forKey: Self.installationKey)
    return created
  }
}
