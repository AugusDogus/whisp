import Foundation
import Security
import Testing
import WhispCore

@testable import Whisp

/// Writes Keychain items exactly like expo-secure-store 15's `set` (and the
/// pre-13 format without a service suffix), under a per-test service base.
private struct ExpoKeychainFixture {
  let base = "whisp.tests.expo.\(UUID().uuidString)"

  enum Format {
    case current, legacy, authenticated
  }

  func set(_ key: String, _ value: String, format: Format = .current, accessible: CFString = kSecAttrAccessibleWhenUnlocked) {
    let service =
      switch format {
      case .current: "\(base):no-auth"
      case .legacy: base
      case .authenticated: "\(base):auth"
      }
    let encodedKey = Data(key.utf8)
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
      kSecAttrGeneric as String: encodedKey, kSecAttrAccount as String: encodedKey,
      kSecValueData as String: Data(value.utf8), kSecAttrAccessible as String: accessible,
    ]
    #expect(SecItemAdd(query as CFDictionary, nil) == errSecSuccess)
  }

  func remaining() -> Set<String> {
    var keys: Set<String> = []
    for service in ["\(base):no-auth", base, "\(base):auth"] {
      let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
        kSecMatchLimit as String: kSecMatchLimitAll, kSecReturnAttributes as String: true,
      ]
      var result: CFTypeRef?
      guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess else { continue }
      for item in result as? [[String: Any]] ?? [] {
        if let data = item[kSecAttrAccount as String] as? Data, let key = String(data: data, encoding: .utf8) {
          keys.insert(key)
        }
      }
    }
    return keys
  }

  var store: ExpoSecureStore { ExpoSecureStore(baseService: base) }

  func cleanUp() { try? store.deleteAll(except: []) }
}

private func items(_ secureItems: LegacySecureItems) -> [String: String] {
  guard case .read(let items, _) = secureItems else { return [:] }
  return Dictionary(uniqueKeysWithValues: items.map { ($0.key, $0.value) })
}

@Suite struct ExpoSecureStoreTests {
  @Test func readsItemsInExpoFormatPreferringCurrentOverLegacy() throws {
    let fixture = ExpoKeychainFixture()
    defer { fixture.cleanUp() }
    fixture.set("whisp_cookie", #"{"better-auth.session_token":{"value":"t.s","expires":null}}"#)
    fixture.set("whisp.mls.v1.dXNlci0x", "AGE-SECRET-KEY-1TEST", accessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
    fixture.set("whisp_cookie", "stale", format: .legacy)
    fixture.set("old_only", "legacy value", format: .legacy)
    fixture.set("biometric", "never read", format: .authenticated)

    let read = items(try fixture.store.readAll())

    #expect(
      read == [
        "whisp_cookie": #"{"better-auth.session_token":{"value":"t.s","expires":null}}"#,
        "whisp.mls.v1.dXNlci0x": "AGE-SECRET-KEY-1TEST",
        "old_only": "legacy value",
      ])
  }

  @Test func readsNothingWhenTheExpoAppNeverRan() throws {
    let fixture = ExpoKeychainFixture()
    #expect(try fixture.store.readAll() == .read(items: [], unreadableKeys: []))
  }

  @Test func deletesEveryServiceExceptRetainedKeys() throws {
    let fixture = ExpoKeychainFixture()
    defer { fixture.cleanUp() }
    fixture.set("whisp_cookie", "{}")
    fixture.set("whisp_cookie.0", "chunk")
    fixture.set("whisp.mls.v1.a", "keep")
    fixture.set("old", "x", format: .legacy)
    fixture.set("biometric", "x", format: .authenticated)

    try fixture.store.deleteAll(except: ["whisp.mls.v1.a"])
    try fixture.store.deleteAll(except: ["whisp.mls.v1.a"])

    #expect(fixture.remaining() == ["whisp.mls.v1.a"])
  }
}

@Suite struct ExpoInstallTests {
  private func install(_ fixture: ExpoKeychainFixture, root: URL) -> ExpoInstall {
    ExpoInstall(
      documents: root.appending(path: "Documents"), caches: root.appending(path: "Caches"),
      applicationSupport: root.appending(path: "Application Support"), secureStore: fixture.store,
      sendVaultService: "\(fixture.base).send", uploadSessionIdentifier: "\(fixture.base).uploads")
  }

  @Test func readsExpoPathsAndRetiresNativeOnlyLeftovers() throws {
    let fixture = ExpoKeychainFixture()
    defer { fixture.cleanUp() }
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let install = install(fixture, root: root)
    fixture.set("whisp_cookie", "{}")
    // `SendVault.set`: the Expo send worker's config.
    let vault: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: install.sendVaultService,
      kSecAttrAccount as String: "active", kSecValueData as String: Data("{}".utf8),
    ]
    #expect(SecItemAdd(vault as CFDictionary, nil) == errSecSuccess)
    try FileManager.default.createDirectory(at: install.uploadStore, withIntermediateDirectories: true)
    try Data("{}".utf8).write(to: install.uploadStore.appending(path: "tasks.json"))

    let legacy = try install.read()
    #expect(legacy.documentDir == root.appending(path: "Documents").path(percentEncoded: false))
    #expect(legacy.sendReceiptDir?.hasSuffix("/Application Support/whisp-send-receipts/") == true)
    #expect(items(legacy.secureItems) == ["whisp_cookie": "{}"])

