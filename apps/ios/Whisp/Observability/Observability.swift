import Foundation
import Observation
import os
import WhispCore

/// Crash reporting (Sentry) and analytics (PostHog) for the app. Both stay off
/// unless the build provides their keys (see `ObservabilitySettings`); every
/// entry point is then a no-op, so the app works the same without them.
///
/// Integration, three calls:
/// 1. `Observability.start()` first in `application(_:didFinishLaunchingWithOptions:)`,
///    so crashes during launch are reported.
/// 2. `Observability.observe(runtime.model)` once the runtime exists: identifies
///    the account on sign-in and resets on sign-out, sends a screen event per
///    route change, and records send failures from the outbox.
/// 3. `Observability.record(error, during: "…")` where the app catches a core
///    error it does not otherwise surface, and in `Problem.init(_:)` for the
///    ones it shows; `recordLater` from code that is not on the main actor.
@MainActor
enum Observability {
  private static let logger = Logger(subsystem: "whisp.chat", category: "observability")
  private static var settings: ObservabilitySettings?
  private static var observers: [Task<Void, Never>] = []

  /// Whether `start()` has run (whatever it enabled).
  static var isStarted: Bool { settings != nil }

  static func start(bundle: Bundle = .main) {
    guard settings == nil else { return }
    #if DEBUG
      let isDebug = true
    #else
      let isDebug = false
    #endif
    let parsed = ObservabilitySettings.parse(infoDictionary: bundle.infoDictionary ?? [:], isDebug: isDebug)
    settings = parsed
    for issue in parsed.issues {
      logger.error("\(issue.message, privacy: .public)")
    }
    if let sentry = parsed.sentry { CrashReporting.start(sentry) }
    if let postHog = parsed.postHog { Analytics.start(postHog) }
  }

  static func observe(_ model: AppModel) {
    guard observers.isEmpty, let settings, settings.sentry != nil || settings.postHog != nil else { return }
    let crashReporting = settings.sentry != nil
    let analytics = settings.postHog
    observers = [
      Task {
        var identity = IdentityTracker()
        for await session in Observations({ model.session }) {
          guard let change = identity.next(session) else { continue }
          switch change {
          case .identify(let account, let previousAccount):
            if crashReporting { CrashReporting.setUser(id: account.id) }
            if analytics != nil {
              if previousAccount { Analytics.reset() }
              Analytics.identify(account)
            }
          case .reset:
            if crashReporting { CrashReporting.setUser(id: nil) }
            if analytics != nil { Analytics.resetIfIdentified() }
          }
        }
      },
      Task {
        var last: Screen?
        for await screen in Observations({ ScreenState(model: model).screen }) where screen != last {
          last = screen
          if crashReporting {
            CrashReporting.record(
              TelemetryRecord(
                delivery: .breadcrumb, level: .info, category: "navigation", message: screen.rawValue, data: [:],
                fingerprint: []))
          }
          if let analytics { Analytics.screen(screen, replayEnabled: analytics.sessionReplay) }
        }
      },
      Task {
        guard crashReporting else { return }
        var outbox = OutboxTelemetry()
        for await items in Observations({ model.outbox }) {
          outbox.records(for: items).forEach(CrashReporting.record)
        }
      },
    ]
  }

  /// Receives records instead of Sentry, for tests.
  static var sink: (@MainActor (TelemetryRecord) -> Void)?

  /// Fixed lifecycle markers give crash and watchdog reports context without tracing.
  static func breadcrumb(_ action: StaticString) {
    record(TelemetryRecord(
      delivery: .breadcrumb, level: .info, category: "app", message: "\(action)", data: [:], fingerprint: []))
  }

  /// Records a caught failure as a breadcrumb or event (see `TelemetryRecord`).
  /// `action` is a literal naming what failed, such as "open whisp".
  static func record(_ error: any Error, during action: StaticString? = nil) {
    guard !(error is CancellationError), (error as? URLError)?.code != .cancelled else { return }
    record(.error(error, during: action))
  }

  /// `record` from any thread or actor; delivered on the main actor.
  nonisolated static func recordLater(_ error: any Error, during action: StaticString? = nil) {
    Task { @MainActor in record(error, during: action) }
  }

  static func record(_ record: TelemetryRecord) {
    if let sink {
      sink(record)
      return
    }
    guard settings?.sentry != nil else { return }
    CrashReporting.record(record)
  }
}

/// Turns session states into identity changes: identify once per account,
/// reset when the session ends. The first signed-out state also resets, in
/// case an earlier run ended signed in (a session revoked while whisp was closed).
struct IdentityTracker: Sendable {
  enum Change: Equatable, Sendable {
    /// `previousAccount` is true when another account was identified before.
    case identify(Account, previousAccount: Bool)
    case reset
  }

  private enum Known: Equatable, Sendable {
    case nothing
    case signedOut
    case signedIn(String)
  }

  private var known = Known.nothing

  mutating func next(_ session: SessionState) -> Change? {
    switch session {
    case .unknown:
      return nil
    case .signedIn(let account):
      guard known != .signedIn(account.id) else { return nil }
      let previous = known
      known = .signedIn(account.id)
      if case .signedIn = previous { return .identify(account, previousAccount: true) }
      return .identify(account, previousAccount: false)
    case .signedOut:
      guard known != .signedOut else { return nil }
      known = .signedOut
      return .reset
    }
  }
}
