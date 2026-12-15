import Foundation
import Sentry
import WhispCore

/// Sentry crash and error reporting (sentry-cocoa), replacing
/// `@sentry/react-native` (org whisplabs, project whisp). Mirrors the Expo
/// app's options except personal data: no default PII, no screenshots or view
/// hierarchy (they would capture whisps), no failed-request events (their URLs
/// are signed upload URLs), and everything scrubbed in `beforeSend`. Tracing
/// and app hang tracking stay off, so no performance data (which includes hang
/// rate) is sent. Keep `PrivacyInfo.xcprivacy` in step with what this sends.
enum CrashReporting {
  static func start(_ settings: ObservabilitySettings.Sentry) {
    SentrySDK.start(options: options(settings))
  }

  static func options(_ settings: ObservabilitySettings.Sentry) -> Options {
    let options = Options()
    options.dsn = settings.dsn
    options.environment = settings.environment
    options.sendDefaultPii = false
    options.attachScreenshot = false
    options.attachViewHierarchy = false
    options.enableAutoBreadcrumbTracking = false
    options.enableCaptureFailedRequests = false
    options.tracesSampleRate = nil
    options.enableAppHangTracking = false
    options.sessionReplay.sessionSampleRate = 0
    options.sessionReplay.onErrorSampleRate = 0
    options.beforeSend = { event in scrub(event) }
    options.beforeBreadcrumb = { breadcrumb in scrub(breadcrumb) }
    return options
  }

  @MainActor private static var recent = RecentReports()

  @MainActor static func setUser(id: String?) {
    recent = RecentReports()
    SentrySDK.setUser(id.map { User(userId: $0) })
  }

  @MainActor static func record(_ record: TelemetryRecord) {
    switch record.delivery {
    case .breadcrumb:
      SentrySDK.addBreadcrumb(breadcrumb(record))
    case .event:
      guard recent.accept(record) else { return }
      SentrySDK.capture(event: event(record))
    }
  }

  static func breadcrumb(_ record: TelemetryRecord) -> Breadcrumb {
    let breadcrumb = Breadcrumb(level: level(record.level), category: record.category)
    breadcrumb.message = record.message
    for (key, value) in record.data { breadcrumb.setData(value: value, key: key) }
    return breadcrumb
  }

  static func event(_ record: TelemetryRecord) -> Event {
    let event = Event(level: level(record.level))
    event.message = SentryMessage(formatted: record.message)
    event.tags = record.data.merging(["category": record.category]) { value, _ in value }
    event.fingerprint = record.fingerprint
    return event
  }

  /// Removes personal data from an event about to be sent. Keeps stack
  /// traces, SDK contexts (device model, OS, app version) and the user id.
  static func scrub(_ event: Event) -> Event {
    if let message = event.message {
      let scrubbed = SentryMessage(formatted: TelemetryScrubber.scrub(message.formatted))
      scrubbed.message = message.message.map { TelemetryScrubber.scrub($0) }
      scrubbed.params = nil
      event.message = scrubbed
    }
    event.exceptions?.forEach { exception in
      exception.value = exception.value.map { TelemetryScrubber.scrub($0) }
    }
    event.transaction = event.transaction.map { TelemetryScrubber.scrub($0) }
    event.serverName = nil
    event.tags = event.tags.map(TelemetryScrubber.scrubTags)
    event.extra = event.extra.map(TelemetryScrubber.scrubDictionary)
    event.context = event.context.map { scrub(contexts: $0) }
    event.breadcrumbs = event.breadcrumbs?.compactMap { scrub($0) }
    if let request = event.request {
      request.url = request.url.map(TelemetryScrubber.scrubURL)
      request.queryString = nil
      request.fragment = nil
      request.cookies = nil
      request.headers = nil
    }
    event.user = event.user?.userId.map { User(userId: $0) }
    return event
  }

  static func scrub(_ breadcrumb: Breadcrumb) -> Breadcrumb? {
    breadcrumb.message = breadcrumb.message.map { TelemetryScrubber.scrub($0) }
    for (key, value) in TelemetryScrubber.scrubDictionary(breadcrumb.data ?? [:]) {
      breadcrumb.setData(value: value, key: key)
    }
    return breadcrumb
  }

  /// SDK-owned contexts describe the device and app, not the person; others
  /// (added by code) are scrubbed. The device name is personal ("Ana's iPhone").
  private static func scrub(contexts: [String: [String: Any]]) -> [String: [String: Any]] {
    let sdkContexts: Set<String> = ["app", "device", "os", "culture", "runtime", "trace", "replay", "profile"]
    return contexts.reduce(into: [:]) { result, entry in
      if entry.key == "device" {
        var device = entry.value
        device["name"] = nil
        result[entry.key] = device
      } else if sdkContexts.contains(entry.key) {
        result[entry.key] = entry.value
      } else {
        result[entry.key] = TelemetryScrubber.scrubDictionary(entry.value)
      }
    }
  }

  private static func level(_ level: TelemetryRecord.Level) -> SentryLevel {
    switch level {
    case .info: .info
    case .warning: .warning
    case .error: .error
    }
  }
}

/// Suppress the same handled failure during a retry burst, never SDK crashes.
struct RecentReports {
  private var entries: [(record: TelemetryRecord, time: ContinuousClock.Instant)] = []

  mutating func accept(_ record: TelemetryRecord, now: ContinuousClock.Instant = .now) -> Bool {
    entries.removeAll { $0.time.duration(to: now) >= .seconds(30) }
    guard !entries.contains(where: { $0.record == record }) else { return false }
    if entries.count >= 64 { entries.removeFirst() }
    entries.append((record, now))
    return true
  }
}
