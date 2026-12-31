import Foundation
import WhispCore

/// What one failure or notable state change contributes to crash reporting:
/// a breadcrumb (context attached to later reports) or an event (a report of
/// its own). Built only from typed values (error cases, operation names,
/// status codes, `FailureReason`), never from free text such as a server
/// `reason`, so it carries no ids, tokens, cookies, or plaintext. Keep in
/// sync with the Android `TelemetryRecord`.
struct TelemetryRecord: Equatable, Sendable {
  enum Delivery: Equatable, Sendable {
    /// Expected, recoverable: kept as context for the next report.
    case breadcrumb
    /// Points at a bug or an unexpected server answer: reported on its own.
    case event
  }

  enum Level: Equatable, Sendable {
    case info, warning, error
  }

  var delivery: Delivery
  var level: Level
  /// `core`, `viewer`, `send`, or `app`.
  var category: String
  /// Fixed text, for example `CoreError.Server`.
  var message: String
  var data: [String: String]
  /// Groups events by kind and operation rather than by message text.
  var fingerprint: [String]

  enum ViewerStage: String {
    case open, authorize, keys, download, decrypt, claim
    case photo = "photo_decode"
    case video = "video_playback"
  }

  /// User-visible actions, unlike background refreshes, warrant a report when offline.
  static func actionFailure(_ error: any Error, during action: StaticString) -> TelemetryRecord {
    var record = Self.error(error, during: action)
    switch error {
    case CoreError.Network: record.delivery = .event
    case CoreError.Server(_, let status, _, let failure) where status >= 500 || failure == .unknown:
      record.delivery = .event
    default: break
    }
    record.fingerprint.append("\(action)")
    return record
  }

  /// Only report failures which reach the visible viewer, never a speculative preload.
  static func viewerFailure(_ error: any Error, claiming: Bool = false) -> TelemetryRecord {
    var record = Self.error(error, during: claiming ? "confirm whisp unviewed" : "open whisp")
    let operation = record.data["operation"] ?? ""
    let stage: ViewerStage
    if claiming {
      stage = .claim
    } else {
      switch operation {
      case "mls.delivery": stage = .authorize
      case "mls.sync", "missing Welcome tree": stage = .keys
      case _ where operation.hasPrefix("Welcome "): stage = .keys
      case _ where operation.hasPrefix("media download"): stage = .download
      case _ where operation.hasPrefix("attachment ") || operation.hasPrefix("media decryption"): stage = .decrypt
      default: stage = .open
      }
    }
    switch error {
    case CoreError.Server(_, _, _, .alreadyViewed?), CoreError.ProtocolFailure(operation: CoreError.pendingImportOperation, _):
      record.delivery = .breadcrumb
    default:
      if record.level != .info { record.delivery = .event }
    }
    record.category = "viewer"
    record.data["stage"] = stage.rawValue
    record.fingerprint = ["viewer", stage.rawValue, record.message, operation]
    return record
  }

  static func viewerMedia(_ stage: ViewerStage, slow: Bool = false) -> TelemetryRecord {
    let kind = slow ? "slow" : "failed"
    return TelemetryRecord(
      delivery: .event, level: slow ? .warning : .error, category: "viewer",
      message: "Viewer \(kind): \(stage.rawValue)", data: ["stage": stage.rawValue],
      fingerprint: ["viewer", stage.rawValue, kind])
  }

  /// A failed core call. `action` names what the app was doing (a literal at the call site).
  static func coreError(_ error: CoreError, during action: StaticString? = nil) -> TelemetryRecord {
    var data: [String: String] = [:]
    if let action { data["action"] = "\(action)" }
    let (kind, delivery, level): (String, Delivery, Level)
    switch error {
    case .NotSignedIn:
      (kind, delivery, level) = ("NotSignedIn", .breadcrumb, .info)
    case .Unauthorized:
      (kind, delivery, level) = ("Unauthorized", .breadcrumb, .warning)
    case .Network(let reason):
      // Only the core's fixed transport categories may leave the device.
      switch reason {
      case "the connection failed": data["transport"] = "connect"
      case "the request timed out": data["transport"] = "timeout"
      case "the request failed": data["transport"] = "request"
      default: break
      }
      (kind, delivery, level) = ("Network", .breadcrumb, .warning)
    case .Server(let operation, let status, _, let failure):
      data["operation"] = operationName(operation)
      data["status"] = String(status)
      if let failure { data["failure"] = failure.code }
      // A stable domain reason, or a server-side outage the server reports itself.
      let expected = failure != nil || status >= 500 || status == 429 || status == 408
      (kind, delivery, level) = ("Server", expected ? .breadcrumb : .event, expected ? .warning : .error)
    case .SignInFailed:
      (kind, delivery, level) = ("SignInFailed", .event, .warning)
    case .ProtocolFailure(let operation, _):
      data["operation"] = operationName(operation)
      // The pending Expo import is expected and shown to the user, not a bug.
      let pendingImport = operation == CoreError.pendingImportOperation
      (kind, delivery, level) = ("ProtocolFailure", pendingImport ? .breadcrumb : .event, pendingImport ? .warning : .error)
    case .Storage(let operation, _):
      data["operation"] = operationName(operation)
      (kind, delivery, level) = ("Storage", .event, .error)
    case .ProtectedDataUnavailable:
      (kind, delivery, level) = ("ProtectedDataUnavailable", .breadcrumb, .info)
    case .AccountChanged(let operation):
      data["operation"] = operationName(operation)
      (kind, delivery, level) = ("AccountChanged", .breadcrumb, .info)
    case .InvalidInput(let field, _):
      data["field"] = operationName(field)
      (kind, delivery, level) = ("InvalidInput", .event, .error)
    case .NotFound:
      (kind, delivery, level) = ("NotFound", .breadcrumb, .info)
    case .NotImplemented(let operation):
      data["operation"] = operationName(operation)
      (kind, delivery, level) = ("NotImplemented", .event, .warning)
    }
    data["error"] = kind
    return TelemetryRecord(
      delivery: delivery, level: level, category: "core", message: "CoreError.\(kind)", data: data,
      fingerprint: ["core-error", kind, data["operation"] ?? data["field"] ?? ""])
  }

