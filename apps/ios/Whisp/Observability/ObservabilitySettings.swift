import Foundation

/// Crash reporting and analytics settings, injected into Info.plist from build
/// settings (`WHISP_SENTRY_DSN`, `WHISP_POSTHOG_API_KEY`, `WHISP_POSTHOG_HOST`,
/// `WHISP_POSTHOG_SESSION_REPLAY`). There are no defaults in source: a build
/// without them runs with both SDKs off.
struct ObservabilitySettings: Equatable, Sendable {
  static let sentryDSNKey = "WhispSentryDSN"
  static let postHogAPIKeyKey = "WhispPostHogAPIKey"
  static let postHogHostKey = "WhispPostHogHost"
  static let sessionReplayKey = "WhispPostHogSessionReplay"

  struct Sentry: Equatable, Sendable {
    var dsn: String
    var environment: String
  }

  struct PostHog: Equatable, Sendable {
    var apiKey: String
    /// Nil uses the SDK's default ingestion host.
    var host: URL?
    /// Off unless the build opts in, like the Expo app (`enableSessionReplay: false`).
    var sessionReplay: Bool
  }

  /// A value the build set but that cannot be used. The SDK it belongs to stays off.
  enum Issue: Equatable, Sendable {
    case invalidSentryDSN
    case invalidPostHogHost
    case invalidSessionReplay(String)

    var message: String {
      switch self {
      case .invalidSentryDSN:
        "\(ObservabilitySettings.sentryDSNKey) is not an https Sentry DSN; crash reporting is off. Fix WHISP_SENTRY_DSN and rebuild."
      case .invalidPostHogHost:
        "\(ObservabilitySettings.postHogHostKey) is not an https origin; analytics are off. Fix WHISP_POSTHOG_HOST and rebuild."
      case .invalidSessionReplay(let value):
        "\(ObservabilitySettings.sessionReplayKey) has the unsupported value \"\(value)\"; session replay is off. Use YES or NO."
      }
    }
  }

  var sentry: Sentry?
  var postHog: PostHog?
  var issues: [Issue] = []

  static func parse(infoDictionary info: [String: Any], isDebug: Bool) -> ObservabilitySettings {
    var settings = ObservabilitySettings()

    if let dsn = value(info[sentryDSNKey]) {
      if isValidDSN(dsn) {
        settings.sentry = Sentry(dsn: dsn, environment: isDebug ? "development" : "production")
      } else {
        settings.issues.append(.invalidSentryDSN)
      }
    }

    if let apiKey = value(info[postHogAPIKeyKey]) {
      var host: URL?
      var hostIsValid = true
      if let raw = value(info[postHogHostKey]) {
        host = httpsOrigin(raw)
        hostIsValid = host != nil
      }
      let replay: Bool
      switch value(info[sessionReplayKey]) {
      case nil, "NO", "false", "0": replay = false
      case "YES", "true", "1": replay = true
      case let other?:
        settings.issues.append(.invalidSessionReplay(other))
        replay = false
      }
      if hostIsValid {
        settings.postHog = PostHog(apiKey: apiKey, host: host, sessionReplay: replay)
      } else {
        settings.issues.append(.invalidPostHogHost)
      }
    }
    return settings
  }

  /// Unset build settings arrive empty or as the literal `$(NAME)`.
  private static func value(_ raw: Any?) -> String? {
    guard let string = (raw as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
      !string.isEmpty, !string.contains("$(")
    else { return nil }
    return string
  }

  /// `https://<public key>@<host>/<project id>`.
  private static func isValidDSN(_ dsn: String) -> Bool {
    guard let components = URLComponents(string: dsn), components.scheme == "https",
      let user = components.user, !user.isEmpty, components.host?.isEmpty == false,
      components.path.count > 1
    else { return false }
    return true
  }

  private static func httpsOrigin(_ raw: String) -> URL? {
    guard let components = URLComponents(string: raw), components.scheme == "https",
      components.host?.isEmpty == false, components.path.isEmpty || components.path == "/",
      components.query == nil, components.user == nil
    else { return nil }
    return components.url
  }
}