    try install.retire(retaining: [])
    try install.retire(retaining: [])

    #expect(fixture.remaining().isEmpty)
    var query = vault
    query.removeValue(forKey: kSecValueData as String)
    #expect(SecItemCopyMatching(query as CFDictionary, nil) == errSecItemNotFound)
    #expect(!FileManager.default.fileExists(atPath: install.uploadStore.path(percentEncoded: false)))
  }

  /// The real core imports an Expo sign-in read from the Keychain, and the
  /// session then restores like any native session.
  @Test func coreImportsTheExpoSessionReadFromTheKeychain() async throws {
    let fixture = ExpoKeychainFixture()
    defer { fixture.cleanUp() }
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: root) }
    let install = install(fixture, root: root)
    try FileManager.default.createDirectory(at: install.documents, withIntermediateDirectories: true)
    // `Date.toISOString()`, as `getSetCookie` and the cached session store it.
    let iso = ISO8601DateFormatter()
    iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    let expires = iso.string(from: .now.addingTimeInterval(7 * 86_400))
    fixture.set(
      "whisp_cookie", #"{"better-auth.session_token":{"value":"token.signature","expires":"\#(expires)"}}"#)
    fixture.set(
      "whisp_session_data",
      #"{"session":{"expiresAt":"\#(expires)"},"user":{"id":"user-1","name":"augie","image":null,"discordUsername":"augie"}}"#)
    let keychain = KeychainStore(service: "\(fixture.base).native")
    defer {
      try? keychain.delete(key: "whisp.core.session.v1")
    }
    let directories = AppDirectories(appData: root.appending(path: "data"), cache: root.appending(path: "cache"))
    let core = try WhispCore(
      config: CoreConfig(
        apiBaseUrl: "http://localhost:3000", appDataDir: directories.appData.path(percentEncoded: false),
        cacheDir: directories.cache.path(percentEncoded: false), platform: .ios, appVersion: "test",
        deviceName: "test", authCallbackScheme: "whisp", transportSecurity: .allowCleartextForDevelopment),
      secureStore: keychain)
    let importer = LegacyImporter(core: core)
    #expect(try importer.status() == .pending)

    let outcome = try await importer.run(install: try install.read())

    let account = Account(id: "user-1", name: "augie", imageUrl: nil, discordUsername: "augie")
    #expect(outcome == .imported(report: LegacyImportReport(accounts: [], session: .imported(account: account))))
    #expect(try await core.restoreSession() == .signedIn(account: account))
  }
}

/// Records calls and returns canned results.
private final class StubImporter: LegacyImporterProtocol, @unchecked Sendable {
  var statusResult: LegacyImportStatus = .pending
  var runResult: LegacyImportOutcome = .nothingToImport
  private(set) var runs = 0
  private(set) var finished = false

  func status() throws -> LegacyImportStatus { statusResult }
  func run(install: LegacyInstall) async throws -> LegacyImportOutcome {
    runs += 1
    return runResult
  }
  func finish() async throws { finished = true }
}

@MainActor @Suite struct LegacyMigrationTests {
  @Test func verifiedImportDeletesExpoSecretsExceptRetainedThenFinishes() async throws {
    let fixture = ExpoKeychainFixture()
    defer { fixture.cleanUp() }
    fixture.set("whisp_cookie", "{}")
    fixture.set("whisp.mls.v1.kept", "key")
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let importer = StubImporter()
    let report = LegacyImportReport(accounts: [], session: .signedOut)
    importer.statusResult = .awaitingVerification(report: report)
    importer.runResult = .verified(report: report, retainSecureKeys: ["whisp.mls.v1.kept"])
    let migration = LegacyMigration(
      importer: importer,
      install: ExpoInstall(
        documents: root, caches: root, applicationSupport: root, secureStore: fixture.store,
        sendVaultService: "\(fixture.base).send", uploadSessionIdentifier: "\(fixture.base).uploads"))

    await migration.run()

    #expect(fixture.remaining() == ["whisp.mls.v1.kept"])
    #expect(importer.finished)
    #expect(migration.outcome == .verified(report: report, retainSecureKeys: ["whisp.mls.v1.kept"]))
  }

  @Test func aFinishedImportNeverReadsTheExpoInstallAgain() async {
    let importer = StubImporter()
    importer.statusResult = .finished(report: nil)
    let migration = LegacyMigration(importer: importer)

    await migration.run()

    #expect(importer.runs == 0)
    #expect(migration.outcome == .finished(report: nil))
  }

  @Test func anImportThatDidNotVerifyKeepsExpoSecrets() async {
    let fixture = ExpoKeychainFixture()
    defer { fixture.cleanUp() }
    fixture.set("whisp_cookie", "{}")
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let importer = StubImporter()
    importer.runResult = .failed(reason: .verificationFailed(userId: "user-1"))
    let migration = LegacyMigration(
      importer: importer,
      install: ExpoInstall(
        documents: root, caches: root, applicationSupport: root, secureStore: fixture.store,
        sendVaultService: "\(fixture.base).send", uploadSessionIdentifier: "\(fixture.base).uploads"))

    await migration.run()

    #expect(fixture.remaining() == ["whisp_cookie"])
    #expect(!importer.finished)
  }
}
