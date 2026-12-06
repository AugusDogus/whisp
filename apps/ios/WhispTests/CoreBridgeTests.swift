import Foundation
import Security
import Testing
import WhispCore

@testable import Whisp

@Suite struct BuildSettingsTests {
  @Test func readsDebugSettings() throws {
    let settings = try BuildSettings.parse(infoDictionary: [
      "WhispAPIBaseURL": "http://localhost:3000", "WhispAllowsCleartextHTTP": "YES",
    ]).get()
    #expect(settings == BuildSettings(apiBaseURL: "http://localhost:3000", transportSecurity: .allowCleartextForDevelopment))
  }

  @Test func defaultsToRequiringHttps() throws {
    let settings = try BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "https://preview.example"]).get()
    #expect(settings.transportSecurity == .requireHttps)
  }

  @Test func rejectsMissingOrUnexpandedURL() {
    #expect(BuildSettings.parse(infoDictionary: [:]) == .failure(.missingSetting(key: "WhispAPIBaseURL")))
    #expect(
      BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "$(WHISP_API_BASE_URL)"])
        == .failure(.missingSetting(key: "WhispAPIBaseURL")))
  }

  @Test func rejectsUnknownCleartextValue() {
    #expect(
      BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "https://a.example", "WhispAllowsCleartextHTTP": "maybe"])
        == .failure(.invalidSetting(key: "WhispAllowsCleartextHTTP", value: "maybe")))
  }

  /// The Simulator doesn't report protection classes, so this checks the plan `prepare()` applies.
  @Test func cacheIsLockedWithTheDeviceAndAppDataAfterFirstUnlock() {
    let directories = AppDirectories(appData: URL(filePath: "/data"), cache: URL(filePath: "/cache"))
    let protections = Dictionary(uniqueKeysWithValues: directories.protections.map { ($0.directory, $0.protection) })
    #expect(protections == [directories.appData: .completeUntilFirstUserAuthentication, directories.cache: .complete])
  }

  @Test @MainActor func bundledSettingsBuildAValidCore() throws {
    let settings = try BuildSettings.parse(infoDictionary: Bundle.main.infoDictionary ?? [:]).get()
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let directories = AppDirectories(appData: root.appending(path: "data"), cache: root.appending(path: "cache"))
    _ = try WhispCore(config: .live(settings: settings, directories: directories), secureStore: KeychainStore(service: "whisp.tests"))
  }
}

@Suite struct ProblemTests {
  @Test func notImplementedReadsAsNotAvailableYet() {
    let problem = Problem(CoreError.NotImplemented(operation: "friends"))
    #expect(problem.kind == .unavailable)
    #expect(problem.title == "Not available yet")
  }

  @Test func mapsRecoverableCases() {
    #expect(Problem(CoreError.Network(reason: "timeout")).kind == .offline)
    #expect(Problem(CoreError.Unauthorized).kind == .signedOut)
    #expect(Problem(CoreError.NotSignedIn).kind == .signedOut)
    #expect(Problem(CoreError.ProtectedDataUnavailable).kind == .locked)
  }

  @Test func keepsTheCoreMessageForFailures() {
    let error = CoreError.Storage(operation: "job write", reason: "disk full")
    let problem = Problem(error)
    #expect(problem.kind == .failure)
    #expect(problem.message.contains(error.localizedDescription))
  }

  @Test func passesProblemsThrough() {
    let original = Problem(kind: .offline, title: "t", message: "m")
    #expect(Problem(original) == original)
  }
}

@Suite struct KeychainStoreTests {
  @Test func roundTripsAndDeletes() throws {
    let store = KeychainStore(service: "whisp.tests.\(UUID().uuidString)")
    #expect(try store.get(key: "k") == nil)
    try store.set(key: "k", value: Data("one".utf8))
    try store.set(key: "k", value: Data("two".utf8))
    #expect(try store.get(key: "k") == Data("two".utf8))
    try store.delete(key: "k")
    try store.delete(key: "k")
    #expect(try store.get(key: "k") == nil)
  }

  /// Background sends read the session while the phone is locked.
  @Test func itemsStayReadableAfterFirstUnlock() throws {
    let service = "whisp.tests.\(UUID().uuidString)"
    let store = KeychainStore(service: service)
    try store.set(key: "k", value: Data("one".utf8))
    defer { try? store.delete(key: "k") }
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
      kSecAttrAccount as String: "k", kSecReturnAttributes as String: true,
    ]
    var item: CFTypeRef?
    #expect(SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess)
    let attributes = try #require(item as? [String: Any])
    #expect(attributes[kSecAttrAccessible as String] as? String == kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
  }
}

@Suite struct FriendRowsTests {
  let now = Date(timeIntervalSince1970: 1_000_000)

  func item(_ id: String, from sender: String, name: String? = nil, ago seconds: TimeInterval) -> InboxItem {
    InboxItem(
      deliveryId: id, messageId: "m-\(id)", senderId: sender, senderName: name,
      receivedAt: now.addingTimeInterval(-seconds), mediaKind: .photo)
  }

  @Test func unreadFirstNewestOnTopOthersAlphabetical() {
    let friends = [
      Friend(id: "b", name: "Bea", imageUrl: nil, streak: 0),
      Friend(id: "a", name: "Abe", imageUrl: nil, streak: 3),
      Friend(id: "c", name: "Cat", imageUrl: nil, streak: 0),
    ]
    let rows = FriendRows(
      friends: friends,
      inbox: [item("1", from: "c", ago: 600), item("2", from: "b", ago: 60), item("3", from: "c", ago: 30)])
    #expect(rows.unread.map(\.id) == ["c", "b"])
    #expect(rows.unread[0].unread.map(\.deliveryId) == ["1", "3"], "oldest first, so the viewer opens in order")
    #expect(rows.others.map(\.id) == ["a"])
  }

  @Test func includesSendersWhoAreNotFriends() {
    let rows = FriendRows(friends: [], inbox: [item("1", from: "z", name: "Zoe", ago: 5)])
    #expect(rows.unread.map(\.name) == ["Zoe"])
    #expect(rows.unread[0].isFriend == false)
  }

  @Test func filtersByQuery() {
    let friends = [
      Friend(id: "a", name: "Maya Chen", imageUrl: nil, streak: 0),
      Friend(id: "b", name: "Theo", imageUrl: nil, streak: 0),
    ]
    #expect(FriendRows(friends: friends, inbox: [], query: "chen").others.map(\.id) == ["a"])
  }
}
