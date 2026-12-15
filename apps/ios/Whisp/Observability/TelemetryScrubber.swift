import Foundation

/// Removes personal data and secrets from text before it leaves the device in
/// a crash report, breadcrumb, or analytics event: emails, tokens, cookies,
/// credentials, URL paths and queries (signed upload URLs), and identifiers
/// (user, message, delivery, and job ids). Applied in Sentry's `beforeSend` and
/// `beforeBreadcrumb` and PostHog's `beforeSend`. Keep in sync with the Android
/// `TelemetryScrubber`.
enum TelemetryScrubber {
  static let redacted = "[redacted]"

  /// Keys whose values are dropped whole, whatever they contain.
  private static let sensitiveKey = regex(
    #"(?i)(token|cookie|authorization|auth_|password|secret|session|email|signature|plaintext|caption|^body$|^payload$|^(message|job|delivery|recipient|device|account|group|friend)[_-]?id$|^file[_-]?path$|^search$|api[_-]?key|dsn|query|fragment|^title$|^text$|^label$|^name$|^username$|^user_?id$|^ip_?address$)"#)

  private static let rules: [(NSRegularExpression, String)] = [
    // Emails before URLs so `user@host` is not read as a URL authority.
    (regex(#"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"#), "[email]"),
    (regex(#"(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]+"#), "$1 \(redacted)"),
    (
      regex(
        #"(?i)\b([\w.-]*(?:token|cookie|secret|password|session|signature|authorization|api[_-]?key)[\w.-]*)(\s*[=:]\s*)("[^"]*"|[^\s;,&"]+)"#),
      "$1$2\(redacted)"
    ),
    (regex(#"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"#), "[id]"),
    // Opaque ids and tokens: long runs mixing letters and digits.
    (regex(#"\b(?=[A-Za-z0-9_-]*[0-9])(?=[A-Za-z0-9_-]*[A-Za-z])[A-Za-z0-9_-]{16,}\b"#), "[id]"),
    (regex(#"(?=[A-Za-z0-9+/]*[0-9])(?=[A-Za-z0-9+/]*[a-z])(?=[A-Za-z0-9+/]*[A-Z])[A-Za-z0-9+/]{32,}={0,2}"#), redacted),
    // Discord snowflakes and other numeric ids.
    (regex(#"\b[0-9]{12,}\b"#), "[id]"),
  ]

  private static let url = regex(#"\b[A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>]+"#)

  /// Text with URLs reduced to their origin and personal data replaced.
  static func scrub(_ text: String) -> String {
    var result = replaceURLs(in: text)
    for (pattern, template) in rules {
      let range = NSRange(result.startIndex..., in: result)
      result = pattern.stringByReplacingMatches(in: result, range: range, withTemplate: template)
    }
    return result
  }

  /// A URL reduced to scheme and host; the path, query, and fragment can carry
  /// ids and signatures.
  static func scrubURL(_ raw: String) -> String {
    guard let components = URLComponents(string: raw), let scheme = components.scheme,
      let host = components.host
    else {
      // Not a URL we can take apart: keep only its scheme.
      guard let separator = raw.range(of: "://") else { return redacted }
      return "\(raw[..<separator.lowerBound])://\(redacted)"
    }
    let port = components.port.map { ":\($0)" } ?? ""
    let hasPath = !components.path.isEmpty && components.path != "/"
    let hasMore = hasPath || components.query != nil || components.fragment != nil
    return "\(scheme)://\(host)\(port)\(hasMore ? "/\(redacted)" : "")"
  }

  /// Scrubs every string in a JSON-like value; drops values under sensitive keys.
  static func scrubValue(_ value: Any) -> Any {
    switch value {
    case let string as String: scrub(string)
    case let dictionary as [String: Any]: scrubDictionary(dictionary)
    case let array as [Any]: array.map(scrubValue)
    default: value
    }
  }

  static func scrubDictionary(_ dictionary: [String: Any]) -> [String: Any] {
    var result: [String: Any] = [:]
    for (key, value) in dictionary {
      if isSensitive(key: key) {
        result[key] = redacted
      } else if key == "url", let string = value as? String {
        result[key] = scrubURL(string)
      } else {
        result[key] = scrubValue(value)
      }
    }
    return result
  }

  static func scrubTags(_ tags: [String: String]) -> [String: String] {
    tags.reduce(into: [:]) { result, entry in
      result[entry.key] = isSensitive(key: entry.key) ? redacted : scrub(entry.value)
    }
  }

  static func isSensitive(key: String) -> Bool {
    sensitiveKey.firstMatch(in: key, range: NSRange(key.startIndex..., in: key)) != nil
  }

  private static func replaceURLs(in text: String) -> String {
    let matches = url.matches(in: text, range: NSRange(text.startIndex..., in: text))
    guard !matches.isEmpty else { return text }
    var result = text
    for match in matches.reversed() {
      guard let range = Range(match.range, in: result) else { continue }
      result.replaceSubrange(range, with: scrubURL(String(result[range])))
    }
    return result
  }

  static func regex(_ pattern: String) -> NSRegularExpression {
    do {
      return try NSRegularExpression(pattern: pattern)
    } catch {
      // The patterns are literals; a typo is a programming error caught by the tests.
      preconditionFailure("TelemetryScrubber pattern does not compile: \(pattern) (\(error))")
    }
  }
}
