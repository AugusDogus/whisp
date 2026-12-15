import Observation
import WhispCore

/// The per-category notification preferences: loaded once, written one
/// change at a time so the server sees them in order and a failed write can't
/// undo a later one.
@Observable @MainActor
final class NotificationSettingsModel {
  private(set) var preferences: Loadable<NotificationPreferences> = .loading
  private(set) var isSaving = false
  /// Why the last change didn't save, shown under the toggles.
  private(set) var writeError: String?

  @ObservationIgnored private let core: any WhispCoreProtocol

  init(core: any WhispCoreProtocol) {
    self.core = core
  }

  /// Loads (or, after a failure, loads again).
  func load() async {
    if preferences.value == nil { preferences = .loading }
    do {
      preferences = .loaded(try await core.notificationPreferences())
    } catch {
      let problem = Problem(error)
      guard preferences.value == nil else { return }
      preferences = .failed(Problem(kind: problem.kind, title: "Couldn't load notification settings", message: problem.message))
    }
  }

  /// Turns one category on or off, reverting it if the server refuses.
  func set(_ key: WritableKeyPath<NotificationPreferences, Bool>, to value: Bool) async {
    guard !isSaving, let previous = preferences.value else { return }
    var next = previous
    next[keyPath: key] = value
    preferences = .loaded(next)
    writeError = nil
    isSaving = true
    defer { isSaving = false }
    do {
      try await core.setNotificationPreferences(preferences: next)
    } catch {
      preferences = .loaded(previous)
      writeError = "Couldn't save that change. \(Problem(error, during: "update notifications").message)"
    }
  }
}
