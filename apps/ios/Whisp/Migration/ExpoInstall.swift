import Foundation
import Security
import WhispCore

/// Where the shipping Expo app (same bundle ID) kept its state on iOS, and how
/// to remove the parts only native code can reach. whisp-core imports the rest
/// (see docs/native/migration.md).
struct ExpoInstall: Sendable {
  /// expo-file-system `documentDirectory` (`AppContextConfig`: `.documentDirectory`).
  var documents: URL
  /// expo-file-system `cacheDirectory` (`.cachesDirectory`).
  var caches: URL
  /// `Library/Application Support`, where the Expo native modules kept their stores.
  var applicationSupport: URL
  var secureStore = ExpoSecureStore()
  /// `react-native-whisp-mls` `SendVault`: the native send worker's config,
  /// which holds the session cookie and MLS storage key.
  var sendVaultService = "whisp.native.send.v1"
  /// `react-native-uploadthing-background` background session identifier.
  var uploadSessionIdentifier = "\(Bundle.main.bundleIdentifier ?? "whisp.chat").uploadthing.background"

  static let standard = ExpoInstall(
    documents: .documentsDirectory, caches: .cachesDirectory, applicationSupport: .applicationSupportDirectory)

  /// `WhispSendManager.receiptDirectory()`.
  var sendReceipts: URL { applicationSupport.appending(path: "whisp-send-receipts", directoryHint: .isDirectory) }
  /// `BackgroundUploadStore.storageURL()`'s directory.
  var uploadStore: URL { applicationSupport.appending(path: "uploadthing-background", directoryHint: .isDirectory) }

  /// Everything whisp-core needs to import the Expo install. A Keychain read
  /// failure is passed on as `unavailable`, so whisp-core keeps the import
  /// pending (and blocks a new identity for its accounts) until a later launch.
  func read() -> LegacyInstall {
    let secureItems: LegacySecureItems
    do {
      secureItems = try secureStore.readAll()
    } catch {
      secureItems = .unavailable(reason: error.localizedDescription)
    }
    return LegacyInstall(
      documentDir: documents.path(percentEncoded: false),
      cacheDir: caches.path(percentEncoded: false),
      sendReceiptDir: sendReceipts.path(percentEncoded: false),
      secureItems: secureItems)
  }

  /// After whisp-core verified the import: deletes the Expo Keychain items
  /// (except `retained`), the send worker's vault, the background upload store,
  /// and cancels uploads the Expo app left in its background session.
  func retire(retaining retained: Set<String>) throws {
    try secureStore.deleteAll(except: retained)
    let vault: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: sendVaultService,
    ]
    let status = SecItemDelete(vault as CFDictionary)
    guard status == errSecSuccess || status == errSecItemNotFound else {
      throw ExpoSecureStore.Failure.keychain(operation: "send vault delete", status: status)
    }
    if FileManager.default.fileExists(atPath: uploadStore.path(percentEncoded: false)) {
      try FileManager.default.removeItem(at: uploadStore)
    }
    // The debug-only plaintext uploads have no native counterpart.
    URLSession(configuration: .background(withIdentifier: uploadSessionIdentifier)).invalidateAndCancel()
  }
}
