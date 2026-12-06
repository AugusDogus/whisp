import UIKit

/// Wraps `beginBackgroundTask`, ending it exactly once.
@MainActor
final class BackgroundAssertion {
  private var identifier = UIBackgroundTaskIdentifier.invalid

  func begin(name: String, onExpiration: @escaping @MainActor () -> Void = {}) {
    identifier = UIApplication.shared.beginBackgroundTask(withName: name) { [self] in
      onExpiration()
      end()
    }
  }

  func end() {
    guard identifier != .invalid else { return }
    UIApplication.shared.endBackgroundTask(identifier)
    identifier = .invalid
  }
}
