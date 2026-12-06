import Foundation

/// Small, non-secret per-install settings. Secrets live in the Keychain via the core.
struct AppPreferences: @unchecked Sendable {
  // UserDefaults is thread-safe; it is just not marked Sendable.
  private let defaults: UserDefaults

  private static let onboardingKey = "whisp.onboarding.complete"
  private static let installationKey = "whisp.push.installationId"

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
