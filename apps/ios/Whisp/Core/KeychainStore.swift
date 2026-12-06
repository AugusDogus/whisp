import Foundation
import Security
import WhispCore

/// `SecureStore` backed by the iOS Keychain. Items are device-only, never
/// synced or backed up, and readable after the first unlock since boot, so
/// background sends can run while the phone is locked. Rust decides which
/// keys exist and what they hold.
final class KeychainStore: SecureStore {
  private let service: String

  init(service: String = "whisp.core") {
    self.service = service
  }

  func get(key: String) throws -> Data? {
    var query = baseQuery(key)
    query[kSecReturnData as String] = true
    query[kSecMatchLimit as String] = kSecMatchLimitOne
    var item: CFTypeRef?
    let status = SecItemCopyMatching(query as CFDictionary, &item)
    switch status {
    case errSecSuccess:
      guard let data = item as? Data else {
        throw SecureStoreError.Failure(reason: "Keychain read for \(key) returned a non-data item.")
      }
      return data
    case errSecItemNotFound:
      return nil
    default:
      throw Self.error(status, operation: "read", key: key)
    }
  }

  func set(key: String, value: Data) throws {
    let attributes: [String: Any] = [
      kSecValueData as String: value,
      kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
    ]
    let query = baseQuery(key)
    let updated = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
    switch updated {
    case errSecSuccess:
      return
    case errSecItemNotFound:
      let added = SecItemAdd(query.merging(attributes) { _, new in new } as CFDictionary, nil)
      guard added == errSecSuccess else { throw Self.error(added, operation: "write", key: key) }
    default:
      throw Self.error(updated, operation: "update", key: key)
    }
  }

  func delete(key: String) throws {
    let status = SecItemDelete(baseQuery(key) as CFDictionary)
    guard status == errSecSuccess || status == errSecItemNotFound else {
      throw Self.error(status, operation: "delete", key: key)
    }
  }

  private func baseQuery(_ key: String) -> [String: Any] {
    [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: service,
      kSecAttrAccount as String: key,
      kSecAttrSynchronizable as String: false,
    ]
  }

  private static func error(_ status: OSStatus, operation: String, key: String) -> SecureStoreError {
    if status == errSecInteractionNotAllowed { return .Locked }
    let detail = SecCopyErrorMessageString(status, nil).map { $0 as String } ?? "unknown error"
    return .Failure(reason: "Keychain \(operation) for \(key) failed with OSStatus \(status) (\(detail)).")
  }
}
