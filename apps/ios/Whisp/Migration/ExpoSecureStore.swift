import Foundation
import Security
import WhispCore

/// Reads and deletes the Keychain items the shipping Expo app wrote through
/// expo-secure-store 15 (`node_modules/expo-secure-store/ios/SecureStoreModule.swift`):
///
/// - `kSecClassGenericPassword`, `kSecAttrAccount` and `kSecAttrGeneric` both
///   `Data(key.utf8)`, `kSecValueData` the UTF-8 value.
/// - `kSecAttrService` is the `keychainService` option (default `"app"`) plus
///   `":no-auth"` for current items, `":auth"` for biometric items, and no
///   suffix for items written before expo-secure-store 13.
///
/// whisp never set `keychainService` or `requireAuthentication`, so its items
/// live under `app:no-auth` (and possibly `app`). `app:auth` is never read:
/// reading it would show a Face ID prompt.
struct ExpoSecureStore: Sendable {
  enum Failure: CustomNSError, LocalizedError, Equatable {
    case keychain(operation: String, status: OSStatus)

    // Preserve the Keychain status when telemetry bridges the error to NSError.
    var errorCode: Int {
      switch self {
      case .keychain(_, let status): Int(status)
      }
    }

    var errorDescription: String? {
      switch self {
      case .keychain(let operation, let status):
        let detail = SecCopyErrorMessageString(status, nil).map { $0 as String } ?? "unknown error"
        return "Reading the previous whisp app's Keychain items failed during \(operation) (OSStatus \(status), \(detail)). They were left in place."
      }
    }
  }

  /// expo-secure-store's default `keychainService`. Tests use their own.
  var baseService = "app"

  /// Services in expo-secure-store's read order (unauthenticated, then pre-13).
  private var readableServices: [String] { ["\(baseService):no-auth", baseService] }
  private var allServices: [String] { readableServices + ["\(baseService):auth"] }

  /// Every readable item. The first service that holds a key wins, as in
  /// expo-secure-store's `get`.
  func readAll() throws -> LegacySecureItems {
    var items: [String: String] = [:]
    var unreadable: Set<String> = []
    for service in readableServices {
      var query = Self.query(service: service)
      query[kSecMatchLimit as String] = kSecMatchLimitAll
      query[kSecReturnAttributes as String] = true
      query[kSecReturnData as String] = true
      var result: CFTypeRef?
      let status = SecItemCopyMatching(query as CFDictionary, &result)
      switch status {
      case errSecSuccess: break
      case errSecItemNotFound: continue
      case errSecInteractionNotAllowed: return .locked
      default: throw Failure.keychain(operation: "read", status: status)
      }
      for attributes in result as? [[String: Any]] ?? [] {
        guard let key = Self.key(attributes), items[key] == nil else { continue }
        if let data = attributes[kSecValueData as String] as? Data, let value = String(data: data, encoding: .utf8) {
          items[key] = value
          unreadable.remove(key)
        } else {
          unreadable.insert(key)
        }
      }
    }
    return .read(
      items: items.sorted { $0.key < $1.key }.map { LegacySecureItem(key: $0.key, value: $0.value) },
      unreadableKeys: unreadable.sorted())
  }

  /// Deletes every expo-secure-store item except `retained` keys. Missing items are fine.
  func deleteAll(except retained: Set<String>) throws {
    for service in allServices {
      var query = Self.query(service: service)
      query[kSecMatchLimit as String] = kSecMatchLimitAll
      query[kSecReturnAttributes as String] = true
      var result: CFTypeRef?
      let status = SecItemCopyMatching(query as CFDictionary, &result)
      if status == errSecItemNotFound { continue }
      guard status == errSecSuccess else { throw Failure.keychain(operation: "listing", status: status) }
      for attributes in result as? [[String: Any]] ?? [] {
        guard let key = Self.key(attributes), !retained.contains(key) else { continue }
        var item = Self.query(service: service)
        item[kSecAttrAccount as String] = Data(key.utf8)
        let deleted = SecItemDelete(item as CFDictionary)
        guard deleted == errSecSuccess || deleted == errSecItemNotFound else {
          throw Failure.keychain(operation: "delete", status: deleted)
        }
      }
    }
  }

  private static func query(service: String) -> [String: Any] {
    [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service]
  }

  /// expo-secure-store stores the key as `Data`; accept a string too.
  private static func key(_ attributes: [String: Any]) -> String? {
    switch attributes[kSecAttrAccount as String] {
    case let data as Data: String(data: data, encoding: .utf8)
    case let string as String: string
    default: nil
    }
  }
}