  /// A failure that did not come from the core. Only the error's type and
  /// NSError domain and code are kept; its description may contain anything.
  static func error(_ error: any Error, during action: StaticString? = nil) -> TelemetryRecord {
    if let core = error as? CoreError { return coreError(core, during: action) }
    let nsError = error as NSError
    let domain = operationName(nsError.domain)
    var data = ["error": String(reflecting: type(of: error)), "domain": domain, "code": String(nsError.code)]
    if let action { data["action"] = "\(action)" }
    return TelemetryRecord(
      delivery: .event, level: .error, category: "app", message: "Error.\(domain)", data: data,
      fingerprint: ["app-error", domain, String(nsError.code)])
  }

  /// The Expo import stopped (docs/native/migration.md). Only the kind and the
  /// code-defined operation are kept; the reason and user ID are not.
  static func legacyImport(_ failure: LegacyImportFailure) -> TelemetryRecord {
    let data: [String: String]
    switch failure {
    case .storage(let operation, _): data = ["failure": "storage", "operation": operationName(operation)]
    case .verificationFailed: data = ["failure": "verification_failed"]
    }
    return TelemetryRecord(
      delivery: .event, level: .error, category: "migration", message: "Legacy import failed", data: data,
      fingerprint: ["legacy-import", data["failure"] ?? "", data["operation"] ?? ""])
  }

  /// Operation and field names are code-defined (`mls.publish`, `send job`) but
  /// scrubbed and capped in case one ever embeds a value.
  private static func operationName(_ raw: String) -> String {
    String(TelemetryScrubber.scrub(raw).prefix(80))
  }
}

extension FailureReason {
  /// The stable code, matching the server's `error.data.reason` and Android.
  var code: String {
    switch self {
    case .offline: "offline"
    case .signedOut: "signed_out"
    case .sharingRestricted: "sharing_restricted"
    case .deviceUnavailable: "device_unavailable"
    case .updateRequired: "update_required"
    case .recipientUpdateRequired: "recipient_update_required"
    case .recipientsChanged: "recipients_changed"
    case .expired: "expired"
    case .alreadyViewed: "already_viewed"
    case .sentBeforeDevice: "sent_before_device"
    case .notDelivered: "not_delivered"
    case .rejected: "rejected"
    case .serverUnavailable: "server_unavailable"
    case .compression: "compression"
    case .storage: "storage"
    case .unknown: "unknown"
    }
  }
}

/// Turns outbox snapshots into records for sends that just failed, got
/// blocked, or finished without some recipients. The first snapshot is the
/// baseline (jobs from an earlier launch are not reported again). Job ids are
/// used for de-duplication only and never leave the device.
struct OutboxTelemetry: Sendable {
  private enum Outcome: Equatable, Sendable {
    case blocked(FailureReason)
    case failed(FailureReason)
    case sentWithSkipped
  }

  private var seen: [String: Outcome]?

  mutating func records(for items: [OutboxItem]) -> [TelemetryRecord] {
    let current = items.reduce(into: [String: Outcome]()) { outcomes, item in
      if let outcome = Self.outcome(item) { outcomes[item.jobId] = outcome }
    }
    defer { seen = current }
    guard let previous = seen else { return [] }
    return items.compactMap { item in
      guard let outcome = current[item.jobId], previous[item.jobId] != outcome else { return nil }
      return Self.record(outcome, item: item)
    }
  }

  private static func outcome(_ item: OutboxItem) -> Outcome? {
    switch item.status {
    case .blocked(_, let failure): .blocked(failure)
    case .failed(_, let failure): .failed(failure)
    case .sent where item.recipients.contains(where: { $0.status == .skipped }): .sentWithSkipped
    case .sent, .sending: nil
    }
  }

  private static func record(_ outcome: Outcome, item: OutboxItem) -> TelemetryRecord {
    var data = [
      "media_kind": item.mediaKind == .photo ? "photo" : "video",
      "target": item.groupId == nil ? "friends" : "group",
      "recipient_count": String(item.recipientIds.count),
    ]
    switch outcome {
    case .blocked(let failure):
      data["failure"] = failure.code
      return TelemetryRecord(
        delivery: .breadcrumb, level: .warning, category: "send", message: "Send blocked", data: data,
        fingerprint: ["send-blocked", failure.code])
    case .failed(let failure):
      data["failure"] = failure.code
      // Device-side failures (or no stable reason) point at a bug worth a report.
      let unexpected = [FailureReason.unknown, .storage, .compression, .notDelivered, .serverUnavailable].contains(failure)
      return TelemetryRecord(
        delivery: unexpected ? .event : .breadcrumb, level: .error, category: "send", message: "Send failed",
        data: data, fingerprint: ["send-failed", failure.code])
    case .sentWithSkipped:
      data["skipped_count"] = String(item.recipients.count(where: { $0.status == .skipped }))
      return TelemetryRecord(
        delivery: .breadcrumb, level: .info, category: "send", message: "Send skipped recipients", data: data,
        fingerprint: ["send-skipped"])
    }
  }
}
