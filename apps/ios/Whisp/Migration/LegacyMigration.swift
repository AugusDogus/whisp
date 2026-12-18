import Foundation
import os
import Security
import UIKit
import WhispCore

/// Carries the shipping Expo app's state over to this app on the first
/// foreground launches after the update (docs/native/migration.md). Runs before
/// `restoreSession`. Never throws: a failed import leaves the Expo copy in
/// place, is retried on the next launch, and the user can always sign in again.
@MainActor
final class LegacyMigration {
  private let importer: any LegacyImporterProtocol
  private let install: ExpoInstall
  /// The latest result, for the UI. Nil until `run` finished once.
  private(set) var outcome: LegacyImportOutcome?

  init(importer: any LegacyImporterProtocol, install: ExpoInstall = .standard) {
    self.importer = importer
    self.install = install
  }

  /// Returns the outcome, or nil when the import could not run.
  @discardableResult
  func run() async -> LegacyImportOutcome? {
    do {
      let importer = self.importer
      if case .finished(let report) = try await Task.detached(priority: .userInitiated, operation: { try importer.status() }).value {
        outcome = .finished(report: report)
        return outcome
      }
      var result = try await importOnce()
      if case .locked = result {
        // The Expo app stored the MLS key "when unlocked"; wait for that once.
        if !UIApplication.shared.isProtectedDataAvailable {
          let available = NotificationCenter.default.notifications(
            named: UIApplication.protectedDataDidBecomeAvailableNotification)
          for await _ in available { break }
        }
        result = try await importOnce()
      }
      outcome = result
      log(result)
      return result
    } catch {
      Observability.record(error, during: "import previous app")
      Logger.migration.error(
        "Importing the previous whisp app's data failed: \(error.localizedDescription, privacy: .private) Its data was kept; the import runs again on the next launch.")
      return nil
    }
  }

  private func importOnce() async throws -> LegacyImportOutcome {
    let install = install
    let legacy = await Task.detached { install.read() }.value
    let outcome = try await importer.run(install: legacy)
    guard case .verified(_, let retained) = outcome else { return outcome }
    do {
      try await Task.detached { try install.retire(retaining: Set(retained)) }.value
    } catch ExpoSecureStore.Failure.keychain(_, errSecInteractionNotAllowed) {
      // The phone locked after verification. Cleanup is idempotent and the
      // import marker must stay pending until it succeeds after unlock.
      return .locked
    }
    try await importer.finish()
    return outcome
  }

  private func log(_ outcome: LegacyImportOutcome) {
    switch outcome {
    case .imported(let report):
      Logger.migration.notice(
        "Imported \(report.accounts.count, privacy: .public) account(s) from the previous whisp app; session: \(String(describing: report.session), privacy: .private).")
    case .failed(let reason):
      Logger.migration.error("The import from the previous whisp app failed: \(String(describing: reason), privacy: .private)")
      Observability.record(.legacyImport(reason))
    case .locked:
      Logger.migration.notice("The previous whisp app's data is locked; the import runs on the next launch.")
    case .nothingToImport, .verified, .finished:
      break
    }
  }
}

extension Logger {
  static let migration = Logger(subsystem: "whisp.chat", category: "migration")
}
