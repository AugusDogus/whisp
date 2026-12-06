import Foundation
import UIKit
import WhispCore

/// Per-build settings injected into Info.plist from `Config/*.xcconfig`.
/// The API origin is never hard-coded: Debug points at a local or preview backend.
struct BuildSettings: Equatable, Sendable {
  static let apiBaseURLKey = "WhispAPIBaseURL"
  static let cleartextKey = "WhispAllowsCleartextHTTP"

  var apiBaseURL: String
  var transportSecurity: TransportSecurity

  /// Reads the settings from an Info.plist dictionary. The core validates the
  /// URL itself (origin only, https unless cleartext is allowed); this only
  /// checks that the build actually provided the values.
  static func parse(infoDictionary info: [String: Any]) -> Result<BuildSettings, LaunchFailure> {
    guard let base = info[apiBaseURLKey] as? String,
      !base.trimmingCharacters(in: .whitespaces).isEmpty,
      !base.contains("$(")
    else { return .failure(.missingSetting(key: apiBaseURLKey)) }

    let allowsCleartext: Bool
    switch info[cleartextKey] {
    case nil: allowsCleartext = false
    case let value as Bool: allowsCleartext = value
    case let value as String where ["YES", "true", "1"].contains(value): allowsCleartext = true
    case let value as String where ["NO", "false", "0", ""].contains(value): allowsCleartext = false
    case let value?: return .failure(.invalidSetting(key: cleartextKey, value: "\(value)"))
    }
    return .success(
      BuildSettings(
        apiBaseURL: base,
        transportSecurity: allowsCleartext ? .allowCleartextForDevelopment : .requireHttps))
  }
}

/// Private storage roots handed to the core.
struct AppDirectories: Equatable, Sendable {
  /// Send jobs, MLS state, transfer receipts. Persistent and backup-excluded.
  var appData: URL
  /// Decrypted whisps and other disposable files.
  var cache: URL

  static var standard: AppDirectories {
    AppDirectories(
      appData: URL.applicationSupportDirectory.appending(path: "whisp-core", directoryHint: .isDirectory),
      cache: URL.cachesDirectory.appending(path: "whisp-core", directoryHint: .isDirectory))
  }

  /// Where the core writes background transfer receipts (see core-contract.md).
  var transferReceipts: URL { appData.appending(path: "transfer-receipts", directoryHint: .isDirectory) }

  /// Data protection per directory. `appData` stays readable after first
  /// unlock so a background URLSession can read upload bodies while the phone
  /// is locked. `cache` holds decrypted whisps and downloaded ciphertext, which
  /// are only produced and shown in the foreground, so it is locked with the device.
  var protections: [(directory: URL, protection: FileProtectionType)] {
    [(appData, .completeUntilFirstUserAuthentication), (cache, .complete)]
  }

  /// Creates both directories with their protection classes.
  func prepare() throws {
    let files = FileManager.default
    for (directory, protection) in protections {
      try files.createDirectory(at: directory, withIntermediateDirectories: true)
      try files.setAttributes([.protectionKey: protection], ofItemAtPath: directory.path(percentEncoded: false))
    }
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    var appData = appData
    try appData.setResourceValues(values)
  }
}

extension CoreConfig {
  @MainActor
  static func live(settings: BuildSettings, directories: AppDirectories, bundle: Bundle = .main) -> CoreConfig {
    let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
    let build = bundle.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0"
    return CoreConfig(
      apiBaseUrl: settings.apiBaseURL,
      appDataDir: directories.appData.path(percentEncoded: false),
      cacheDir: directories.cache.path(percentEncoded: false),
      platform: .ios,
      appVersion: "\(version) (\(build))",
      deviceName: UIDevice.current.name,
      authCallbackScheme: "whisp",
      transportSecurity: settings.transportSecurity)
  }
}

/// Why the app could not assemble its runtime. Shown on a developer-facing screen.
enum LaunchFailure: Error, Equatable, Sendable {
  case missingSetting(key: String)
  case invalidSetting(key: String, value: String)
  case core(CoreError)

  var problem: Problem {
    switch self {
    case .missingSetting(let key):
      Problem(
        kind: .failure, title: "whisp isn't configured",
        message: "\(key) is missing from Info.plist. Set it in apps/ios/Config/*.xcconfig and rebuild.")
    case .invalidSetting(let key, let value):
      Problem(
        kind: .failure, title: "whisp isn't configured",
        message: "\(key) has the unsupported value \"\(value)\". Use YES or NO in apps/ios/Config/*.xcconfig.")
    case .core(let error):
      Problem(
        kind: .failure, title: "whisp isn't configured",
        message: "\(error.localizedDescription) Fix the build configuration and rebuild.")
    }
  }
}
